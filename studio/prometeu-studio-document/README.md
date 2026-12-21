# Text documents

`DefaultDocumentSession` is independent of JavaFX. Opening, saving, resolving a
conflict and closing can perform I/O and must run off the UI thread. `replace`
updates text immediately and schedules coalesced draft checkpoints; a recovery
error is exposed in the snapshot. Saves persist the publication intent before
the publisher is allowed to rename its staged file. An uncertain publication
must be reconciled before another save.

`FileDraftStore` requires POSIX private directories and directory fsync. It fails
closed on platforms that do not provide these operations; Windows support remains
pending. Supply a private application-owned directory on a filesystem that
supports atomic replacement and durable directory sync.

A publisher must not interpret a receipt as proof of publication merely because
its content or an inode number matches. Java's opaque `fileKey` has no portable
persistent representation, and device/inode pairs can be reused after a crash.
A publisher without a durable filesystem identity and verified directory chain
must leave the result `UNCERTAIN` and preserve the recovery intent.

`reconcileAll()` runs refresh and reconciliation on the session worker and
completes exceptionally if a source is unavailable or observation is degraded.
Callers must still examine conflicts and pending publications before handoff.

`openRecovery(key)` opens a previously stored draft even if its source cannot
be observed. The document remains unavailable and retains the draft until the
source returns or the user explicitly discards it. A returning source with a
different or unverifiable identity is presented as a conflict.

`TransactionalRecoveryStore` stores immutable draft blobs and publishes their
references together with the opaque layout in a versioned journal. Its lock
serializes cooperating processes; it does not exclude other processes running as
the same user that ignore the lock or replace names concurrently. The private
storage checks and descriptor-based operations reduce that risk but do not
provide a complete defense against such processes. The recovery store must not
be enabled where that protection is required.

The native private storage implementation targets macOS on arm64 and x86-64 and
Linux on arm64 and x86-64. It requires native access and rejects paths containing
symbolic links. Linux additionally requires `openat2`, procfs, and a filesystem
whose private files and directories expose no extended attributes; this Linux
path has not yet been executed in validation. Windows fails closed pending a
native backend for handle-relative operations, ACLs and durability. A durable
initialization marker makes a missing journal after initialization an error. An
interrupted first initialization can therefore require explicit repair. Removal
of both the marker and the entire journal cannot be distinguished from a new
store without an independent authority.
