# Controlled pause and resume

`src/lifecycle.pbs` declares both optional hooks. Each marker selects one
nongeneric top-level function with no parameters, results or captures. It can
be in a different file from `[Frame]`. Names are arbitrary; globals are shared
game state, not captures. Normal closures remain usable inside a hook.

Home's existing handoff completes before BeforePause, which returns before
suspension. BeforeResume runs after reactivation and before the next gameplay
instruction. Runtime preserves the continuation, globals and init guard;
resume does not rerun Init. Each hook has bounded virtual fuel and cannot sync,
including through its callees. A fatal failure blocks the session.

Calling `preparePause()` directly runs an ordinary function; it does not pause
the game or acquire the OS controlled-call context. To share work, an ordinary
helper can be called from gameplay and hooks. A marker does not grant service
capabilities or perform automatic saving, flushing or disk waiting.

MemcardBoot and persistence have a separate contract. These two markers do not
select MemcardBoot or define a termination hook.
