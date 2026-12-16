# Structured logging

This contract separates events from their rendering and applies to Runtime, game,
headless and Studio adapters. Ordinary output text is not a source of inferred
native severity, identities or source frames.

## Event body and values

An event body is `{name, category, template, properties, tag}`. `name` is a stable
semantic identifier (ASCII letters, digits, dot, underscore and hyphen, up to 96
bytes). `category` identifies the emitting component (up to 64 bytes). `template`
is UTF-8, uses `{key}` placeholders and `{{`/`}}` literal braces. Every placeholder
must resolve to a property; malformed templates and duplicate keys are rejected.
Properties are a JSON object with unique keys (the name alphabet, up to 48 bytes) and explicit tagged values:
`{ "type": "string", "value": "commit" }`. Supported types are `string`,
`int32`, `int64`, `uint64`, `float64`, `boolean`, and `null`. The two 64-bit integer
types use canonical decimal strings; comparisons use decoded exact integer values.
Floats must be finite. Null uses `{"type":"null","value":null}` and is distinct from an absent key. A maximum
of 16 scalar properties is admitted. No guest heap handle survives admission.

The guest entry point is `log.emit(level, event_json)`, with capability LOG and
a new registry identity. JSON is a typed transport encoding, not rendered output.
An optional `log.enabled(level)` check precedes expensive argument construction;
the host still checks admission. Levels 0 through 4 are trace, debug, info, warn,
and error. An entire event is admitted atomically or rejected before sequence
allocation. Invalid attempts count toward bounded per-application work.

The existing guest message ceiling remains 256 UTF-8 bytes for rendered text.
Aggregate guest scalar data is limited to 256 bytes (UTF-8 strings, 4/8-byte numeric
values, one-byte booleans and zero-byte null). The newly introduced encoded event
metadata budget is bounded separately: the full guest JSON packet is at most
2048 bytes. This does not enlarge the existing message or ten-emissions-per-app-
per-logical-frame limit. Templates/keys/metadata are included in packet accounting.
Payload work must be checked and charged; quotas and packet length precede costly
decoding where possible. Neither silent truncation of properties nor partial
admission is allowed. Native encoded bodies are limited to 8192 bytes.

## Native envelope and pages

The host retains sequence, timestampMs (elapsed monotonic milliseconds), frame,
level, source, appId and tag from the emitting runtime. The structured body adds
name, category, template and typed properties; `message` is its rendered projection.
Source values remain pos, hub, vm, fs and app; appId is a canonical complete
UUIDv4 string for app and null for all other sources. Native title identity changes
require headless protocol 2.0 and Play 4.0; the guest structured body ABI is unchanged.
All native uint64 envelope values and cursors must be decoded without floating
point intermediates. Studio adds its reception time rather than replacing the
native timestamp. Source/build/frame/operation are optional outside their domain.

A log page carries sessionId, logEpoch, events, oldestSequence, newestSequence,
nextAfterSequence, gap, overflow, and health counters. Identity is the stream
qualified by producer session, epoch and sequence. Overlapping pages are
deduplicated by identity; conflicting content under one identity is an integrity
error. Overflow is historical eviction; gap is unread history lost by this reader.
Drops before sequence allocation are exposed independently. Read operations do
not execute, reset or advance the VM. Frame reset does not renumber the log stream.

Runtime retention is at most 4096 records and 8 MiB of encoded records; Studio
retention is at most 2048 records and 4 MiB. Object/index/temporary memory remains
bounded separately by packet, field, record and queue limits. Health remains
queryable even when a data queue is full. Filtered, rejected-payload, quota,
eviction, transport and local retention counters must remain distinguishable. Runtime `health` exposes
unsigned counters `filtered`, `rejectedPayload`, `quota`, `eviction` and
`transport`. A producer that exceeds the full wire record budget is rejected
before a sequence is allocated. Complete encoded records, including the rendered
projection, must also fit within 15 KiB to leave space for the Play page envelope.

## Play delivery

The structured-log Play revision requires coordinated peers and explicit support
for log reads. Version/capability disagreement fails before guest execution.
The first delivery mode uses read-by-cursor batches on the control connection,
with at most one outstanding log read. Initial budgets are 32 records and 16 KiB
per encoded response, 50 ms poll cadence and one queued log response. Control,
heartbeat and terminal messages retain their existing priority and deadlines.
Logs must not fill or block the control queue, and rendering never runs on the
control reader thread. Actual envelope escaping counts toward the byte bound.

Stop seals the execution stream, publishes its final watermark and allows bounded
non-executing drain before close. Initial drain budget is 500 ms within existing
command/terminal deadlines. A consumer reports complete, known loss, or unknown
tail and its final admitted cursor. Reading a sealed stream cannot emit into that
same stream. Abrupt termination never implies a complete log tail. Dedicated
push transport is not part of this initial contract.

## Qualification budgets

Before qualification runs, record build profile, revisions, hardware, warm-up,
duration, repetitions, payload distribution and active applications. Compare
disabled-before-construction, enabled and slow-reader workloads. Initial targets
are p95 display delay <=250 ms for the declared sustainable workload and p99 tick
overhead <=0.5 ms against the same-build baseline. Existing 5-second control and
2-second terminal deadlines remain upper bounds. Include one app at 600 attempts/s,
multi-app bursts, a one-second stalled reader, startup, Pause, Stop, Fault and
abrupt termination. No test may replace missing events with fabricated identities
or declare a complete tail from historical overflow alone.
