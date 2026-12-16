use crate::vm_fault::VmFault;
use prometeu_bytecode::{HeapRef, NativeRef, Value};
use std::sync::Arc;

/// Native producers describe their output before materializing guest content.
/// The VM provides the session allocator; HAL does not own guest quotas.
pub trait GuestStringAllocator {
    fn byte_limit(&self) -> u64;
    fn build(
        &mut self,
        length: usize,
        writer: &mut dyn FnMut(&mut dyn std::fmt::Write) -> std::fmt::Result,
    ) -> Result<Arc<str>, VmFault>;
}

/// Bounded, call-scoped native access to guest arrays. Implementations validate
/// concrete array type, every value and all bounds before exposing mutations.
pub trait GuestByteArrays {
    fn validate(&mut self, handle: HeapRef, offset: usize, count: usize) -> Result<(), VmFault>;
    fn read(&mut self, handle: HeapRef, offset: usize, target: &mut [u8]) -> Result<(), VmFault>;
    fn write(&mut self, handle: HeapRef, offset: usize, bytes: &[u8]) -> Result<(), VmFault>;
    fn charge_work(&mut self, _work: u64) {}
    fn read_log_fields(&mut self, _handle: HeapRef, _max_bytes: usize) -> Option<Vec<Arc<str>>> {
        None
    }
}

/// Writes only into result slots reserved by the VM. A native handler cannot
/// grow the operand buffer or exceed its declared result count.
pub struct HostReturn<'a> {
    stack: &'a mut Vec<Value>,
    remaining: usize,
    overflowed: bool,
    strings: &'a mut dyn GuestStringAllocator,
    failure: Option<VmFault>,
    arrays: Option<&'a mut dyn GuestByteArrays>,
}

impl<'a> HostReturn<'a> {
    fn size_overflow(&mut self) -> VmFault {
        let error = VmFault::ResourceLimit(prometeu_bytecode::ResourceFailure {
            resource: prometeu_bytecode::RuntimeResource::StringBytes,
            reason: prometeu_bytecode::ResourceReason::SizeOverflow,
            requested: u64::MAX,
            limit: self.strings.byte_limit(),
        });
        self.failure = Some(error.clone());
        error
    }
    pub fn new(
        stack: &'a mut Vec<Value>,
        result_slots: usize,
        strings: &'a mut dyn GuestStringAllocator,
    ) -> Self {
        Self {
            stack,
            remaining: result_slots,
            overflowed: false,
            strings,
            failure: None,
            arrays: None,
        }
    }
    pub fn with_arrays(mut self, arrays: &'a mut dyn GuestByteArrays) -> Self {
        self.arrays = Some(arrays);
        self
    }
    pub fn byte_arrays(&mut self) -> Result<&mut (dyn GuestByteArrays + 'a), VmFault> {
        self.arrays.as_deref_mut().ok_or(VmFault::Unavailable)
    }
    pub fn failure(&self) -> Option<&VmFault> {
        self.failure.as_ref()
    }
    pub fn overflowed(&self) -> bool {
        self.overflowed
    }
    fn admit(&mut self) -> bool {
        if self.failure.is_some() {
            return false;
        }
        if self.remaining == 0 || self.stack.len() == self.stack.capacity() {
            self.overflowed = true;
            false
        } else {
            self.remaining -= 1;
            true
        }
    }
    pub fn push_bool(&mut self, v: bool) {
        if self.admit() {
            self.stack.push(Value::Boolean(v));
        }
    }
    pub fn push_int(&mut self, v: i64) {
        if self.admit() {
            self.stack.push(Value::Int64(v));
        }
    }
    /// Checks the entire scalar result group before a native operation mutates state.
    pub fn can_write_exact(&self, count: usize) -> bool {
        self.failure.is_none()
            && self.remaining == count
            && self.stack.capacity().saturating_sub(self.stack.len()) >= count
    }
    pub fn push_i32(&mut self, value: i32) {
        if self.admit() {
            self.stack.push(Value::Int32(value));
        }
    }
    pub fn push_f64(&mut self, value: f64) {
        if self.admit() {
            self.stack.push(Value::Float(value));
        }
    }
    pub fn push_native_ref(&mut self, value: NativeRef) {
        if self.admit() {
            self.stack.push(Value::NativeRef(value));
        }
    }
    pub fn push_null(&mut self) {
        if self.admit() {
            self.stack.push(Value::Null);
        }
    }
    /// Return a handle issued by the current session's heap.
    pub fn push_gate(&mut self, handle: HeapRef) {
        if self.admit() {
            self.stack.push(if handle.is_null() { Value::Null } else { Value::HeapRef(handle) });
        }
    }
    pub fn push_string(&mut self, text: &str) -> Result<(), VmFault> {
        self.push_string_with_len(text.len(), &mut |writer| writer.write_str(text))
    }
    pub fn push_string_with_len(
        &mut self,
        length: usize,
        writer: &mut dyn FnMut(&mut dyn std::fmt::Write) -> std::fmt::Result,
    ) -> Result<(), VmFault> {
        if !self.admit() {
            return self.failure.clone().map_or(Ok(()), Err);
        }
        match self.strings.build(length, writer) {
            Ok(content) => {
                self.stack.push(Value::String(content));
                Ok(())
            }
            Err(error) => {
                self.failure = Some(error.clone());
                Err(error)
            }
        }
    }
    pub fn push_utf8_lossy(&mut self, bytes: &[u8]) -> Result<(), VmFault> {
        let mut length = 0usize;
        lossy_chunks(bytes, &mut |part| {
            length = length.checked_add(part.len()).ok_or(std::fmt::Error)?;
            Ok(())
        })
        .map_err(|_| self.size_overflow())?;
        self.push_string_with_len(length, &mut |writer| {
            lossy_chunks(bytes, &mut |part| writer.write_str(part))
        })
    }
    pub fn push_hex(&mut self, bytes: &[u8]) -> Result<(), VmFault> {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let length = bytes.len().checked_mul(2).ok_or_else(|| self.size_overflow())?;
        self.push_string_with_len(length, &mut |writer| {
            for &byte in bytes {
                let pair = [HEX[(byte >> 4) as usize], HEX[(byte & 15) as usize]];
                writer.write_str(std::str::from_utf8(&pair).expect("ASCII hex"))?;
            }
            Ok(())
        })
    }
    pub fn push_joined<'s, I: Iterator<Item = &'s str> + Clone>(
        &mut self,
        parts: I,
        separator: &str,
    ) -> Result<(), VmFault> {
        let mut length = 0usize;
        for (index, part) in parts.clone().enumerate() {
            if index > 0 {
                length = length.checked_add(separator.len()).ok_or_else(|| self.size_overflow())?;
            }
            length = length.checked_add(part.len()).ok_or_else(|| self.size_overflow())?;
        }
        self.push_string_with_len(length, &mut |writer| {
            for (index, part) in parts.clone().enumerate() {
                if index > 0 {
                    writer.write_str(separator)?;
                }
                writer.write_str(part)?;
            }
            Ok(())
        })
    }
}

fn lossy_chunks(
    mut bytes: &[u8],
    emit: &mut dyn FnMut(&str) -> std::fmt::Result,
) -> std::fmt::Result {
    while !bytes.is_empty() {
        match std::str::from_utf8(bytes) {
            Ok(valid) => {
                emit(valid)?;
                break;
            }
            Err(error) => {
                let valid = error.valid_up_to();
                emit(std::str::from_utf8(&bytes[..valid]).expect("validated prefix"))?;
                emit("\u{fffd}")?;
                match error.error_len() {
                    Some(invalid) => bytes = &bytes[valid + invalid..],
                    None => break,
                }
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    struct RejectStrings;
    impl GuestStringAllocator for RejectStrings {
        fn byte_limit(&self) -> u64 {
            0
        }
        fn build(
            &mut self,
            _length: usize,
            _writer: &mut dyn FnMut(&mut dyn std::fmt::Write) -> std::fmt::Result,
        ) -> Result<Arc<str>, VmFault> {
            panic!("unexpected string allocation")
        }
    }
    #[test]
    fn native_results_cannot_grow_the_reserved_buffer_or_exceed_the_signature() {
        let mut stack = Vec::with_capacity(8);
        let capacity = stack.capacity();
        let mut strings = RejectStrings;
        let mut ret = HostReturn::new(&mut stack, 1, &mut strings);
        ret.push_int(7);
        ret.push_int(8);
        assert!(ret.overflowed());
        assert_eq!(stack, vec![Value::Int64(7)]);
        assert_eq!(stack.capacity(), capacity);
        let mut empty = Vec::new();
        let mut ret = HostReturn::new(&mut empty, 1, &mut strings);
        ret.push_null();
        assert!(ret.overflowed());
        assert!(empty.is_empty());
        assert_eq!(empty.capacity(), 0);
    }

    #[test]
    fn typed_scalar_group_requires_exact_reserved_output() {
        let mut stack = Vec::with_capacity(3);
        let mut strings = RejectStrings;
        let reference = NativeRef::issue(7, 9).unwrap();
        let mut ret = HostReturn::new(&mut stack, 3, &mut strings);
        assert!(ret.can_write_exact(3));
        assert!(!ret.can_write_exact(2));
        ret.push_i32(1);
        ret.push_f64(2.5);
        ret.push_native_ref(reference);
        assert!(!ret.overflowed());
        assert_eq!(stack, vec![Value::Int32(1), Value::Float(2.5), Value::NativeRef(reference)]);
    }

    struct Collect;
    impl GuestStringAllocator for Collect {
        fn byte_limit(&self) -> u64 {
            u64::MAX
        }
        fn build(
            &mut self,
            length: usize,
            writer: &mut dyn FnMut(&mut dyn std::fmt::Write) -> std::fmt::Result,
        ) -> Result<Arc<str>, VmFault> {
            let mut text = String::new();
            writer(&mut text).unwrap();
            assert_eq!(text.len(), length);
            Ok(Arc::from(text))
        }
    }
    #[test]
    fn measured_native_encoding_matches_utf8_lossy_hex_and_join_semantics() {
        for bytes in [
            b"plain".as_slice(),
            "é猫".as_bytes(),
            &[0xff, 0xe2, 0x82],
            &[0xf0, 0x80, 0x80, 0x80, 0x61, 0xc2, 0xa9],
            &[],
        ] {
            let mut stack = Vec::with_capacity(1);
            let mut allocator = Collect;
            let mut ret = HostReturn::new(&mut stack, 1, &mut allocator);
            ret.push_utf8_lossy(bytes).unwrap();
            assert_eq!(stack, vec![Value::string(String::from_utf8_lossy(bytes).as_ref())]);
        }
        for byte in 0..=255u8 {
            let bytes = [b'a', byte, b'b', byte];
            let mut stack = Vec::with_capacity(1);
            let mut allocator = Collect;
            HostReturn::new(&mut stack, 1, &mut allocator).push_utf8_lossy(&bytes).unwrap();
            assert_eq!(stack, vec![Value::string(String::from_utf8_lossy(&bytes).as_ref())]);
        }
        let mut stack = Vec::with_capacity(2);
        let mut allocator = Collect;
        let mut ret = HostReturn::new(&mut stack, 2, &mut allocator);
        ret.push_hex(&[0, 0x12, 0xab, 0xff]).unwrap();
        ret.push_joined(["", "é", "猫"].into_iter(), ";").unwrap();
        assert_eq!(stack, vec![Value::string("0012abff"), Value::string(";é;猫")]);
    }

    #[test]
    fn full_native_result_buffer_does_not_invoke_string_allocator() {
        let mut stack = Vec::with_capacity(1);
        let mut allocator = RejectStrings;
        let mut ret = HostReturn::new(&mut stack, 0, &mut allocator);
        ret.push_string("ignored").unwrap();
        assert!(ret.overflowed());
        assert!(stack.is_empty());
    }
}
