use crate::log::{LogBody, LogLevel, LogSource};
use crate::title_identity::AppId;
use serde::Serialize;

#[derive(Debug, Clone)]
pub struct LogEvent {
    pub seq: u64,
    pub ts_ms: u64,
    pub frame: u64,
    pub level: LogLevel,
    pub source: LogSource,
    pub body: LogBody,
}

impl Serialize for LogEvent {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct Event<'a, B> {
            sequence: u64,
            frame: u64,
            timestamp_ms: u64,
            level: &'static str,
            source: &'static str,
            app_id: Option<AppId>,
            message: &'a str,
            #[serde(flatten)]
            body: B,
        }
        let (source, app_id) = self.source.wire();
        Event {
            sequence: self.seq,
            frame: self.frame,
            timestamp_ms: self.ts_ms,
            level: self.level.wire(),
            source,
            app_id,
            message: self.body.message(),
            body: self.body.serializable(),
        }
        .serialize(serializer)
    }
}

impl LogEvent {
    pub fn wire(&self) -> serde_json::Value {
        serde_json::to_value(self).expect("validated event")
    }
}
