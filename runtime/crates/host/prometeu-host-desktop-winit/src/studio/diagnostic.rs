use super::wire::{CONTROL_LIMIT, invalid};
use prometeu_system::CrashReport;
use serde_json::{Value, json};
use std::io;

// Account for the length-delimited protobuf payload, sequence, and request fields.
const JSON_LIMIT: usize = CONTROL_LIMIT - 64;

pub(super) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn bound_strings(value: &mut Value, limit: usize) -> bool {
    match value {
        Value::String(text) if text.len() > limit => {
            let mut end = limit;
            while !text.is_char_boundary(end) {
                end -= 1;
            }
            text.truncate(end);
            true
        }
        Value::Array(items) => {
            items.iter_mut().fold(false, |changed, item| bound_strings(item, limit) | changed)
        }
        Value::Object(items) => {
            items.values_mut().fold(false, |changed, item| bound_strings(item, limit) | changed)
        }
        _ => false,
    }
}

pub(super) fn payload(
    report: &CrashReport,
    session: &[u8; 16],
    program: Option<[u8; 32]>,
    tick: u64,
    final_log_sequence: Option<u64>,
) -> io::Result<Vec<u8>> {
    let mut fault = report.diagnostic();
    let mut truncated = bound_strings(&mut fault, 8192);
    let envelope = |fault: &Value, truncated| {
        json!({"schemaVersion":1,"sessionId":hex(session),
        "programSha256":program.map(|p|hex(&p)),"tick":tick,"truncated":truncated,"finalLogSequence":final_log_sequence,"fault":fault})
    };
    let mut bytes =
        serde_json::to_vec(&envelope(&fault, truncated)).map_err(|e| invalid(&e.to_string()))?;
    if bytes.len() > JSON_LIMIT {
        // Preserve machine identity and location even when rich init detail is too large.
        fault = json!({"kind":fault["kind"],"pc":fault["pc"],"summary":fault["summary"],
            "trap":fault["trap"],"message":fault["message"],
            "initError":{"code":fault["initError"]["code"],"detailsOmitted":true}});
        // JSON escaping can expand a UTF-8 byte sixfold; reserve space for that too.
        bound_strings(&mut fault, 2048);
        truncated = true;
        bytes = serde_json::to_vec(&envelope(&fault, truncated))
            .map_err(|e| invalid(&e.to_string()))?;
    }
    if bytes.len() > JSON_LIMIT {
        return Err(invalid("Studio fault exceeds control limit"));
    }
    Ok(bytes)
}

pub(super) fn host_payload(kind: &str, message: &str, session: &[u8; 16], tick: u64) -> Vec<u8> {
    let mut fault = json!({"kind": kind, "summary": message, "pc": null});
    // A single string with worst-case JSON escaping still fits the control budget.
    let truncated = bound_strings(&mut fault, 8192);
    serde_json::to_vec(&json!({"schemaVersion":1,"sessionId":hex(session),"programSha256":null,
        "tick":tick,"truncated":truncated,"fault":fault}))
    .expect("serializable diagnostic")
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unicode_is_bounded_and_machine_location_is_preserved() {
        let report = CrashReport::VmPanic { message: "😀".repeat(20_000), pc: Some(42) };
        let bytes = payload(&report, &[1; 16], Some([2; 32]), 7, Some(8)).unwrap();
        assert!(bytes.len() <= JSON_LIMIT);
        let value: Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(value["fault"]["pc"], 42);
        assert_eq!(value["truncated"], true);
        assert_eq!(value["programSha256"], "02".repeat(32));
        assert_eq!(value["fault"]["message"].as_str().unwrap().len(), 8192);
    }

    #[test]
    fn escaped_text_also_fits_the_wire_budget() {
        let report = CrashReport::VmPanic { message: "\u{1}".repeat(30_000), pc: None };
        let bytes = payload(&report, &[1; 16], None, u64::MAX, None).unwrap();
        assert!(bytes.len() <= JSON_LIMIT);
        let value: Value = serde_json::from_slice(&bytes).unwrap();
        assert!(value["fault"]["pc"].is_null());
        assert!(value["programSha256"].is_null());
        assert_eq!(value["truncated"], true);
    }

    #[test]
    fn fault_fits_protobuf_envelope_with_largest_correlation_id() {
        use super::super::wire::{
            Writer,
            pb::{self, envelope::Payload},
        };
        let report = CrashReport::VmPanic { message: "\u{1}".repeat(30_000), pc: Some(42) };
        let value = payload(&report, &[1; 16], Some([2; 32]), u64::MAX, Some(u64::MAX)).unwrap();
        let mut encoded = Vec::new();
        Writer::new(&mut encoded)
            .send(u64::MAX, Payload::Fault(pb::Bytes { value, ..Default::default() }))
            .unwrap();
        assert!(encoded.len() - 4 <= CONTROL_LIMIT);
    }
}
