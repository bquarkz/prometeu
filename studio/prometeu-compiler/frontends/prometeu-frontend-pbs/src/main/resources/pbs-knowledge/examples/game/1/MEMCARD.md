# Memcard example (explicit opt-in)

The `memcard/` subproject is separate from the default example. Build its own
prometeu.json; do not copy its hook into an ordinary image without declaring slots.
Its explicit app_id survives renames/upgrades. A copied manifest represents the
same game; assign a distinct explicit uint32 identity when creating another game.

The compiler emits the bootstrap gate automatically after Init. [MemcardBoot]
receives a session context, sets presentation and reads already admitted RAM.
A commit submitted there must not be awaited: registration is provisional until
READY. This example submits in Frame, polls across frames, checks leading status
before reading any payload and releases the one retained result. Slot data is
private game data; the four-byte example is not a general serialization codec.

The runtime owns PERSISTENT / clean MEMORY_ONLY / load-existing MEMORY_ONLY,
media creation, mounting, concurrency, dirty-session discard and reconciliation.
The development image is `.studio/memcard.pmc`, outside build output, or an
explicitly chosen shared image through a supported host surface. Creating media
is explicit and never replaces existing files. Studio does not implement a host
or invent CLI/JSONL options when the configured runtime lacks that surface.

SDK `@sdk:mem` exports Mem and MemcardBuffer. LowMem is the ABI binding. Numeric results and
context/request use long, flags use bool, bytes use MemcardBuffer (0..255, maximum
4096 per call). The opaque buffer is zero initialized, fixed capacity 0..4096;
capacity(), read(index) and write(index,value) use int. Invalid accesses trap.
Copies alias the same native Array<Int32>, without Dynamic boxing or a wrapper.
Ordinary PBS arrays keep their vacancy/optional semantics. Domain failures leave unused payload positions Null: inspect only
status on error. slot_stat.has_payload is numeric 0/1, while dirty is bool. The facade groups generation/update_at/crc32c under
`stat.durable`; flattening preserves all seven native results in their exact order.

Query states: 0 pending, 1 durable success, 2 failure with proven no publication,
3 indeterminate requiring runtime reconciliation, 4 memory-only without IO.
Reason 15 reports a deadline/restart independently of state; Success/15 is valid.
Submitting a request is not durable success. Releasing a result never releases
resources still held by IO. A committing slot rejects write/clear with BUSY;
other slots and reads can continue. Hooks may submit/query but never busy-wait.

BeforePause can submit and return; BeforeResume can query. Neither restarts Init
or bootstrap or saves implicitly. Process/transport loss does not prove rollback.
Keep dirty/pending/discard choices owned by the runtime. In memory-only mode,
completion ends the request without labeling it durable.

Qualification must save successfully, end the process, reopen the same image in
a new configured runtime process and read exactly 00 7f 80 ff, including after a
project-version change with the same app_id. Native tests are separate evidence.

Studio headless integration requires runtime protocol 1.1 and capability memcard.
After building, boot with an explicit memcardChoice and optional memcard mount
configuration. For example, Studio MCP boot accepts:

```json
{"projectRoot":"/absolute/project","taskId":"current-task","buildId":"current-build","memcard":{"action":"open","access":"read_write"},"memcardChoice":"persistent"}
```

Omitted image path selects `.studio/memcard.pmc`. Open never creates; deliberate
first creation uses action `create`. An explicit path selects an external image.
Use `studio_headless_memcard_state` to observe native state. Shutdown/reset may
refuse with MEMCARD_ERROR and native reason/state; the session remains usable.
Only a later explicit decision may supply discardUnsaved/pendingWrites. RAM-only
boot is explicitly `memory_fresh`, without a mount. The runtime owns these choices.
