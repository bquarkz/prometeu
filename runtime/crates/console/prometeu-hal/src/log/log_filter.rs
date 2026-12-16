use super::log_body::{identifier, properties};
use super::{LogEvent, LogValue};
use serde::Deserialize;
use std::collections::BTreeMap;

/// Headless view predicates. Filtering never affects producer admission or retention.
#[derive(Debug, Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct LogFilter {
    name: Option<String>,
    sources: Vec<String>,
    severities: Vec<String>,
    text: Option<String>,
    #[serde(deserialize_with = "properties")]
    properties: BTreeMap<String, LogValue>,
}

impl LogFilter {
    pub fn is_valid(&self) -> bool {
        self.name.as_ref().is_none_or(|name| identifier(name, 96))
            && self.sources.len() <= 5
            && self.sources.iter().all(|source| {
                ["pos", "hub", "vm", "fs", "app"]
                    .iter()
                    .any(|known| source.eq_ignore_ascii_case(known))
            })
            && self.severities.len() <= 5
            && self.severities.iter().all(|severity| {
                matches!(severity.as_str(), "trace" | "debug" | "info" | "warn" | "error")
            })
            && self.text.as_ref().is_none_or(|text| text.len() <= 256)
            && self.properties.keys().all(|key| identifier(key, 48))
    }

    pub(super) fn matches(&self, event: &LogEvent) -> bool {
        self.name.as_ref().is_none_or(|name| name == event.body.name())
            && (self.sources.is_empty()
                || self
                    .sources
                    .iter()
                    .any(|source| source.eq_ignore_ascii_case(event.source.wire().0)))
            && (self.severities.is_empty()
                || self.severities.iter().any(|level| level == event.level.wire()))
            && self.text.as_ref().is_none_or(|text| event.body.message().contains(text))
            && self
                .properties
                .iter()
                .all(|(key, value)| event.body.property(key).is_some_and(|field| field == value))
    }
}
