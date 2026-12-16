use prometeu_bytecode::Value;
use prometeu_hal::log::{GUEST_PACKET_BYTES, LogValue};
use prometeu_hal::{HostReturn, vm_fault::VmFault};
use serde::Serialize;
use std::io::{self, Write};

struct Packet(Vec<u8>);

impl Write for Packet {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if bytes.len() > GUEST_PACKET_BYTES - self.0.len() {
            return Err(io::Error::other("guest log packet exceeds byte limit"));
        }
        self.0.extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn field_json(args: &[Value]) -> Option<String> {
    let [Value::String(key), Value::Int32(kind), value] = args else { return None };
    if key.is_empty()
        || key.len() > 48
        || !key.bytes().all(|byte| byte.is_ascii_graphic() && !b"{}".contains(&byte))
    {
        return None;
    }
    let value = match (kind, value) {
        (0, Value::String(value)) if value.len() <= 256 => LogValue::String(value.to_string()),
        (1, Value::Int32(value)) => LogValue::Int32(*value),
        (2, Value::Int64(value)) => LogValue::Int64(*value),
        (3, Value::Int64(value)) => LogValue::Uint64(*value as u64),
        (4, Value::Float(value)) if value.is_finite() => LogValue::Float64(*value),
        (5, Value::Boolean(value)) => LogValue::Boolean(*value),
        (6, Value::Null | Value::Int32(0)) => LogValue::Null,
        _ => return None,
    };
    let mut packet = Packet(Vec::new());
    serde_json::to_writer(&mut packet, &**key).ok()?;
    packet.write_all(b":").ok()?;
    serde_json::to_writer(&mut packet, &value).ok()?;
    String::from_utf8(packet.0).ok()
}

pub(super) fn encode_field(args: &[Value], ret: &mut HostReturn<'_>) -> Result<(), VmFault> {
    let input = args
        .iter()
        .map(|value| match value {
            Value::String(string) => string.len().min(GUEST_PACKET_BYTES),
            _ => 1,
        })
        .sum::<usize>();
    let encoded = field_json(args).unwrap_or_default();
    ret.byte_arrays()?.charge_work((input + encoded.len()) as u64);
    ret.push_string(&encoded)
}

#[derive(Serialize)]
struct EventHeader<'a> {
    name: &'a str,
    category: &'a str,
    template: &'a str,
    tag: u16,
}

fn event_json(args: &[Value], ret: &mut HostReturn<'_>) -> Option<String> {
    let [
        Value::String(name),
        Value::String(category),
        Value::String(template),
        Value::Int32(tag),
        Value::HeapRef(fields),
    ] = args
    else {
        return None;
    };
    if name.len() > 96 || category.len() > 64 || template.len() > GUEST_PACKET_BYTES {
        return None;
    }
    let tag = u16::try_from(*tag).ok()?;
    let arrays = ret.byte_arrays().ok()?;
    arrays.charge_work((name.len() + category.len() + template.len()) as u64);
    let mut packet = Packet(Vec::new());
    let serialized =
        serde_json::to_writer(&mut packet, &EventHeader { name, category, template, tag });
    arrays.charge_work(packet.0.len() as u64);
    serialized.ok()?;
    packet.0.pop();
    packet.write_all(b",\"properties\":{").ok()?;
    let available = GUEST_PACKET_BYTES.checked_sub(packet.0.len() + 2)?;
    let fields = arrays.read_log_fields(*fields, available)?;
    let field_bytes = fields.iter().map(|field| field.len()).sum::<usize>();
    if field_bytes + fields.len().saturating_sub(1) > available
        || fields.iter().any(|field| field.is_empty())
    {
        return None;
    }
    for (index, field) in fields.iter().enumerate() {
        if index != 0 {
            packet.write_all(b",").ok()?;
        }
        packet.write_all(field.as_bytes()).ok()?;
    }
    packet.write_all(b"}}").ok()?;
    arrays.charge_work((field_bytes + fields.len() + packet.0.len()) as u64);
    String::from_utf8(packet.0).ok()
}

pub(super) fn encode_event(args: &[Value], ret: &mut HostReturn<'_>) -> Result<(), VmFault> {
    let encoded = event_json(args, ret).unwrap_or_default();
    ret.push_string(&encoded)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn encodes_escaped_strings_and_exact_scalar_values() {
        let cases = [
            (0, Value::string("\"\\\r\n\t🦀"), json!({"type":"string","value":"\"\\\r\n\t🦀"})),
            (1, Value::Int32(i32::MIN), json!({"type":"int32","value":i32::MIN})),
            (2, Value::Int64(i64::MIN), json!({"type":"int64","value":"-9223372036854775808"})),
            (3, Value::Int64(-1), json!({"type":"uint64","value":"18446744073709551615"})),
            (4, Value::Float(1.25), json!({"type":"float64","value":1.25})),
            (5, Value::Boolean(true), json!({"type":"boolean","value":true})),
            (6, Value::Int32(0), json!({"type":"null","value":null})),
        ];
        for (kind, value, expected) in cases {
            let field = field_json(&[Value::string("value"), Value::Int32(kind), value]).unwrap();
            let actual: serde_json::Value = serde_json::from_str(&format!("{{{field}}}")).unwrap();
            assert_eq!(actual["value"], expected);
        }
    }

    #[test]
    fn rejects_oversized_invalid_and_non_finite_fields() {
        for args in [
            [Value::string("value"), Value::Int32(0), Value::string("x".repeat(257))],
            [Value::string("bad key"), Value::Int32(1), Value::Int32(4)],
            [Value::string("value"), Value::Int32(4), Value::Float(f64::INFINITY)],
            [Value::string("value"), Value::Int32(1), Value::Int64(4)],
        ] {
            assert!(field_json(&args).is_none());
        }
    }
}
