use crate::log::{LogBody, LogEvent, LogFilter, LogLevel, LogSource};
use serde::Serialize;
use serde_json::{Value, json};
use std::collections::VecDeque;
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::Instant;

const RETAINED_BYTES: usize = 8 * 1024 * 1024;
const MAX_RECORD_BYTES: usize = 15 * 1024;

#[derive(Clone, Copy, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LogHealth {
    pub filtered: u64,
    pub rejected_payload: u64,
    pub quota: u64,
    pub eviction: u64,
    pub transport: u64,
}

pub struct LogService {
    events: VecDeque<LogEvent>,
    sizes: VecDeque<usize>,
    retained_bytes: usize,
    capacity: usize,
    next_seq: Option<u64>,
    sealed: bool,
    origin: Instant,
    minimum_level: LogLevel,
    pub health: LogHealth,
    pub logs_count: Arc<AtomicU32>,
}

impl LogService {
    pub fn new(capacity: usize) -> Self {
        let capacity = capacity.clamp(1, 4096);
        Self {
            events: VecDeque::with_capacity(capacity),
            sizes: VecDeque::with_capacity(capacity),
            retained_bytes: 0,
            capacity,
            next_seq: Some(0),
            sealed: false,
            origin: Instant::now(),
            minimum_level: LogLevel::Trace,
            health: LogHealth::default(),
            logs_count: Arc::new(AtomicU32::new(0)),
        }
    }

    pub fn elapsed_ms(&self) -> u64 {
        self.origin.elapsed().as_millis() as u64
    }

    pub fn enabled(&self, level: LogLevel) -> bool {
        !self.sealed && level >= self.minimum_level
    }

    pub fn set_minimum_level(&mut self, level: LogLevel) {
        self.minimum_level = level;
    }

    pub fn seal(&mut self) -> Option<u64> {
        self.sealed = true;
        self.last_seq()
    }

    #[cfg(test)]
    fn log(
        &mut self,
        ts_ms: u64,
        frame: u64,
        level: LogLevel,
        source: LogSource,
        tag: u16,
        msg: String,
    ) {
        let body = LogBody::native(
            "test.log",
            "test",
            "{text}",
            [("text", super::LogValue::String(msg))],
            tag,
        );
        self.emit(ts_ms, frame, level, source, body);
    }

    pub fn emit(
        &mut self,
        ts_ms: u64,
        frame: u64,
        level: LogLevel,
        source: LogSource,
        body: Option<LogBody>,
    ) -> bool {
        if self.sealed {
            return false;
        }
        if !self.enabled(level) {
            self.health.filtered = self.health.filtered.saturating_add(1);
            return false;
        }
        let (Some(body), Some(seq)) = (body, self.next_seq) else {
            self.health.rejected_payload = self.health.rejected_payload.saturating_add(1);
            return false;
        };
        let event = LogEvent { seq, ts_ms, frame, level, source, body };
        let encoded_size = serde_json::to_vec(&event).expect("validated event").len();
        if encoded_size > MAX_RECORD_BYTES {
            self.health.rejected_payload = self.health.rejected_payload.saturating_add(1);
            return false;
        }
        while self.events.len() >= self.capacity
            || self.retained_bytes + encoded_size > RETAINED_BYTES
        {
            self.events.pop_front();
            self.retained_bytes -= self.sizes.pop_front().expect("parallel size queue");
            self.health.eviction = self.health.eviction.saturating_add(1);
        }
        self.events.push_back(event);
        self.sizes.push_back(encoded_size);
        self.retained_bytes += encoded_size;
        self.next_seq = seq.checked_add(1);
        self.logs_count.fetch_add(1, Ordering::Relaxed);
        true
    }

    pub fn reset_count(&mut self) {
        self.logs_count.store(0, Ordering::Relaxed);
    }

    pub fn get_recent(&self, n: usize) -> Vec<LogEvent> {
        self.events.iter().rev().take(n).cloned().collect::<Vec<_>>().into_iter().rev().collect()
    }

    pub fn get_after(&self, seq: u64) -> Vec<LogEvent> {
        self.events.iter().filter(|e| e.seq > seq).cloned().collect()
    }

    /// Non-destructive page in native sequence order. A null cursor includes zero.
    pub fn get_page(&self, after: Option<u64>, limit: usize) -> Vec<LogEvent> {
        self.events
            .iter()
            .filter(|event| after.is_none_or(|seq| event.seq > seq))
            .take(limit)
            .cloned()
            .collect()
    }

    pub fn wire_page(
        &self,
        session: &str,
        after: Option<u64>,
        limit: usize,
        bytes: usize,
    ) -> Option<Value> {
        self.wire_page_filtered(session, after, limit, bytes, None)
    }

    pub fn wire_page_filtered(
        &self,
        session: &str,
        after: Option<u64>,
        limit: usize,
        bytes: usize,
        filter: Option<&LogFilter>,
    ) -> Option<Value> {
        let (oldest, newest) = self.sequence_bounds();
        if after.is_some_and(|after| newest.is_none_or(|newest| after > newest)) {
            return None;
        }
        let gap = oldest.is_some_and(|oldest| match after {
            None => oldest > 0,
            Some(after) => after.saturating_add(1) < oldest,
        });
        let mut page = json!({
            "sessionId":session,"logEpoch":0,"events":[],
            "oldestSequence":oldest,"newestSequence":newest,"nextAfterSequence":after,
            "gap":gap,"overflow":self.health.eviction > 0,"health":self.health
        });
        // Reserve digits for page cursor growth and account for JSON escaping as admitted.
        let mut size = serde_json::to_vec(&page).expect("page").len() + 20;
        let start = match (after, oldest) {
            (Some(after), Some(oldest)) if after >= oldest => (after - oldest + 1) as usize,
            _ => 0,
        };
        let mut matched = 0;
        for (event, record_size) in self.events.range(start..).zip(self.sizes.range(start..)) {
            if matched == limit {
                break;
            }
            if filter.is_some_and(|filter| !filter.matches(event)) {
                page["nextAfterSequence"] = json!(event.seq);
                continue;
            }
            if size + record_size + 1 > bytes {
                break;
            }
            size += record_size + 1;
            matched += 1;
            page["events"].as_array_mut().expect("event array").push(event.wire());
            page["nextAfterSequence"] = json!(event.seq);
        }
        Some(page)
    }

    /// Retained bounds, independent of any reader's progress.
    pub fn sequence_bounds(&self) -> (Option<u64>, Option<u64>) {
        (self.events.front().map(|event| event.seq), self.last_seq())
    }

    pub fn last_seq(&self) -> Option<u64> {
        self.events.back().map(|e| e.seq)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ring_buffer_capacity() {
        let mut service = LogService::new(3);
        service.log(100, 1, LogLevel::Info, LogSource::Pos, 0, "Log 1".to_string());
        service.log(110, 1, LogLevel::Info, LogSource::Pos, 0, "Log 2".to_string());
        service.log(120, 1, LogLevel::Info, LogSource::Pos, 0, "Log 3".to_string());

        assert_eq!(service.events.len(), 3);
        assert_eq!(service.events[0].body.message(), "Log 1");

        service.log(130, 1, LogLevel::Info, LogSource::Pos, 0, "Log 4".to_string());
        assert_eq!(service.events.len(), 3);
        assert_eq!(service.events[0].body.message(), "Log 2");
        assert_eq!(service.events[2].body.message(), "Log 4");
    }

    #[test]
    fn test_get_recent() {
        let mut service = LogService::new(10);
        for i in 0..5 {
            service.log(i as u64, 1, LogLevel::Info, LogSource::Pos, 0, format!("Log {}", i));
        }

        let recent = service.get_recent(2);
        assert_eq!(recent.len(), 2);
        assert_eq!(recent[0].body.message(), "Log 3");
        assert_eq!(recent[1].body.message(), "Log 4");
    }

    #[test]
    fn test_get_after() {
        let mut service = LogService::new(10);
        for i in 0..5 {
            service.log(i as u64, 1, LogLevel::Info, LogSource::Pos, 0, format!("Log {}", i));
        }

        let after = service.get_after(2); // seqs are 0, 1, 2, 3, 4. Should return 3 and 4.
        assert_eq!(after.len(), 2);
        assert_eq!(after[0].body.message(), "Log 3");
        assert_eq!(after[1].body.message(), "Log 4");
    }

    #[test]
    fn pages_preserve_zero_requery_and_retained_bounds() {
        let mut service = LogService::new(3);
        assert_eq!(service.sequence_bounds(), (None, None));
        assert!(service.get_page(None, 2).is_empty());
        for i in 0..3 {
            service.log(i, i, LogLevel::Info, LogSource::Pos, 7, format!("{i}"));
        }
        assert_eq!(service.sequence_bounds(), (Some(0), Some(2)));
        for _ in 0..2 {
            let page = service.get_page(None, 2);
            assert_eq!(page.iter().map(|event| event.seq).collect::<Vec<_>>(), vec![0, 1]);
        }
        assert_eq!(service.get_page(Some(1), 2)[0].seq, 2);
        assert!(service.get_page(Some(2), 2).is_empty());
        service.log(3, 3, LogLevel::Info, LogSource::Pos, 7, "next".into());
        assert_eq!(service.sequence_bounds(), (Some(1), Some(3)));
        assert_eq!(service.get_page(Some(2), 2)[0].seq, 3);
        assert_eq!(service.get_page(None, 10).len(), 3);
    }

    #[test]
    fn byte_retention_counts_actual_json_and_pages_within_transport_budget() {
        let mut service = LogService::new(4096);
        for _ in 0..800 {
            // Escapes six bytes per byte of payload, twice per record.
            service.log(0, 0, LogLevel::Info, LogSource::Pos, 0, "\u{1}".repeat(1024));
        }
        assert!(service.events.len() < 800);
        assert!(service.retained_bytes <= RETAINED_BYTES);
        let page = service.wire_page(&"a".repeat(32), None, 32, 16 * 1024 - 32).unwrap();
        assert_eq!(page["gap"], true);
        assert_eq!(page["health"]["eviction"], json!(800 - service.events.len()));
        assert_eq!(page["events"].as_array().unwrap().len(), 1);
        assert!(serde_json::to_vec(&page).unwrap().len() + 32 <= 16 * 1024);
    }

    #[test]
    fn filtered_and_rejected_attempts_do_not_allocate_sequence_and_seal_is_stable() {
        let mut service = LogService::new(3);
        service.set_minimum_level(LogLevel::Warn);
        assert!(!service.emit(0, 0, LogLevel::Trace, LogSource::Pos, None));
        assert!(!service.emit(0, 0, LogLevel::Warn, LogSource::Pos, None));
        assert_eq!(service.health.filtered, 1);
        assert_eq!(service.health.rejected_payload, 1);
        assert_eq!(service.last_seq(), None);
        service.log(0, 0, LogLevel::Error, LogSource::Pos, 0, "admitted".into());
        assert_eq!(service.seal(), Some(0));
        service.log(0, 0, LogLevel::Error, LogSource::Pos, 0, "sealed".into());
        assert_eq!(service.seal(), Some(0));
        assert_eq!(service.wire_page("stream", Some(0), 32, 4096).unwrap()["events"], json!([]));
    }

    #[test]
    fn page_cursors_preserve_large_unsigned_sequences() {
        let mut service = LogService::new(3);
        service.next_seq = Some(u64::MAX - 2);
        service.log(0, 0, LogLevel::Info, LogSource::Pos, 0, "first".into());
        service.log(0, 0, LogLevel::Info, LogSource::Pos, 0, "second".into());
        assert_eq!(service.get_page(Some(u64::MAX - 2), 1)[0].seq, u64::MAX - 1);
        service.log(0, 0, LogLevel::Info, LogSource::Pos, 0, "last".into());
        service.log(0, 0, LogLevel::Info, LogSource::Pos, 0, "exhausted".into());
        assert_eq!(service.last_seq(), Some(u64::MAX));
        assert_eq!(service.health.rejected_payload, 1);
        assert!(service.get_page(Some(u64::MAX), 1).is_empty());
        assert_eq!(service.wire_page("max", Some(u64::MAX), 1, 4096).unwrap()["events"], json!([]));
    }
}
