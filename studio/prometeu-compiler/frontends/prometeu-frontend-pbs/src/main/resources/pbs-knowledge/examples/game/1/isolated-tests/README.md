# Isolated guest test targets

This independent fixture demonstrates production, life and deliberately failing
life-fail selections without editing production sources or barrels. Support under
tests/support is included only by the declared targets. Assertions call existing
public life functions with ordinary PBS module visibility.

The host structured-test service requires negotiated headless protocol 1.2
log_read. Capability absence must refuse the run before guest execution. Production
build/Play remains independent. Use explicit memory_fresh media; this fixture has
no save image or durability claim. Cartridges without memcard_slots have no card
namespace or boot media choice; the fresh owned process supplies fresh RAM.

Events are emitted across three frames using `Log.report` with tag 41000. The helper chooses
between complete versioned JSON literals for a boolean predicate. expected/actual
are the predicate booleans, not an invented numeric health observation. Numeric or
other optional details may be omitted; the host retains their availability. Every
assertion has a distinct eventId, name and message. No runtime string formatter,
private access or extra machine budget is assumed.

A pass requires both declared cases, an assertion, explicit suite completion and
no false assertion, native fault, invalid event or log loss. life-fail deliberately
checks health against eight after subtracting three from ten; it must report a
failed assertion while still completing both cases and the suite. A fault or an
empty/incomplete transcript is never an assertion pass.

Use an explicit targetId with studio_build_start. Test artifacts belong to
.studio/test-builds/<targetId>/<buildId>/; production keeps build/. A lost response
is recovered by request/operation lookup, without replaying guest advancement.

## Run through Studio

Open the project Tests workspace, select life or life-fail, Fresh RAM and explicit
frame/time bounds, then Run tests. The same service is available through MCP:

1. After a human grant, acquire the task and call studio_tests_targets.
2. Call studio_tests_start with a unique clientRequestId and the request below.
3. Poll studio_tests_get by the original request/operation identity until
   workerTerminated. SUCCEEDED is worker completion; inspect result.verdict for
   the test verdict. A deliberately false assertion completes with failed.
4. Read studio_tests_transcript in bounded pages. Queries never advance the guest.
   Recover a lost start response with the original identity, without a new run.

```json
{
  "targetId": "life",
  "maxFrames": 120,
  "blockFrames": 1,
  "timeoutMs": 30000,
  "media": "memory_fresh",
  "reopenRunId": null,
  "discardUnsaved": false
}
```

Each unique event payload has a contiguous zero-based ordinal. suite_end includes
eventCount, counting every unique event including itself. Duplicate identical
events are idempotent; missing producer events are failures even when native
sequences have no gap. Each complete encoded literal fits 256 UTF-8 bytes and the
example emits at most three events/frame, within the unchanged ten-message app
budget. Ordinary application logs consume the same budget. Historical native
overflow alone is informational; unread gaps and continuity failures reject a run.

## Disposable persistence tests

A project declaring memcard_slots may explicitly use disposable_create. The
service creates its image under .studio/test-runs/<runId>/ and retains the run's
media descriptor/result. For a distinct reader target use disposable_reopen and
the creating run's ID as reopenRunId. The writer process must close before the
reader opens the same image in a new process. Assert readback through the game's
existing public API; commit acceptance alone does not establish readback.

The service never selects the configured/personal image. A native dirty or
pending-data refusal remains visible with runtimeRetained=true; choose an explicit
studio_tests_shutdown discard policy to recover. A failed advance, including
zero completed frames, is not automatically replayed. Keep its native cause and
inspect the original result before any intentional further action. The life
fixture does not test persistence; it makes no save/durability claim.
