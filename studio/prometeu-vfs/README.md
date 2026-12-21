# Local VFS

## Tests

Run the unit and integration suites directly from the repository root with JDK 25:

```sh
./studio/gradlew -p studio :prometeu-vfs:test
./integration-tests/gradlew -p integration-tests vfsTest
```

Both suites use the host filesystem and do not require Docker. See the
[integration test guide](../../integration-tests/README.md) for Studio and desktop tests.

## Implementation

`LocalVfs` coordinates snapshots and serializes operations. `LocalVfsMutations`
contains the write, create, move and delete protocols; it runs under the
coordinator's monitor. `LocalVfsScanner`, `LocalVfsPaths` and `LocalVfsWatcher`
handle filesystem traversal, path checks and change observation respectively.
`LocalVfsStaging` and `LocalVfsAccessAttributes` manage staged writes.

`CatalogVfs` owns catalogue snapshots and revision checks. `CatalogVfsLoading`
performs catalogue I/O and validation; `CatalogVfsEvents` delivers changes in
order. Catalogue I/O runs outside the snapshot monitor, and event callbacks run
outside it as well.

`p.vfs.api.Vfs` is independent of Studio and language services. `LocalVfs.open` opens a local root; `LocalVfsOptions` configures the content cache, degraded retry interval and safety scan interval. The default cache is 64 MiB. Snapshots and entries are immutable. Paths are normalized paths relative to the root. Links are represented, but not followed intentionally; this implementation is not a security sandbox against a hostile process racing path resolution.

`observe` returns a baseline and registers a listener in the same serialized operation. Events carry a complete snapshot, may coalesce intermediate disk states, and run in order on a separate delivery thread. One listener cannot prevent delivery to others by throwing. Delivery is sequential through an unbounded queue: a slow listener delays other listeners and can cause snapshots to accumulate in memory. Closing a subscription prevents future deliveries, but a callback already selected or executing can still run. VFS close cancels pending delivery and signals scans to stop; a callback already executing or a filesystem call blocked in the operating system may continue. Calls after closing are rejected.

The recursive Java WatchService detects ordinary changes; overflow, registration loss and watcher failures produce degraded state. The last successful snapshot is retained if a scan fails: access errors are not deletions. The worker retries registration and reconciles while unavailable. Watcher notifications cause metadata traversal and content hashing for signalled or metadata-changed paths; explicit refresh and the configurable 60-second default safety scan hash all files. There is no promise that an intermediate version will be observed or that an external change is immediately visible. A clean refresh cannot certify that no concurrent external mutation occurred during the scan. Reads use a bounded LRU cache, return copies, and validate newly loaded bytes against the observed revision. Explicit `invalidate` discards one cached value; `refresh` reconciles disk. Unchanged cached values survive a successful refresh.

Revisions are local to an opened VFS. File keys are provider-specific, may be absent, and are not globally unique. VFS-initiated writes and moves preserve logical identity only when the observed file key and kind corroborate the operation; external renames are not inferred. When keys are unavailable, identity is conservative and may change. Mutations serialize within this VFS, compare the expected entry revision with a fresh observation, and then operate on disk. Another process can still change a path between the check and the filesystem call; portable external compare-and-swap is not available. Results can be `UNCERTAIN` when the final state cannot be verified. Create writes exclusively but can leave a partial file if interrupted. Delete only removes an empty directory. Atomic replacement requires provider support; it stages in the same directory and attempts to preserve supported POSIX, ACL and DOS access attributes. Other metadata, including extended attributes, timestamps and platform-specific security descriptors, is not guaranteed. Temporary files can remain after an interrupted process or a cleanup failure.

## IntelliJ source assessment

The IntelliJ Community sources reviewed were revision `e90363148e862d61396dcdf14e43eece4caf4127`. [`FileWatcher.DirtyPaths`](https://github.com/JetBrains/intellij-community/blob/e90363148e862d61396dcdf14e43eece4caf4127/platform/vfs-impl/src/com/intellij/openapi/vfs/impl/local/FileWatcher.java#L42-L63) accumulates dirty paths, while [`RefreshWorker`](https://github.com/JetBrains/intellij-community/blob/e90363148e862d61396dcdf14e43eece4caf4127/platform/vfs-impl/src/com/intellij/openapi/vfs/newvfs/RefreshWorker.java) works with the IntelliJ persistent VFS and its runtime. The dirty-path container alone does not provide the watcher, identity or reconciliation required here, and extracting the worker would bring substantial platform dependencies. No IntelliJ code or dependency was incorporated; this module uses JDK facilities and its own implementation.
