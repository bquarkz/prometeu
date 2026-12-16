# Studio Play Protocol v3

This protocol belongs to the interactive desktop host. It does not extend or replace
the deterministic headless automation protocol. The mode and Java adapter are
implemented and exercised on macOS ARM64 with the qualified release umbrella
installation. Protocol fixtures alone do not qualify a binary or other platforms.

The Studio starts `prometeu-runtime --studio --run <directory>` directly. No native
window/event loop is created in this mode. The parent listens on two ephemeral IPv4
loopback ports: control/input and video. Both connect/authenticate before readiness.
The parent sends a BOOTSTRAP message through private child stdin and closes stdin.
Bootstrap payload: session ID (16 bytes), random token (32 bytes), control/video ports
(u16 each), disposable-save selection (u8: 0 persistent, 1 explicitly disposable),
and expected PBX SHA-256 (32 raw bytes). The payload is exactly 85 bytes.
Token material must not appear in arguments or logs. No reconnect or automatic restart.

All integer fields use little-endian encoding. Messages have this 32-byte header:

| Offset | Type | Meaning |
| --- | --- | --- |
| 0 | 4 bytes | ASCII PST1 |
| 4 / 6 | u16 / u16 | major 4 / minor 0 |
| 8 / 10 | u16 / u16 | type / flags (zero) |
| 12 | u32 | payload bytes, validated before allocation |
| 16 | u64 | strictly increasing nonzero sequence per direction/channel |
| 24 | u64 | request correlation, zero for unsolicited messages |

Types: HELLO=1, READY=2, START=3, PAUSE=4, RESUME=5, STOP=6, RESULT=7,
INPUT=8, FRAME=9, FRAME_RECEIVED=10, PING=11, PONG=12, ERROR=13,
STOPPED=14, BOOTSTRAP=15, FAULT=16, LOG_READ=17, LOG_PAGE=18, LOG_DRAINED=19,
DEBUG_REQUEST=20, DEBUG_RESPONSE=21, DEBUG_STOPPED=22, DEBUG_FRAME_STOPPED=23,
DEBUG_STEP_FAILED=24, DEBUG_SOURCE_STOPPED=25. Unknown types/flags/versions, invalid sizes, replay,
invalid UTF-8 and truncated messages fail the connection. Control payload limit is
64 KiB; FRAME limit is 16 MiB including metadata. Overflow is rejected.

| Message | Payload |
| --- | --- |
| HELLO | session[16], token[32], role u8 (control=1, video=2) |
| READY | width/height/fps/format u32; actual PBX SHA-256[32]; structured_logs_v1 support u8=1; UTF-8 runtime version in remaining bytes |
| START / PAUSE / RESUME / STOP / PING | empty; nonzero request ID for commands |
| RESULT | command u16, status u16 (0 success, 1 invalid state, 2 save blocked), input epoch u64, tick u64, UTF-8 diagnostic remainder |
| INPUT | input epoch u64, buttons u16, reserved u16=0, touch x/y i32 |
| FRAME | session[16], input epoch u64, frame ID u64, width/height/stride/format u32, pixels |
| FRAME_RECEIVED | input epoch u64, frame ID u64 |
| PONG | input epoch u64, tick u64, state u32 (0 ready, 1 running, 2 paused) |
| ERROR | bounded UTF-8 JSON host-error envelope, unsolicited request=0 |
| FAULT | bounded UTF-8 JSON VM-fault envelope, unsolicited request=0 |
| STOPPED | nullable u64 final log sequence; correlated with successful STOP |
| LOG_READ | nullable u64 exclusive cursor; nonzero request ID |
| LOG_PAGE | bounded UTF-8 JSON native log page, correlated with LOG_READ |
| LOG_DRAINED | nullable u64 final admitted cursor and u8 outcome (0 complete, 1 known loss, 2 unknown tail); nonzero request ID |
| DEBUG_REQUEST | bounded debugger operation, nonzero request ID; see below |
| DEBUG_RESPONSE | UTF-8 JSON, correlated with DEBUG_REQUEST |
| DEBUG_STOPPED | epoch u64, next PC u64; unsolicited request=0 |
| DEBUG_FRAME_STOPPED | epoch u64, next PC u64 after logical frame completion; unsolicited request=0 |
| DEBUG_STEP_FAILED | epoch u64 after the frame-step deadline; unsolicited request=0 |
| DEBUG_SOURCE_STOPPED | epoch u64, next mapped PC u64; unsolicited request=0 |

## Debug transport extension

The optional transport extension is advertised by the suffix
`+studio-debug-wire-v1` on the READY runtime version. A client MUST NOT send
debug messages when the suffix is absent. The suffix advertises the operations
below; it does not advertise a complete debugger UI. An older
client may treat the version as opaque and continue ordinary Play unchanged.

DEBUG_REQUEST begins with operation u8 and the current input epoch u64. Operations
1, 3 and 4 carry start u32 and count u16 for source mappings, call frames and
globals respectively. Operation 2 carries PC u32 and enabled u8 (0 or 1).
Operation 5 carries frame index u32, start u32 and count u16 for local slots.
Operation 6 has no further fields and requests the completion of one logical frame.
Operation 7 carries mode u8: 1 step into, 2 step over, 3 step out.
Operation 8 carries start u32 and count u16 and lists installed breakpoint PCs in
ascending order, with the total number of entries.
An implementation supporting primitive writes additionally advertises
`+studio-debug-write-v1` before the debug-wire suffix. Operation 9 carries domain
u8 (0 global, 1 local), frame u32, slot u32, type u8 and value bits u64. Types
1, 2, 3 and 4 are respectively int32, int64, finite float64 and boolean. Int32
uses the low 32 bits and boolean is 0 or 1. Writes require the current paused
epoch and an existing frame and slot; the stored runtime value MUST have exactly
the requested primitive type. Invalid values, stale epochs, unavailable frames,
wrong types and writes while running MUST be rejected without mutation. A
successful response confirms domain, frame and slot. The Studio client exposes
editing only for compiler-identified scalar primitives, never references or
individual slots of composite values.
Counts are 1..128; this host returns at most 16 entries per page and reports
`limit: 16`. Indices use slots and frames are numbered from the current frame.
Mapping queries and breakpoint changes or listings are also accepted while running;
frame and value reads require an actual pause. Every response includes the current `epoch`; a stale request returns
`error: "stale_epoch"`. Missing symbols, unavailable domains and invalid ranges
are reported as `symbols_unavailable`, `domain_unavailable` and `invalid_range`
respectively. A breakpoint is accepted only at a PC with one
unambiguous source span in the loaded image. Strings are truncated to 256 Unicode
scalar values with an explicit `truncated` flag and are not writable.

After a breakpoint stops execution, the host increments the epoch, neutralizes
input and emits DEBUG_STOPPED with the PC of the next instruction. Clients MUST
discard observations from older epochs and frame selections. Replies must be
correlated with requests; an older reply MUST NOT replace current state. The host
only emits this event after receiving a debug request on the current session.
For operation 6, an accepted response carries the request's epoch and
`accepted: true`; the host increments its epoch, runs the existing logical-frame
scheduler with neutral input, and emits DEBUG_FRAME_STOPPED at completion. A
breakpoint reached first produces DEBUG_STOPPED instead. If completion does not
occur within five seconds, the host pauses and emits DEBUG_STEP_FAILED; no PC is
invented. Each outcome advances the epoch again. Normal controls remain serialized
on the same connection, and gameplay input is not admitted during the step.
Operation 7 requires a mapped starting instruction, and step out requires a caller.
The host runs bounded instruction slices using the normal logical-frame cycle budget.
It stops at the next mapped source span in the requested call-depth relation, or
emits DEBUG_STOPPED if a breakpoint is reached first. Unmapped intermediate PCs
are skipped. If no mapped stopping point can be reached within five seconds, the
host pauses and emits DEBUG_STEP_FAILED rather than inventing a source location.

## Program identity and diagnostics

The host MUST hash the exact PBX bytes supplied to VM initialization, rather than
reopening the path or echoing the expected digest. READY MUST carry that actual
identity. The host MUST reject a mismatch before READY and Studio MUST compare
READY against the prepared compilation before START. The host retains the observed
identity after firmware removes a crashed VM session, for its final diagnostic.
Play v1, v2 and v3 peers are incompatible. Version 4 log-page appId fields use
canonical complete UUIDv4 strings (null outside app sources); never uint32. Studio must require the structured log
support byte before START. Save policy is unchanged. Existing exact native
bundle qualification and artifact guards remain required.

Both terminal envelopes have this shape:

```json
{
  "schemaVersion": 1,
  "sessionId": "03030303030303030303030303030303",
  "programSha256": "abababababababababababababababababababababababababababababababab",
  "tick": 7,
  "truncated": false,
  "finalLogSequence": 16,
  "fault": {
    "kind": "vm_trap", "pc": 42, "summary": "...",
    "trap": {
      "pc": 42, "code": 10, "opcode": 35, "message": "...",
      "span": {"file_id": 7, "start": 18, "end": 23}, "resource": null
    }
  }
}
```

`programSha256` is a JSON string or null, never the literal text "null". `tick` is
an unsigned 64-bit integer. FAULT's `fault` is the canonical CrashReport projection
also used by headless: `vm_trap` includes unsigned 32-bit PC/code, unsigned 16-bit
opcode, message, nullable span and resource; `vm_panic` includes message and
nullable PC; `vm_init` includes `initError` and null PC. A span uses compilation-local
file ID and half-open UTF-8 byte offsets, all unsigned 32-bit fields. It is optional. A trap MUST carry a known
program digest; an initialization failure may have no confirmed digest. The
consumer rejects inconsistent top-level/trap PCs and mismatched session/program.

An explicit trap may carry `trap.causeCode`, an integer from 1 through 65535.
It is omitted for a generic trap. It is valid only for `TRAP_EXPLICIT` (code 2)
from `TRAP_CAUSE` (opcode 6). Cause 1 means that an iteration version check
detected a changed collection. Unknown nonzero causes are preserved and displayed
generically; a missing field is likewise generic, including for older hosts.
The PC and optional span identify the check, not the earlier modifying write.

FAULT includes `finalLogSequence`, a nullable unsigned 64-bit watermark.

ERROR omits the watermark and uses `kind=load|host|transport|watchdog`, summary,
null PC and null program digest. It MUST NOT claim an executed source location.
Categories are producer facts, not parsed log text. Failures before authenticated
channels exist are reported locally by Studio as preparation/connection failures.

Each diagnostic string is limited to 8 KiB UTF-8 at a character boundary. The whole
envelope MUST fit the 64 KiB control limit, including JSON escaping. Rich detail may
be omitted and strings shortened further to fit, with `truncated=true`; category,
numeric code, PC and span are preserved. Studio validates types, integer ranges,
UTF-8, identity, nesting (maximum 32) and size before publishing neutral values.

Terminal messages are flushed with a bounded 2-second observation before channels
close. Studio drains terminal control after process exit or video EOF with a
bounded wait, and preserves the first structured failure as the primary cause.
Consequent EOF/teardown MUST NOT replace it with a generic connection diagnostic.
An unreachable peer cannot be promised delivery. Cleanup and ownership still wait
for actual process exit. No token or source text enters these envelopes.

## Execution and presentation

The host MUST start its background IO worker before potentially blocking platform
audio initialization. A memory-card mount admitted during host setup must be able
to progress before the first firmware/VM tick, under its existing deadlines. This
does not authorize advancing the guest before START or weakening save watchdogs.

Pixel format 1 is compact RGBA8: R,G,B,A bytes, stride equal to width. Never memcpy
native u32 `0xRRGGBBAA` as wire pixels. FRAME metadata occupies 48 bytes; dimensions
must match readiness and payload length exactly. Zoom is entirely a Studio concern.
INPUT bits 0..11 are up/down/left/right/a/b/x/y/l/r/start/select; bit 12 is touch.
Other bits are invalid. Apply samples in order at the canonical tick boundary; this
does not introduce event retention beyond canonical button sampling.

The machine starts only after START. Pause suspends simulation/audio and neutralizes
input; resume retains the same execution. A new input epoch invalidates queued input
across pause/resume. PAUSE is also admitted in READY: a subsequent START arms execution
while retaining that pause, and only an explicit RESUME begins ticks. This lets focus
loss during startup take effect before the first game tick. Control and heartbeat work
while paused. Stop preserves the
existing save/teardown checks; save refusal is a RESULT and keeps the session alive.
An explicitly disposable session permits discarding only its selected transient data.

Frame publication never waits for IO or presentation. One frame can be in flight;
FRAME_RECEIVED releases credit after full reception/validation, not after painting.
The sender selects the most recent complete publication when credit is available.
It must finish a partly written message or fail. The receiver drains independently
of the FX thread and replaces only an unowned pending complete image. Three local
receiver buffers cover receive, pending and FX-copy ownership; WritableImage owns its
own pixels. At most one pending FX notification is permitted.

Handshake deadline: 10 seconds. Command deadline: 5 seconds. Heartbeat interval:
1 second, failed after 5 seconds without valid control progress. Video silence while
paused and slow FX painting are not connection failures. Unexpected EOF on either
required channel or malformed data ends the runtime and reports available logs.
The Studio confirms exit and cleanup before releasing execution ownership; it does
not claim failed-process saves were flushed or rolled back. Normal EOF after STOPPED
is expected. Termination uses a 2-second bounded wait and a further 2-second forced
termination observation when required. The child also exits on lost parent control.

Language-neutral fixtures live in `devtools/studio-protocol/fixtures/` and are consumed
by both codecs. Qualification includes fragmented IO, invalid payloads, late session
messages, slow painting/sending, failure of each channel and headless regressions.

## Structured log reads and terminal drain

The event and page schema is defined in [Structured logging](11c-structured-logging.md).
`sessionId` is the lowercase 32-character hexadecimal Play session identity and
`logEpoch` is zero. The first log cursor is absent. A nullable binary cursor is
encoded as one presence byte followed by a little-endian u64. Presence zero
requires eight zero bytes, and presence one admits every u64, including zero and
the maximum value.

The consumer sends at most one outstanding LOG_READ at a 50 ms cadence. No
log page advances the runtime. LOG_PAGE includes at most 32 events and fits
in 16 KiB including header, page metadata and JSON escaping. Control messages
use their existing queue. The runtime services them before scheduling a log
response; at most one log response can be pending. Heartbeats work while
paused and during terminal drain.

Successful STOP and VM FAULT seal the log stream and announce its final
watermark. The host can serve LOG_READ for up to 500 ms after delivering
that terminal message. It ends the drain upon accepting LOG_DRAINED or at
the deadline. The consumer can report complete only when its admitted cursor
matches the watermark and it has seen no unread loss. Abrupt termination
leaves the tail unknown.

## Optional Game2D frame timing

Studio sets `PROMETEU_STUDIO_FRAME_PROFILE=1` in the environment of its Play
child to accept a timing trailer on FRAME. A host without this capability, or
a frame with no matching measurement, uses the original payload. A host must
only send the trailer when the parent opts in. The 16 MiB limit still applies.
After the final pixel the trailer is exactly three little-endian u64 values in
nanoseconds, in order:

1. Wall time from the logical Game2D begin to framebuffer completion.
2. Cumulative native composer time (begin, tilemap binding, camera, sprite
   submission, and closing commands with captured resources).
3. Native Game2D composition time. The synchronous boundary includes submission
   validation and the framebuffer swap. The worker boundary ends when the
   framebuffer is ready, before the owned video copy.

The latter two intervals are disjoint. The remaining elapsed time may include
game execution and worker scheduling. Video copies for IPC, transport time,
Java presentation and pacing after completion are outside the denominator.
A measurement stays with the same closed packet and completed image, including
when the latest-frame mailbox replaces intermediate images. Studio displays
missing timing as unavailable.

Cargo builds omit the `studio-frame-profile` feature by default. SDK packaging
enables it for the interactive Studio host. In that build only an opted-in
`--studio` session selects the instrumented adapters. Desktop gameplay and
headless execution use the ordinary composer and render backend.

Studio also sets `PROMETEU_STUDIO_AUDIO_PROFILE=1` to accept a second optional
trailer after the three graphics values. It contains four little-endian u64
values: audio callback wall time overlapping the measured video frame (ns),
work for the latest completed stereo output block (ns), playback duration of
that block (ns), and its active voice count. The block deadline is its stereo
frame count divided by the output sample rate. Callback work can exceed the
deadline. The overlap uses the same start/end timestamps as graphics and is an
independent percentage of the frame; concurrent work can overlap any graphics
segment. Zero overlap is valid between callbacks. Missing device, missing
completed block, or unavailable observations omit these four values. No timing
is inferred from silence, pacing, or the number of submitted game commands.
