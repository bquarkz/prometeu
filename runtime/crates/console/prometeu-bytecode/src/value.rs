use serde::{Deserialize, Serialize};
use std::cell::Cell;
use std::cmp::Ordering;
use std::sync::Arc;

thread_local! {
    static STRING_MATERIALIZATION_COUNT: Cell<u64> = const { Cell::new(0) };
}

/// Opaque handle that references an object stored in the VM heap.
///
/// Handles belong to the heap/session that issued them. Native boundaries must
/// preserve that provenance. Generation zero is reserved; compact null is (0, 0).
#[repr(C, align(8))]
#[derive(Debug, Copy, Clone, Eq, PartialEq, Hash, Serialize, Deserialize)]
pub struct HeapRef {
    pub index: u32,
    pub generation: u32,
}

impl HeapRef {
    pub const NULL: Self = Self { index: 0, generation: 0 };
    pub const fn is_null(self) -> bool {
        self.index == 0 && self.generation == 0
    }
}

/// Opaque, host-issued native identity. Guest bytecode cannot construct or
/// serialize this value. The issuing service validates both components before use.
#[repr(C)]
#[derive(Clone, Copy, PartialEq, Eq, Hash)]
pub struct NativeRef {
    origin: u64,
    token: u64,
}

impl NativeRef {
    pub const NULL: Self = Self { origin: 0, token: 0 };
    /// For trusted runtime services only; zero is reserved as invalid.
    pub fn issue(origin: u64, token: u64) -> Option<Self> {
        (origin != 0 && token != 0).then_some(Self { origin, token })
    }
    pub fn belongs_to(self, origin: u64) -> bool {
        self.origin == origin
    }
    pub fn token(self) -> u64 {
        self.token
    }
    pub fn is_null(self) -> bool {
        self.origin == 0 && self.token == 0
    }
}

impl std::fmt::Debug for NativeRef {
    fn fmt(&self, out: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        out.write_str("NativeRef(<opaque>)")
    }
}

/// Session-bound handle to one immutable directory entry. A zero image is unbound.
#[derive(Debug, Default, Copy, Clone, Eq, PartialEq, Hash)]
pub struct RomRef {
    pub image: u64,
    pub entry: u32,
}

/// Immutable view of a collection descriptor inside a particular image and asset.
#[derive(Debug, Default, Copy, Clone, Eq, PartialEq, Hash)]
pub struct RomCollection {
    pub image: u64,
    pub entry: u32,
    pub field: u32,
}

pub type RomArray = RomCollection;

/// Represents any piece of data that can be stored on the VM stack or in globals.
///
/// This enum is a physical carrier, not a semantic type declaration. Registry
/// boundaries validate exact types and complete multi-slot groups. Arithmetic
/// instructions may have their own numeric promotion rules; those rules do not
/// authorize implicit conversions at typed storage or call boundaries.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(untagged)]
pub enum Value {
    /// 32-bit signed integer. Used for most loop counters and indices.
    Int32(i32),
    /// 64-bit signed integer. Used for large numbers and timestamps.
    Int64(i64),
    /// 64-bit double precision float. Used for physics and complex math.
    Float(f64),
    /// Boolean value (true/false).
    Boolean(bool),
    /// UTF-8 string. Strings are immutable and usually come from the Constant Pool.
    String(Arc<str>),
    /// A handle to an object on the heap (opaque reference).
    HeapRef(HeapRef),
    /// Process-local identity issued by a trusted native service.
    #[serde(skip)]
    NativeRef(NativeRef),
    #[serde(skip)]
    RomRef(RomRef),
    #[serde(skip)]
    RomArray(RomArray),
    #[serde(skip)]
    RomMap(RomCollection),
    #[serde(skip)]
    RomRefMap(RomCollection),
    #[serde(skip)]
    RomRefArray(RomCollection),
    /// Represents the absence of a value (equivalent to `null` or `undefined`).
    Null,
}

impl PartialEq for Value {
    fn eq(&self, other: &Self) -> bool {
        match (self, other) {
            (Value::Int32(a), Value::Int32(b)) => a == b,
            (Value::Int64(a), Value::Int64(b)) => a == b,
            (Value::Int32(a), Value::Int64(b)) => *a as i64 == *b,
            (Value::Int64(a), Value::Int32(b)) => *a == *b as i64,
            (Value::Float(a), Value::Float(b)) => a == b,
            (Value::Int32(a), Value::Float(b)) => *a as f64 == *b,
            (Value::Float(a), Value::Int32(b)) => *a == *b as f64,
            (Value::Int64(a), Value::Float(b)) => *a as f64 == *b,
            (Value::Float(a), Value::Int64(b)) => *a == *b as f64,
            (Value::Boolean(a), Value::Boolean(b)) => a == b,
            (Value::String(a), Value::String(b)) => a == b,
            (Value::HeapRef(a), Value::HeapRef(b)) => a == b,
            (Value::NativeRef(a), Value::NativeRef(b)) => a == b,
            (Value::RomRef(a), Value::RomRef(b)) => a == b,
            (Value::RomArray(a), Value::RomArray(b)) => a == b,
            (Value::RomMap(a), Value::RomMap(b)) => a == b,
            (Value::RomRefMap(a), Value::RomRefMap(b)) => a == b,
            (Value::RomRefArray(a), Value::RomRefArray(b)) => a == b,
            (Value::Null, Value::Null) => true,
            _ => false,
        }
    }
}

impl PartialOrd for Value {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        match (self, other) {
            (Value::Int32(a), Value::Int32(b)) => a.partial_cmp(b),
            (Value::Int64(a), Value::Int64(b)) => a.partial_cmp(b),
            (Value::Int32(a), Value::Int64(b)) => (*a as i64).partial_cmp(b),
            (Value::Int64(a), Value::Int32(b)) => a.partial_cmp(&(*b as i64)),
            (Value::Float(a), Value::Float(b)) => a.partial_cmp(b),
            (Value::Int32(a), Value::Float(b)) => (*a as f64).partial_cmp(b),
            (Value::Float(a), Value::Int32(b)) => a.partial_cmp(&(*b as f64)),
            (Value::Int64(a), Value::Float(b)) => (*a as f64).partial_cmp(b),
            (Value::Float(a), Value::Int64(b)) => a.partial_cmp(&(*b as f64)),
            (Value::Boolean(a), Value::Boolean(b)) => a.partial_cmp(b),
            (Value::String(a), Value::String(b)) => a.partial_cmp(b),
            _ => None,
        }
    }
}

impl Value {
    pub fn string<S>(value: S) -> Self
    where
        S: Into<Arc<str>>,
    {
        STRING_MATERIALIZATION_COUNT.with(|count| count.set(count.get() + 1));
        Value::String(value.into())
    }

    pub fn as_float(&self) -> Option<f64> {
        match self {
            Value::Int32(i) => Some(*i as f64),
            Value::Int64(i) => Some(*i as f64),
            Value::Float(f) => Some(*f),
            _ => None,
        }
    }

    pub fn as_integer(&self) -> Option<i64> {
        match self {
            Value::Int32(i) => Some(*i as i64),
            Value::Int64(i) => Some(*i),
            Value::Float(f) => Some(*f as i64),
            _ => None,
        }
    }

    pub fn append_to_string(&self, out: &mut String) {
        self.write_text(out).expect("writing into String is infallible");
    }

    /// Writes existing Value text without allocating a String, so bounded
    /// callers can measure and reserve with their own fmt::Write sink.
    pub fn write_text(&self, out: &mut impl std::fmt::Write) -> std::fmt::Result {
        match self {
            Value::Int32(i) => write!(out, "{}", i),
            Value::Int64(i) => write!(out, "{}", i),
            Value::Float(f) => write!(out, "{}", f),
            Value::Boolean(b) => write!(out, "{}", b),
            Value::String(s) => out.write_str(s),
            Value::HeapRef(r) => write!(out, "[HeapRef {}:{}]", r.index, r.generation),
            Value::NativeRef(_) => out.write_str("[NativeRef]"),
            Value::RomRef(_)
            | Value::RomArray(_)
            | Value::RomMap(_)
            | Value::RomRefArray(_)
            | Value::RomRefMap(_) => out.write_str("[ROM]"),
            Value::Null => out.write_str("null"),
        }
    }

    pub fn string_len_hint(&self) -> usize {
        match self {
            Value::String(s) => s.len(),
            Value::RomRef(_)
            | Value::RomArray(_)
            | Value::RomMap(_)
            | Value::RomRefArray(_)
            | Value::RomRefMap(_) => 5,
            Value::Null => 4,
            Value::Boolean(true) => 4,
            Value::Boolean(false) => 5,
            Value::Int32(i) => i.to_string().len(),
            Value::Int64(i) => i.to_string().len(),
            Value::Float(f) => f.to_string().len(),
            Value::HeapRef(r) => 11 + r.index.to_string().len() + r.generation.to_string().len(),
            Value::NativeRef(_) => 11,
        }
    }

    #[allow(clippy::inherent_to_string)]
    pub fn to_string(&self) -> String {
        let mut out = String::with_capacity(self.string_len_hint());
        self.append_to_string(&mut out);
        out
    }
}

pub fn string_materialization_count() -> u64 {
    STRING_MATERIALIZATION_COUNT.with(Cell::get)
}

#[cfg(test)]
mod tests {
    #[test]
    #[cfg(target_pointer_width = "64")]
    fn native_ref_preserves_existing_value_footprint() {
        assert_eq!(std::mem::size_of::<super::Value>(), 24);
        assert_eq!(std::mem::align_of::<super::Value>(), 8);
    }

    #[test]
    fn native_refs_do_not_expose_identity_or_coerce_to_integers() {
        let a = super::NativeRef::issue(1, 2).unwrap();
        let b = super::NativeRef::issue(2, 2).unwrap();
        assert_ne!(a, b);
        assert!(super::NativeRef::issue(0, 2).is_none());
        assert!(super::NativeRef::issue(1, 0).is_none());
        let value = super::Value::NativeRef(a);
        assert_eq!(value.to_string(), "[NativeRef]");
        assert!(value.as_integer().is_none());
        assert!(value.as_float().is_none());
    }
    use super::*;

    #[test]
    fn test_value_equality() {
        assert_eq!(Value::Int32(10), Value::Int32(10));
        assert_eq!(Value::Int64(10), Value::Int64(10));
        assert_eq!(Value::Int32(10), Value::Int64(10));
        assert_eq!(Value::Int64(10), Value::Int32(10));
        assert_eq!(Value::Float(10.5), Value::Float(10.5));
        assert_eq!(Value::Int32(10), Value::Float(10.0));
        assert_eq!(Value::Float(10.0), Value::Int32(10));
        assert_eq!(Value::Int64(10), Value::Float(10.0));
        assert_eq!(Value::Float(10.0), Value::Int64(10));
        assert_ne!(Value::Int32(10), Value::Int32(11));
        assert_ne!(Value::Int64(10), Value::Int64(11));
        assert_ne!(Value::Int32(10), Value::Int64(11));
        assert_ne!(Value::Int32(10), Value::Float(10.1));
        assert_eq!(Value::Boolean(true), Value::Boolean(true));
        assert_ne!(Value::Boolean(true), Value::Boolean(false));
        assert_eq!(Value::String("oi".into()), Value::String("oi".into()));
        assert_eq!(Value::Null, Value::Null);
    }

    #[test]
    fn test_value_conversions() {
        let v_int32 = Value::Int32(42);
        assert_eq!(v_int32.as_float(), Some(42.0));
        assert_eq!(v_int32.as_integer(), Some(42));

        let v_int64 = Value::Int64(42);
        assert_eq!(v_int64.as_float(), Some(42.0));
        assert_eq!(v_int64.as_integer(), Some(42));

        let v_float = Value::Float(42.7);
        assert_eq!(v_float.as_float(), Some(42.7));
        assert_eq!(v_float.as_integer(), Some(42));

        let v_bool = Value::Boolean(true);
        assert_eq!(v_bool.as_float(), None);
        assert_eq!(v_bool.as_integer(), None);
    }
}
