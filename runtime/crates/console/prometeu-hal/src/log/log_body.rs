use serde::de::{Error, MapAccess, Visitor};
use serde::{Deserialize, Deserializer, Serialize};
use std::collections::BTreeMap;
use std::fmt;

pub const GUEST_PACKET_BYTES: usize = 2048;
pub const GUEST_SCALAR_BYTES: usize = 256;
pub const NATIVE_BODY_BYTES: usize = 8192;

#[derive(Clone, Debug, PartialEq)]
pub enum LogValue {
    String(String),
    Int32(i32),
    Int64(i64),
    Uint64(u64),
    Float64(f64),
    Boolean(bool),
    Null,
}

impl LogValue {
    fn scalar_bytes(&self) -> usize {
        match self {
            Self::String(value) => value.len(),
            Self::Int32(_) => 4,
            Self::Int64(_) | Self::Uint64(_) | Self::Float64(_) => 8,
            Self::Boolean(_) => 1,
            Self::Null => 0,
        }
    }

    fn render(&self) -> String {
        match self {
            Self::String(value) => value.clone(),
            Self::Int32(value) => value.to_string(),
            Self::Int64(value) => value.to_string(),
            Self::Uint64(value) => value.to_string(),
            Self::Float64(value) => value.to_string(),
            Self::Boolean(value) => value.to_string(),
            Self::Null => "null".into(),
        }
    }
}

impl Serialize for LogValue {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        use serde::ser::SerializeStruct;
        let mut object = serializer.serialize_struct("LogValue", 2)?;
        macro_rules! fields {
            ($kind:literal, $value:expr) => {{
                object.serialize_field("type", $kind)?;
                object.serialize_field("value", &$value)?;
            }};
        }
        match self {
            Self::String(value) => fields!("string", value),
            Self::Int32(value) => fields!("int32", value),
            Self::Int64(value) => fields!("int64", value.to_string()),
            Self::Uint64(value) => fields!("uint64", value.to_string()),
            Self::Float64(value) => fields!("float64", value),
            Self::Boolean(value) => fields!("boolean", value),
            Self::Null => fields!("null", ()),
        }
        object.end()
    }
}

impl<'de> Deserialize<'de> for LogValue {
    fn deserialize<D: Deserializer<'de>>(decoder: D) -> Result<Self, D::Error> {
        #[derive(Deserialize)]
        #[serde(deny_unknown_fields)]
        struct Typed {
            #[serde(rename = "type")]
            kind: String,
            value: serde_json::Value,
        }
        let Typed { kind, value } = Typed::deserialize(decoder)?;
        let decoded = match kind.as_str() {
            "string" => value.as_str().map(|value| Self::String(value.into())),
            "int32" => value.as_i64().and_then(|value| i32::try_from(value).ok()).map(Self::Int32),
            "int64" => canonical(value.as_str()).map(Self::Int64),
            "uint64" => canonical(value.as_str()).map(Self::Uint64),
            "float64" => value.as_f64().filter(|value| value.is_finite()).map(Self::Float64),
            "boolean" => value.as_bool().map(Self::Boolean),
            "null" if value.is_null() => Some(Self::Null),
            _ => None,
        };
        decoded.ok_or_else(|| D::Error::custom("invalid typed log value"))
    }
}

fn canonical<T: std::str::FromStr + ToString>(text: Option<&str>) -> Option<T> {
    let text = text?;
    text.parse::<T>().ok().filter(|value| value.to_string() == text)
}

pub(super) fn identifier(value: &str, max_bytes: usize) -> bool {
    !value.is_empty()
        && value.len() <= max_bytes
        && value.bytes().all(|byte| byte.is_ascii_alphanumeric() || b"._-".contains(&byte))
}

pub(super) fn properties<'de, D: Deserializer<'de>>(
    decoder: D,
) -> Result<BTreeMap<String, LogValue>, D::Error> {
    struct Properties;
    impl<'de> Visitor<'de> for Properties {
        type Value = BTreeMap<String, LogValue>;

        fn expecting(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result {
            out.write_str("at most 16 unique log properties")
        }

        fn visit_map<M: MapAccess<'de>>(self, mut entries: M) -> Result<Self::Value, M::Error> {
            let mut result = BTreeMap::new();
            while let Some(key) = entries.next_key::<String>()? {
                if result.len() >= 16 || result.contains_key(&key) {
                    return Err(M::Error::custom("duplicate or excess log properties"));
                }
                result.insert(key, entries.next_value()?);
            }
            Ok(result)
        }
    }
    decoder.deserialize_map(Properties)
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Body {
    name: String,
    category: String,
    template: String,
    #[serde(deserialize_with = "properties")]
    properties: BTreeMap<String, LogValue>,
    #[serde(default)]
    tag: u16,
}

/// A validated, owned body and its rendered projection.
#[derive(Clone, Debug, PartialEq)]
pub struct LogBody {
    body: Body,
    message: String,
}

impl LogBody {
    pub fn from_guest(packet: &str) -> Option<Self> {
        if packet.len() > GUEST_PACKET_BYTES {
            return None;
        }
        let body: Body = serde_json::from_str(packet).ok()?;
        if body.properties.values().map(LogValue::scalar_bytes).sum::<usize>() > GUEST_SCALAR_BYTES
        {
            return None;
        }
        Self::validate(body, GUEST_SCALAR_BYTES)
    }

    pub fn native(
        name: &str,
        category: &str,
        template: &str,
        properties: impl IntoIterator<Item = (&'static str, LogValue)>,
        tag: u16,
    ) -> Option<Self> {
        if !identifier(name, 96)
            || category.is_empty()
            || category.len() > 64
            || template.len() > NATIVE_BODY_BYTES
        {
            return None;
        }
        let mut fields = BTreeMap::new();
        for (key, value) in properties {
            if fields.len() == 16 || fields.insert(key.into(), value).is_some() {
                return None;
            }
        }
        if fields.values().map(LogValue::scalar_bytes).sum::<usize>() > NATIVE_BODY_BYTES {
            return None;
        }
        let body = Body {
            name: name.into(),
            category: category.into(),
            template: template.into(),
            properties: fields,
            tag,
        };
        if serde_json::to_vec(&body).ok()?.len() > NATIVE_BODY_BYTES {
            return None;
        }
        Self::validate(body, NATIVE_BODY_BYTES)
    }

    fn validate(body: Body, message_limit: usize) -> Option<Self> {
        if !identifier(&body.name, 96)
            || body.category.is_empty()
            || body.category.len() > 64
            || body.properties.iter().any(|(key, value)| {
                !identifier(key, 48)
                    || matches!(value, LogValue::Float64(number) if !number.is_finite())
            })
        {
            return None;
        }
        let mut message = String::new();
        let mut rest = body.template.as_str();
        while let Some(i) = rest.find(['{', '}']) {
            message.push_str(&rest[..i]);
            rest = &rest[i..];
            if rest.starts_with("{{") || rest.starts_with("}}") {
                message.push_str(&rest[..1]);
                rest = &rest[2..];
            } else {
                let (key, tail) = rest.strip_prefix('{')?.split_once('}')?;
                message.push_str(&body.properties.get(key)?.render());
                rest = tail;
            }
            if message.len() > message_limit {
                return None;
            }
        }
        message.push_str(rest);
        (message.len() <= message_limit).then_some(Self { body, message })
    }

    pub fn message(&self) -> &str {
        &self.message
    }

    pub fn tag(&self) -> u16 {
        self.body.tag
    }

    pub fn name(&self) -> &str {
        &self.body.name
    }

    pub fn property(&self, key: &str) -> Option<&LogValue> {
        self.body.properties.get(key)
    }

    pub(super) fn serializable(&self) -> impl Serialize + '_ {
        &self.body
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn packet(template: &str, data: Value) -> String {
        json!({"name":"test.event","category":"test","template":template,"properties":data})
            .to_string()
    }

    #[test]
    fn fixtures_render_and_roundtrip_all_scalar_types() {
        let fixtures: Vec<Value> =
            serde_json::from_str(include_str!("../../../../../devtools/log-events/events.json"))
                .unwrap();
        for row in fixtures {
            let body = LogBody::from_guest(&row["packet"].to_string()).unwrap();
            assert_eq!(body.message(), row["message"].as_str().unwrap());
            assert_eq!(serde_json::to_value(body.serializable()).unwrap(), row["packet"]);
        }
    }

    #[test]
    fn guest_checks_all_three_byte_budgets_independently() {
        let value = json!({"text":{"type":"string","value":"é".repeat(128)}});
        let full = packet("{text}", value.clone());
        assert_eq!(LogBody::from_guest(&full).unwrap().message().len(), 256);
        assert!(LogBody::from_guest(&packet("{text}a", value)).is_none());
        let oversized = json!({"text":{"type":"string","value":"é".repeat(129)}});
        assert!(LogBody::from_guest(&packet("nothing rendered", oversized)).is_none());
        let padded = format!("{full}{}", " ".repeat(GUEST_PACKET_BYTES - full.len()));
        assert!(LogBody::from_guest(&padded).is_some());
        assert!(LogBody::from_guest(&format!("{padded} ")).is_none());
    }

    #[test]
    fn guest_rejects_malformed_and_duplicate_fields_without_projection() {
        for template in ["{missing}", "{", "}", "{{{missing}", "}}}"] {
            assert!(LogBody::from_guest(&packet(template, json!({}))).is_none());
        }
        let num = json!({"n":{"type":"uint64","value":"01"}});
        assert!(LogBody::from_guest(&packet("{n}", num)).is_none());
        assert!(LogBody::from_guest(r#"{"name":"x","category":"x","template":"{x}","properties":{"x":{"type":"null","value":null},"x":{"type":"null","value":null}}}"#).is_none());
        assert!(LogBody::from_guest(r#"{"name":"x","category":"x","template":"{x}","properties":{"x":{"type":"float64","value":1e999}}}"#).is_none());
        assert!(
            LogBody::native("vm.test", "vm", "{n}", [("n", LogValue::Float64(f64::NAN))], 0)
                .is_none()
        );
    }
}
