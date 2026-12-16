//! Title identity v1: complete UUIDv4 and persistent SHA-256; never a truncated integer or a physical card ID.
use serde::{Deserialize, Deserializer, Serialize, Serializer, de::Error};
use std::{fmt, str::FromStr};

/// Identity scheme version, independent of cartridge, catalog and image versions.
pub const TITLE_IDENTITY_VERSION: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct AppId([u8; 16]);
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub struct IdentityDigest([u8; 32]);

fn decode<const N: usize>(text: &str) -> Result<[u8; N], &'static str> {
    if text.len() != N * 2 {
        return Err("invalid identity length");
    }
    let mut bytes = [0; N];
    for (out, pair) in bytes.iter_mut().zip(text.as_bytes().as_chunks::<2>().0) {
        let digit = |b| match b {
            b'0'..=b'9' => Ok(b - b'0'),
            b'a'..=b'f' => Ok(b - b'a' + 10),
            _ => Err("identity requires lowercase hexadecimal"),
        };
        *out = digit(pair[0])? * 16 + digit(pair[1])?;
    }
    Ok(bytes)
}
impl AppId {
    /// Reserved identity for native system/render work without a cartridge.
    pub const SYSTEM: Self = Self([
        0x86, 0xba, 0x26, 0x37, 0x39, 0xd4, 0x42, 0xba, 0x9b, 0x32, 0xc0, 0x74, 0x1e, 0x4c, 0x61,
        0x26,
    ]);
    pub const fn bytes(self) -> [u8; 16] {
        self.0
    }
}
impl IdentityDigest {
    pub const fn bytes(self) -> [u8; 32] {
        self.0
    }
}
impl FromStr for AppId {
    type Err = &'static str;
    fn from_str(text: &str) -> Result<Self, Self::Err> {
        if text.len() != 36
            || !text.is_ascii()
            || [8, 13, 18, 23].iter().any(|&i| text.as_bytes()[i] != b'-')
        {
            return Err("app_id requires canonical UUIDv4");
        }
        let hex: String = text.chars().filter(|&c| c != '-').collect();
        let bytes = decode::<16>(&hex)?;
        if bytes[6] >> 4 != 4 || bytes[8] >> 6 != 2 {
            return Err("app_id requires UUID version 4 and RFC 4122 variant");
        }
        Ok(Self(bytes))
    }
}
impl FromStr for IdentityDigest {
    type Err = &'static str;
    fn from_str(text: &str) -> Result<Self, Self::Err> {
        decode(text).map(Self)
    }
}
impl fmt::Display for AppId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (i, b) in self.0.iter().enumerate() {
            if [4, 6, 8, 10].contains(&i) {
                f.write_str("-")?;
            }
            write!(f, "{b:02x}")?;
        }
        Ok(())
    }
}
impl fmt::Display for IdentityDigest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for b in self.0 {
            write!(f, "{b:02x}")?;
        }
        Ok(())
    }
}
macro_rules! string_codec {
    ($kind:ty) => {
        impl Serialize for $kind {
            fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
                serializer.collect_str(self)
            }
        }
        impl<'de> Deserialize<'de> for $kind {
            fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
                let text = String::deserialize(deserializer)?;
                text.parse().map_err(D::Error::custom)
            }
        }
    };
}
string_codec!(AppId);
string_codec!(IdentityDigest);

impl Default for AppId {
    fn default() -> Self {
        Self::SYSTEM
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn shared_vectors_preserve_all_bytes_and_reject_invalid_wire_values() {
        let vectors: serde_json::Value = serde_json::from_str(include_str!(
            "../../../../../docs/specs/cartridge/fixtures/title-identity-v1.json"
        ))
        .unwrap();
        assert_eq!(vectors["identityVersion"], TITLE_IDENTITY_VERSION);
        let ids: Vec<AppId> = vectors["uuids"]
            .as_array()
            .unwrap()
            .iter()
            .enumerate()
            .map(|(i, v)| {
                let id: AppId = serde_json::from_value(v.clone()).unwrap();
                assert_eq!(id.to_string(), v.as_str().unwrap());
                let hex: String = id.bytes().iter().map(|b| format!("{b:02x}")).collect();
                assert_eq!(hex, vectors["uuidBytesHex"][i].as_str().unwrap());
                assert_eq!(serde_json::to_value(id).unwrap(), *v);
                id
            })
            .collect();
        assert_ne!(ids[0], ids[1]);
        assert_eq!(&ids[0].bytes()[12..], &ids[1].bytes()[12..]);
        for v in vectors["invalidUuids"].as_array().unwrap() {
            assert!(serde_json::from_value::<AppId>(v.clone()).is_err(), "{v}");
        }
        for v in vectors["invalidDigests"].as_array().unwrap() {
            assert!(serde_json::from_value::<IdentityDigest>(v.clone()).is_err(), "{v}");
        }
        let digest: IdentityDigest = serde_json::from_value(vectors["sha256"].clone()).unwrap();
        let other: IdentityDigest =
            serde_json::from_value(vectors["conflictingSha256"].clone()).unwrap();
        assert_ne!(digest, other);
        assert_eq!(serde_json::to_value(digest).unwrap(), vectors["sha256"]);
    }
}
