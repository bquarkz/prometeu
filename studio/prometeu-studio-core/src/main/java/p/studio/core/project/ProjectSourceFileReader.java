package p.studio.core.project;

import static p.studio.core.project.SourceText.checkCancelled;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectSourceReader.Format;
import p.studio.api.project.ProjectSourceReader.Issue;
import p.studio.api.project.ProjectSourceReader.LineEndings;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.project.ProjectSourceReader.Problem;
import p.studio.api.project.ProjectSourceReader.Result;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.SaveStatus;

/** Opens local text within the directory identity captured for the project session. */
public final class ProjectSourceFileReader {
    public record Root(Path path, Object key) {}

    /** The identity captured before any local source or recovery admission. */
    public Optional<Root> rootAnchor() {
        return Optional.ofNullable(root);
    }

    @FunctionalInterface
    interface DirectorySync {
        void sync(SecureDirectoryStream<Path> directory, Path dot) throws IOException;
    }

    private final Root root;
    private final DirectorySync directorySync;
    private final DirectorySync firstDirectorySync;
    private final SourceFileMetadata.Probe metadataProbe;

    public ProjectSourceFileReader(Path projectRoot) {
        this(
                projectRoot,
                ProjectSourceFileReader::synchronizeDirectory,
                ProjectSourceFileReader::forceDirectory,
                SourceFileMetadata.nativeProbe());
    }

    ProjectSourceFileReader(
            Path projectRoot, DirectorySync directorySync, SourceFileMetadata.Probe metadataProbe) {
        this(projectRoot, directorySync, directorySync, metadataProbe);
    }

    private ProjectSourceFileReader(
            Path projectRoot,
            DirectorySync directorySync,
            DirectorySync firstDirectorySync,
            SourceFileMetadata.Probe metadataProbe) {
        root = capture(projectRoot);
        this.directorySync = Objects.requireNonNull(directorySync);
        this.firstDirectorySync = Objects.requireNonNull(firstDirectorySync);
        this.metadataProbe = Objects.requireNonNull(metadataProbe);
    }

    /** Creates the Studio directory relative to the already pinned project directory. */
    public static void createPrivateStudioDirectory(Path root, Object rootKey) throws IOException {
        ExclusiveSourceRename.makePrivateDirectory(root, rootKey, ".studio");
    }

    /** Rejects extended access grants which can bypass private recovery permissions. */
    public static void verifyPrivateRecoveryAccess(Path path, Object key, boolean directory)
            throws IOException {
        ExclusiveSourceRename.requireNoExtendedAcl(path, key, directory);
    }

    /** Checks a recovery lock before opening the descriptor that will hold its POSIX lock. */
    public static void verifyPrivateRecoveryLockAccess(Path path, Object key) throws IOException {
        ExclusiveSourceRename.requireLockAccess(path, key);
    }

    private static Root capture(Path projectRoot) {
        try {
            final var path = projectRoot.toRealPath();
            final var attrs =
                    Files.readAttributes(
                            path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isDirectory() && attrs.fileKey() != null
                    ? new Root(path, attrs.fileKey())
                    : null;
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            return null;
        }
    }

    public Result read(String relativePath, String languageId, BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (root == null) {
            return new Problem(Issue.UNAVAILABLE);
        }
        try {
            final var relative = root.path().getFileSystem().getPath(relativePath);
            if (!relativePath.equals(displayPath(relative))) {
                return new Problem(Issue.NOT_ADMITTED);
            }
            return readRelative(relative, languageId, cancelled);
        } catch (InvalidPathException invalid) {
            return new Problem(Issue.NOT_ADMITTED);
        }
    }

    /** The caller must match this path to a current, admitted compiler source. */
    public Result readAdmitted(Path canonicalPath, String languageId, BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (root == null) {
            return new Problem(Issue.UNAVAILABLE);
        }
        if (!canonicalPath.isAbsolute()
                || !canonicalPath.startsWith(root.path())
                || canonicalPath.equals(root.path())) {
            return new Problem(Issue.NOT_ADMITTED);
        }
        return readRelative(root.path().relativize(canonicalPath), languageId, cancelled);
    }

    /** Re-reads the bytes of a compiler-captured regular file, using a verified descriptor. */
    public static String readCapturedRevision(Path canonicalPath, BooleanSupplier cancelled)
            throws IOException {
        checkCancelled(cancelled);
        if (!canonicalPath.isAbsolute() || !canonicalPath.equals(canonicalPath.normalize()))
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        var before =
                Files.readAttributes(
                        canonicalPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.fileKey() == null)
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        var content =
                switch (System.getProperty("os.name")) {
                    case "Linux" ->
                            LinuxSourceNative.readRegular(
                                    canonicalPath, before.fileKey(), cancelled);
                    case "Mac OS X" ->
                            DarwinSourceNative.readRegular(
                                    canonicalPath, before.fileKey(), cancelled);
                    default -> throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
                };
        checkCancelled(cancelled);
        requireSameFile(
                before,
                Files.readAttributes(
                        canonicalPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        if (content.byteCount() != before.size()) throw new SourceText.ReadFailure(Issue.CHANGED);
        return content.sha256();
    }

    /** Trusted observation of the exact admitted regular file and its containing directories. */
    public record LocalSource(Snapshot snapshot, Object fileKey, List<Object> directoryKeys) {
        public LocalSource {
            directoryKeys = List.copyOf(directoryKeys);
        }
    }

    /** An absent leaf under an exact set of admitted parent directories. */
    public record VacantDestination(String path, String id, List<Object> directoryKeys) {
        public VacantDestination {
            directoryKeys = List.copyOf(directoryKeys);
        }
    }

    @FunctionalInterface
    public interface BeforePublication {
        void authorize(Publication publication) throws IOException;
    }

    /** A bounded, verified recovery copy of a project source and its supported metadata. */
    public static final class DeletionSource {
        private final LocalSource source;
        private final byte[] bytes;
        private final PosixFileAttributes mode;
        private final SourceFileMetadata.Observation metadata;

        private DeletionSource(
                LocalSource source,
                byte[] bytes,
                PosixFileAttributes mode,
                SourceFileMetadata.Observation metadata) {
            this.source = source;
            this.bytes = bytes;
            this.mode = mode;
            this.metadata = metadata;
        }

        public LocalSource source() {
            return source;
        }
    }

    public static boolean sameMoveMetadata(DeletionSource before, DeletionSource after) {
        return before.mode.permissions().equals(after.mode.permissions())
                && before.mode.owner().equals(after.mode.owner())
                && before.mode.group().equals(after.mode.group())
                && before.metadata.equals(after.metadata);
    }

    /** The unlink completed in both cases. Uncertain means post-unlink checks could not finish. */
    public enum Removal {
        REMOVED,
        UNCERTAIN
    }

    /** The identity, bytes and metadata published by an exclusive creation. */
    public static final class Creation {
        private final Publication publication;
        private final PosixFileAttributes mode;
        private final SourceFileMetadata.Observation metadata;

        private Creation(
                Publication publication,
                PosixFileAttributes mode,
                SourceFileMetadata.Observation metadata) {
            this.publication = publication;
            this.mode = mode;
            this.metadata = metadata;
        }

        public boolean matches(DeletionSource observed) {
            return publication.matches(observed.source)
                    && mode.permissions().equals(observed.mode.permissions())
                    && mode.owner().equals(observed.mode.owner())
                    && mode.group().equals(observed.mode.group())
                    && metadata.equals(observed.metadata);
        }
    }

    public static final class WriteFailure extends IOException {
        private final SaveStatus status;
        private final Publication publication;
        private final Creation creation;

        private WriteFailure(SaveStatus status, String message) {
            this(status, message, null);
        }

        private WriteFailure(SaveStatus status, String message, Publication publication) {
            this(status, message, publication, null);
        }

        private WriteFailure(
                SaveStatus status, String message, Publication publication, Creation creation) {
            super(message);
            this.status = status;
            this.publication = publication;
            this.creation = creation;
        }

        public SaveStatus status() {
            return status;
        }

        public Publication publication() {
            return publication;
        }

        public Creation creation() {
            return creation;
        }
    }

    public record Publication(Object fileKey, String sha256, List<Object> directoryKeys) {
        public Publication {
            directoryKeys = List.copyOf(directoryKeys);
        }

        public boolean matches(LocalSource observed) {
            return Objects.equals(observed.fileKey(), fileKey)
                    && observed.snapshot().format().sha256().equals(sha256)
                    && observed.directoryKeys().equals(directoryKeys);
        }
    }

    private record DirectoryGuard(SecureDirectoryStream<Path> parent, Path name, Object key) {
        void verify() throws IOException {
            requireKey(key, attributes(parent, name));
        }
    }

    private record Target(
            SecureDirectoryStream<Path> directory,
            Path name,
            Path relative,
            List<DirectoryGuard> guards) {
        void verifyDirectories() throws IOException {
            for (final var guard : guards) guard.verify();
        }

        void verifyCreationScope() throws IOException {
            verifyDirectories();
            final var descriptor = name.getFileSystem().getPath("prometeu.json");
            final int firstNested = guards.size() - relative.getNameCount() + 1;
            for (int i = firstNested; i < guards.size(); i++) {
                final var nested = i + 1 == guards.size() ? directory : guards.get(i + 1).parent();
                rejectNestedProject(nested, descriptor);
            }
        }

        List<Object> directoryKeys() {
            return guards.stream().map(DirectoryGuard::key).toList();
        }
    }

    @FunctionalInterface
    private interface FileOperation<T> {
        T run(Target target) throws IOException;
    }

    private Result readRelative(Path relative, String languageId, BooleanSupplier cancelled) {
        try {
            final var result =
                    withTarget(
                            relative, cancelled, target -> observe(target, languageId, cancelled));
            checkCancelled(cancelled);
            return result.snapshot();
        } catch (SourceText.ReadFailure failure) {
            checkCancelled(cancelled);
            return new Problem(failure.issue());
        } catch (NoSuchFileException | UnsupportedOperationException unavailable) {
            checkCancelled(cancelled);
            return new Problem(Issue.UNAVAILABLE);
        } catch (IOException | DirectoryIteratorException | SecurityException failure) {
            checkCancelled(cancelled);
            return new Problem(Issue.READ_FAILED);
        }
    }

    public LocalSource observe(String relativePath, String languageId, BooleanSupplier cancelled)
            throws IOException {
        final var relative = relativePath(relativePath);
        return withTarget(relative, cancelled, target -> observe(target, languageId, cancelled));
    }

    public LocalSource observeForEdit(
            String relativePath, String languageId, BooleanSupplier cancelled) throws IOException {
        final var relative = relativePath(relativePath);
        return withTarget(
                relative,
                cancelled,
                target -> {
                    final var local = observe(target, languageId, cancelled);
                    if (isManaged(relative))
                        throw unsupported("Studio-managed files are read-only");
                    writableMode(target, local.fileKey());
                    nativeMetadata(target, local.fileKey(), cancelled);
                    return local;
                });
    }

    public DeletionSource observeForDelete(
            String displayPath, String languageId, BooleanSupplier cancelled) throws IOException {
        newSourceId(displayPath);
        ExclusiveSourceRename.requireSupported();
        return withTarget(
                relativePath(displayPath),
                cancelled,
                target -> {
                    target.verifyCreationScope();
                    final var source = observe(target, languageId, cancelled);
                    final var snapshot = source.snapshot();
                    // Strict UTF-8 has one encoding for each scalar. The viewer preserves every
                    // line delimiter.
                    final var bytes =
                            ((snapshot.format().utf8Bom() ? "\ufeff" : "") + snapshot.text())
                                    .getBytes(StandardCharsets.UTF_8);
                    if (!SourceText.fingerprint(bytes).equals(snapshot.format().sha256()))
                        throw conflict();
                    final var mode = writableMode(target, source.fileKey()).readAttributes();
                    final var metadata = nativeMetadata(target, source.fileKey(), cancelled);
                    target.verifyCreationScope();
                    return new DeletionSource(source, bytes, mode, metadata);
                });
    }

    public VacantDestination prepareDestination(String path, BooleanSupplier cancelled)
            throws IOException {
        final var id = newSourceId(path);
        ExclusiveSourceRename.requireSupported();
        return withTarget(
                relativePath(path),
                true,
                cancelled,
                target -> {
                    target.verifyCreationScope();
                    requireVacant(target, cancelled);
                    return new VacantDestination(path, id, target.directoryKeys());
                });
    }

    /** Changes directory entries in one exclusive, descriptor-relative rename. */
    public LocalSource move(
            DeletionSource original,
            VacantDestination destination,
            BeforePublication intent,
            BooleanSupplier cancelled)
            throws IOException {
        final var baseline = original.source();
        if (!newSourceId(destination.path()).equals(destination.id())) throw conflict();
        final var source = relativePath(baseline.snapshot().path());
        final var target = relativePath(destination.path());
        final var published = new Publication[1];
        try {
            return withTarget(
                    source,
                    cancelled,
                    from ->
                            withTarget(
                                    target,
                                    true,
                                    cancelled,
                                    to -> {
                                        verifyMoveEndpoints(
                                                original, destination, from, to, cancelled);
                                        final var candidate =
                                                new Publication(
                                                        baseline.fileKey(),
                                                        baseline.snapshot().format().sha256(),
                                                        to.directoryKeys());
                                        intent.authorize(candidate);
                                        final var fromParent =
                                                root.path().resolve(from.relative()).getParent();
                                        final var toParent =
                                                root.path().resolve(to.relative()).getParent();
                                        ExclusiveSourceRename.move(
                                                fromParent,
                                                directoryKey(attributes(from.directory())),
                                                from.name(),
                                                toParent,
                                                directoryKey(attributes(to.directory())),
                                                to.name(),
                                                () ->
                                                        verifyMoveEndpoints(
                                                                original,
                                                                destination,
                                                                from,
                                                                to,
                                                                cancelled));
                                        published[0] = candidate;
                                        return verifyMoved(
                                                from,
                                                to,
                                                candidate,
                                                baseline.snapshot().languageId(),
                                                () -> false);
                                    }));
        } catch (IOException | RuntimeException failure) {
            if (published[0] != null) {
                throw new WriteFailure(
                        SaveStatus.UNCERTAIN,
                        "The file moved, but verification could not finish",
                        published[0]);
            }
            if (failure instanceof FileAlreadyExistsException) throw conflict();
            throw failure;
        }
    }

    private void verifyMoveEndpoints(
            DeletionSource original,
            VacantDestination destination,
            Target from,
            Target to,
            BooleanSupplier cancelled)
            throws IOException {
        final var baseline = original.source();
        from.verifyCreationScope();
        to.verifyCreationScope();
        if (!from.directoryKeys().equals(baseline.directoryKeys())
                || !to.directoryKeys().equals(destination.directoryKeys())) throw conflict();
        requireVacant(to, cancelled);
        final var mode = writableMode(from, baseline.fileKey());
        requireEqualMetadata(
                original.metadata, nativeMetadata(from, baseline.fileKey(), cancelled));
        if (!sameBaseline(observe(from, baseline.snapshot().languageId(), cancelled), baseline))
            throw conflict();
        verifyPosixAttributes(mode.readAttributes(), original.mode, baseline.fileKey());
        from.verifyCreationScope();
        to.verifyCreationScope();
        checkCancelled(cancelled);
    }

    /**
     * Rechecks both parent chains and retries directory synchronization after an uncertain move.
     */
    public LocalSource reconcileMoved(
            String source,
            List<String> sourceParents,
            String destination,
            String language,
            Publication publication,
            BooleanSupplier cancelled)
            throws IOException {
        return withTarget(
                relativePath(source),
                true,
                cancelled,
                from ->
                        withTarget(
                                relativePath(destination),
                                true,
                                cancelled,
                                to -> {
                                    if (!from.directoryKeys().stream()
                                            .map(Object::toString)
                                            .toList()
                                            .equals(sourceParents)) throw conflict();
                                    return verifyMoved(from, to, publication, language, cancelled);
                                }));
    }

    private LocalSource verifyMoved(
            Target from,
            Target to,
            Publication publication,
            String language,
            BooleanSupplier cancelled)
            throws IOException {
        from.verifyCreationScope();
        to.verifyCreationScope();
        requireVacant(from, cancelled);
        final var observed = observe(to, language, cancelled);
        if (!publication.matches(observed)) throw conflict();
        final var dot = to.name().getFileSystem().getPath(".");
        firstDirectorySync.sync(to.directory(), dot);
        if (!from.directoryKeys().equals(to.directoryKeys()))
            firstDirectorySync.sync(from.directory(), dot);
        from.verifyCreationScope();
        to.verifyCreationScope();
        requireVacant(from, cancelled);
        final var verified = observe(to, language, cancelled);
        if (!publication.matches(verified)) throw conflict();
        return verified;
    }

    private static void requireVacant(Target target, BooleanSupplier cancelled) throws IOException {
        final var alias = ProjectDocuments.destinationAliasKey(target.name().toString());
        final var dot = target.name().getFileSystem().getPath(".");
        try (var entries = target.directory().newDirectoryStream(dot, LinkOption.NOFOLLOW_LINKS)) {
            requireKey(directoryKey(attributes(target.directory())), attributes(entries));
            for (final var entry : entries) {
                checkCancelled(cancelled);
                if (ProjectDocuments.destinationAliasKey(entry.getFileName().toString())
                        .equals(alias)) throw conflict();
            }
        }
        try {
            attributes(target.directory(), target.name());
        } catch (NoSuchFileException absent) {
            return;
        }
        throw conflict();
    }

    public Removal delete(DeletionSource original, BooleanSupplier cancelled) throws IOException {
        final var baseline = original.source;
        final var relative = relativePath(baseline.snapshot().path());
        final var unlinked = new boolean[1];
        try {
            return withTarget(
                    relative,
                    cancelled,
                    target -> {
                        target.verifyCreationScope();
                        if (!target.directoryKeys().equals(baseline.directoryKeys()))
                            throw conflict();
                        verifyRestorable(target, original, cancelled);
                        final var mode = writableMode(target, baseline.fileKey());
                        requireEqualMetadata(
                                original.metadata,
                                nativeMetadata(target, baseline.fileKey(), cancelled));
                        if (!sameBaseline(
                                observe(target, baseline.snapshot().languageId(), cancelled),
                                baseline)) {
                            throw conflict();
                        }
                        checkCancelled(cancelled);
                        target.verifyCreationScope();
                        verifyPosixAttributes(
                                mode.readAttributes(), original.mode, baseline.fileKey());
                        target.directory().deleteFile(target.name());
                        unlinked[0] = true;
                        firstDirectorySync.sync(
                                target.directory(), target.name().getFileSystem().getPath("."));
                        target.verifyCreationScope();
                        try {
                            attributes(target.directory(), target.name());
                            return Removal.UNCERTAIN;
                        } catch (NoSuchFileException absent) {
                            return Removal.REMOVED;
                        }
                    });
        } catch (IOException | RuntimeException failure) {
            if (unlinked[0]) return Removal.UNCERTAIN;
            throw failure;
        }
    }

    private void verifyRestorable(Target target, DeletionSource original, BooleanSupplier cancelled)
            throws IOException {
        final var baseline = original.source;
        final var probe =
                target.name().getFileSystem().getPath(".studio-save-" + UUID.randomUUID() + ".tmp");
        try (var stage =
                stageFile(
                        target,
                        original.bytes,
                        original,
                        baseline.snapshot().languageId(),
                        cancelled)) {
            if (!stage.publication().sha256().equals(baseline.snapshot().format().sha256()))
                throw conflict();
            publishStage(target, stage, probe, cancelled);
            try (var renamed = new StagedFile(target.directory(), probe, stage.creation())) {
                final var attrs = attributes(target.directory(), probe);
                if (!attrs.isRegularFile()
                        || !Objects.equals(renamed.publication().fileKey(), attrs.fileKey())) {
                    throw conflict();
                }
                firstDirectorySync.sync(
                        target.directory(), target.name().getFileSystem().getPath("."));
            }
        }
    }

    public LocalSource restore(DeletionSource original, BooleanSupplier cancelled)
            throws IOException {
        final var baseline = original.source;
        final var path = baseline.snapshot().path();
        newSourceId(path);
        return publishNew(relativePath(path), original.bytes, original, new Creation[1], cancelled);
    }

    public void reconcileRestored(
            DeletionSource original, Publication publication, BooleanSupplier cancelled)
            throws IOException {
        final var baseline = original.source.snapshot();
        reconcileCreated(baseline.path(), baseline.languageId(), publication, cancelled);
        final var restored = observeForDelete(baseline.path(), baseline.languageId(), cancelled);
        if (!new Creation(publication, original.mode, original.metadata).matches(restored)) {
            throw unreconciledPublication();
        }
    }

    public LocalSource write(
            LocalSource baseline, String text, Format format, BooleanSupplier cancelled)
            throws IOException {
        final var bytes = SourceText.encodeEditor(text, format, cancelled);
        return writeBytes(baseline, bytes, cancelled);
    }

    /** Publishes already encoded editor bytes with the same identity and durability checks. */
    public LocalSource writeBytes(LocalSource baseline, byte[] bytes, BooleanSupplier cancelled)
            throws IOException {
        return writeBytesInternal(baseline, bytes, ignored -> {}, cancelled, false);
    }

    /** Persists publication intent after staging and before the final guarded replacement. */
    public LocalSource writeBytes(
            LocalSource baseline, byte[] bytes, BeforePublication intent, BooleanSupplier cancelled)
            throws IOException {
        return writeBytesInternal(baseline, bytes, intent, cancelled, true);
    }

    private LocalSource writeBytesInternal(
            LocalSource baseline,
            byte[] bytes,
            BeforePublication intent,
            BooleanSupplier cancelled,
            boolean strictSync)
            throws IOException {
        Objects.requireNonNull(intent, "intent");
        final var relative = relativePath(baseline.snapshot().path());
        final var published = new Publication[1];
        try {
            return withTarget(
                    relative,
                    cancelled,
                    target ->
                            writeTarget(
                                    target,
                                    baseline,
                                    bytes,
                                    intent,
                                    published,
                                    cancelled,
                                    strictSync));
        } catch (IOException | RuntimeException failure) {
            if (published[0] != null) {
                throw new WriteFailure(
                        SaveStatus.UNCERTAIN,
                        "Save publication could not be verified",
                        published[0]);
            }
            throw failure;
        }
    }

    /** Resolver for the same canonical source identity that the local reader will report. */
    public String newSourceId(String displayPath) throws IOException {
        final var relative = relativePath(displayPath);
        requireRelative(relative);
        if (ProjectFileVisibility.hidesFile(relative)
                || ProjectFileOwnership.isStudioManaged(relative, ProjectFiles.Kind.UNKNOWN)
                || relative.getFileName().toString().equalsIgnoreCase("prometeu.json")) {
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        }
        return "local:" + root.path().resolve(relative);
    }

    /** Writes a new file through an exclusive publication of complete, forced bytes. */
    public LocalSource create(String displayPath, String text, BooleanSupplier cancelled)
            throws IOException {
        return create(displayPath, text, new Creation[1], cancelled);
    }

    /** Creates a file and returns the verified publication needed to undo its creation. */
    public Creation createForMutation(String displayPath, String text, BooleanSupplier cancelled)
            throws IOException {
        final var published = new Creation[1];
        create(displayPath, text, published, cancelled);
        return published[0];
    }

    private LocalSource create(
            String displayPath, String text, Creation[] published, BooleanSupplier cancelled)
            throws IOException {
        newSourceId(displayPath);
        final var relative = relativePath(displayPath);
        final var format = new Format(false, LineEndings.LF, text.endsWith("\n"), "", 0);
        final var bytes = SourceText.encodeEditor(text, format, cancelled);
        return publishNew(relative, bytes, null, published, cancelled);
    }

    /** Publishes a bound editor copy with the original text format. */
    public LocalSource copy(
            VacantDestination destination,
            String text,
            Format format,
            BeforePublication intent,
            BooleanSupplier cancelled)
            throws IOException {
        if (!newSourceId(destination.path()).equals(destination.id())) throw conflict();
        final var bytes = SourceText.encodeEditor(text, format, cancelled);
        return publishNew(
                relativePath(destination.path()),
                bytes,
                null,
                new Creation[1],
                publication -> {
                    if (!publication.directoryKeys().equals(destination.directoryKeys()))
                        throw conflict();
                    intent.authorize(publication);
                },
                cancelled);
    }

    private LocalSource publishNew(
            Path relative,
            byte[] bytes,
            DeletionSource original,
            Creation[] published,
            BooleanSupplier cancelled)
            throws IOException {
        return publishNew(relative, bytes, original, published, null, cancelled);
    }

    private LocalSource publishNew(
            Path relative,
            byte[] bytes,
            DeletionSource original,
            Creation[] published,
            BeforePublication intent,
            BooleanSupplier cancelled)
            throws IOException {
        try {
            return withTarget(
                    relative,
                    true,
                    cancelled,
                    target -> createTarget(target, bytes, original, published, intent, cancelled));
        } catch (IOException | RuntimeException failure) {
            if (published[0] != null) {
                final var message =
                        original == null
                                ? "Save As publication could not be verified"
                                : "Restoration could not be verified";
                throw new WriteFailure(
                        SaveStatus.UNCERTAIN, message, published[0].publication, published[0]);
            }
            if (failure instanceof FileAlreadyExistsException) throw conflict();
            if (failure instanceof UnsupportedOperationException unsupported)
                throw unsupported(unsupported.getMessage());
            throw failure;
        }
    }

    /** Rechecks an uncertain first publication and retries its directory synchronization. */
    public LocalSource reconcileCreated(
            String displayPath,
            String languageId,
            Publication publication,
            BooleanSupplier cancelled)
            throws IOException {
        final var relative = relativePath(displayPath);
        return withTarget(
                relative,
                true,
                cancelled,
                target -> {
                    final var prior = observe(target, languageId, cancelled);
                    if (!publication.matches(prior)) throw unreconciledPublication();
                    target.verifyCreationScope();
                    firstDirectorySync.sync(
                            target.directory(), target.name().getFileSystem().getPath("."));
                    final var observed = observe(target, languageId, cancelled);
                    target.verifyCreationScope();
                    if (!publication.matches(observed)) throw unreconciledPublication();
                    return observed;
                });
    }

    /**
     * Rechecks an uncertain replacement and retries its directory synchronization without writing
     * source bytes.
     */
    public LocalSource reconcileWritten(
            LocalSource baseline, Publication publication, BooleanSupplier cancelled)
            throws IOException {
        return reconcileWrittenInternal(baseline, publication, cancelled, false);
    }

    /** Reconciles a journaled replacement with mandatory directory synchronization. */
    public LocalSource reconcileWrittenDurably(
            LocalSource baseline, Publication publication, BooleanSupplier cancelled)
            throws IOException {
        return reconcileWrittenInternal(baseline, publication, cancelled, true);
    }

    private LocalSource reconcileWrittenInternal(
            LocalSource baseline,
            Publication publication,
            BooleanSupplier cancelled,
            boolean strictSync)
            throws IOException {
        final var relative = relativePath(baseline.snapshot().path());
        final var language = baseline.snapshot().languageId();
        try {
            return withTarget(
                    relative,
                    cancelled,
                    target -> {
                        if (!target.directoryKeys().equals(baseline.directoryKeys()))
                            throw unreconciledPublication();
                        final var prior = observe(target, language, cancelled);
                        if (!publication.matches(prior)) throw unreconciledPublication();
                        writableMode(target, prior.fileKey());
                        nativeMetadata(target, prior.fileKey(), cancelled);
                        var sync = strictSync ? firstDirectorySync : directorySync;
                        sync.sync(target.directory(), target.name().getFileSystem().getPath("."));
                        final var observed = observe(target, language, cancelled);
                        if (!publication.matches(observed)) throw unreconciledPublication();
                        return observed;
                    });
        } catch (IOException
                | DirectoryIteratorException
                | SecurityException
                | UnsupportedOperationException
                | UncheckedIOException failure) {
            throw unreconciledPublication();
        }
    }

    private Path relativePath(String displayPath) throws IOException {
        if (root == null) throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
        final var relative = root.path().getFileSystem().getPath(displayPath);
        if (!displayPath.equals(displayPath(relative)))
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        return relative;
    }

    private <T> T withTarget(Path relative, BooleanSupplier cancelled, FileOperation<T> operation)
            throws IOException {
        return withTarget(relative, false, cancelled, operation);
    }

    private <T> T withTarget(
            Path relative, boolean newLeaf, BooleanSupplier cancelled, FileOperation<T> operation)
            throws IOException {
        checkCancelled(cancelled);
        requireRelative(relative);
        try (var filesystemRoot = Files.newDirectoryStream(root.path().getRoot())) {
            if (!(filesystemRoot instanceof SecureDirectoryStream<Path> directory)) {
                throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
            }
            return visitRoot(
                    directory, 0, relative, new ArrayList<>(), newLeaf, cancelled, operation);
        }
    }

    private static void requireRelative(Path relative) throws IOException {
        if (relative.getRoot() != null || relative.toString().isEmpty()) {
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        }
        for (final var part : relative) {
            final var name = part.toString();
            if (name.equals(".") || name.equals("..")) {
                throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
            }
        }
    }

    private <T> T visitRoot(
            SecureDirectoryStream<Path> directory,
            int depth,
            Path relative,
            List<DirectoryGuard> guards,
            boolean newLeaf,
            BooleanSupplier cancelled,
            FileOperation<T> operation)
            throws IOException {
        checkCancelled(cancelled);
        if (depth == root.path().getNameCount()) {
            requireKey(root.key(), attributes(directory));
            return visitProject(directory, relative, 0, guards, newLeaf, cancelled, operation);
        }
        final var name = root.path().getName(depth);
        return descend(
                directory,
                name,
                guards,
                child ->
                        visitRoot(
                                child, depth + 1, relative, guards, newLeaf, cancelled, operation));
    }

    private <T> T visitProject(
            SecureDirectoryStream<Path> directory,
            Path relative,
            int depth,
            List<DirectoryGuard> guards,
            boolean newLeaf,
            BooleanSupplier cancelled,
            FileOperation<T> operation)
            throws IOException {
        if (depth < relative.getNameCount() - 1) {
            if (ProjectFileVisibility.hidesDirectory(relative.subpath(0, depth + 1))) {
                throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
            }
            final var name = emittedName(directory, relative.getName(depth), cancelled);
            return descend(
                    directory,
                    name,
                    guards,
                    child -> {
                        if (newLeaf)
                            rejectNestedProject(
                                    child, name.getFileSystem().getPath("prometeu.json"));
                        return visitProject(
                                child, relative, depth + 1, guards, newLeaf, cancelled, operation);
                    });
        }
        if (ProjectFileVisibility.hidesFile(relative))
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        final var requested = relative.getName(depth);
        final var name = newLeaf ? requested : emittedName(directory, requested, cancelled);
        return operation.run(new Target(directory, name, relative, guards));
    }

    private static void rejectNestedProject(SecureDirectoryStream<Path> directory, Path descriptor)
            throws IOException {
        try {
            attributes(directory, descriptor);
        } catch (NoSuchFileException absent) {
            return;
        }
        throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
    }

    @FunctionalInterface
    private interface DirectoryOperation<T> {
        T run(SecureDirectoryStream<Path> directory) throws IOException;
    }

    private static <T> T descend(
            SecureDirectoryStream<Path> directory,
            Path name,
            List<DirectoryGuard> guards,
            DirectoryOperation<T> operation)
            throws IOException {
        final var expected = directoryKey(attributes(directory, name));
        final var guard = new DirectoryGuard(directory, name, expected);
        try (var child = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
            requireKey(expected, attributes(child));
            guards.add(guard);
            try {
                final var result = operation.run(child);
                guard.verify();
                return result;
            } finally {
                guards.removeLast();
            }
        }
    }

    private LocalSource observe(Target target, String languageId, BooleanSupplier cancelled)
            throws IOException {
        final var directory = target.directory();
        final var name = target.name();
        final var before = attributes(directory, name);
        if (!before.isRegularFile()) throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        if (before.fileKey() == null) throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
        if (before.size() > SourceText.MAX_BYTES) throw new SourceText.ReadFailure(Issue.TOO_LARGE);
        checkCancelled(cancelled);
        try (var channel =
                directory.newByteChannel(
                        name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            final var opened = attributes(directory, name);
            requireSameFile(before, opened);
            final var content = SourceText.readViewer(Channels.newInputStream(channel), cancelled);
            requireSameFile(opened, attributes(directory, name));
            if (content.format().byteCount() != opened.size()
                    || content.format().byteCount() != channel.size()) {
                throw new SourceText.ReadFailure(Issue.CHANGED);
            }
            final var relative = target.relative();
            final var origin = isManaged(relative) ? Origin.STUDIO_MANAGED : Origin.PROJECT;
            final var snapshot =
                    new Snapshot(
                            "local:" + root.path().resolve(relative),
                            displayPath(relative),
                            origin,
                            languageId,
                            content.text(),
                            content.format());
            return new LocalSource(snapshot, opened.fileKey(), target.directoryKeys());
        }
    }

    private LocalSource createTarget(
            Target target,
            byte[] bytes,
            DeletionSource original,
            Creation[] publicationAttempted,
            BeforePublication intent,
            BooleanSupplier cancelled)
            throws IOException {
        target.verifyDirectories();
        if (original != null && !original.source.directoryKeys().equals(target.directoryKeys()))
            throw conflict();
        final var languageId = original == null ? "text" : original.source.snapshot().languageId();
        final var directory = target.directory();
        final var name = target.name();
        try {
            attributes(directory, name);
            throw conflict();
        } catch (NoSuchFileException absent) {
            // A concurrent arrival is still rejected by the exclusive rename.
        }
        try (var stage = stageFile(target, bytes, original, languageId, cancelled)) {
            final var candidate = stage.publication();
            if (intent != null) {
                requireVacant(target, cancelled);
                intent.authorize(candidate);
                requireVacant(target, cancelled);
            }
            publishStage(target, stage, name, cancelled);
            publicationAttempted[0] = stage.creation();
            firstDirectorySync.sync(directory, name.getFileSystem().getPath("."));
            final var result = observe(target, languageId, () -> false);
            target.verifyCreationScope();
            if (!candidate.matches(result)) throw conflict();
            return result;
        }
    }

    private void publishStage(
            Target target, StagedFile stage, Path destination, BooleanSupplier cancelled)
            throws IOException {
        final var parent = root.path().resolve(target.relative()).getParent();
        final var directory = target.directory();
        ExclusiveSourceRename.publish(
                parent,
                directoryKey(attributes(directory)),
                stage.name(),
                destination,
                () -> {
                    target.verifyCreationScope();
                    final var attrs = attributes(directory, stage.name());
                    if (!attrs.isRegularFile()
                            || !Objects.equals(stage.publication().fileKey(), attrs.fileKey()))
                        throw conflict();
                    checkCancelled(cancelled);
                });
    }

    private record StagedFile(SecureDirectoryStream<Path> directory, Path name, Creation creation)
            implements AutoCloseable {
        Publication publication() {
            return creation.publication;
        }

        @Override
        public void close() throws IOException {
            removeStaging(directory, name, publication().fileKey());
        }
    }

    private StagedFile stageFile(
            Target target,
            byte[] bytes,
            DeletionSource original,
            String languageId,
            BooleanSupplier cancelled)
            throws IOException {
        final var directory = target.directory();
        final var name = target.name();
        final var staging =
                name.getFileSystem().getPath(".studio-save-" + UUID.randomUUID() + ".tmp");
        final var stageTarget =
                new Target(
                        directory,
                        staging,
                        target.relative().resolveSibling(staging),
                        target.guards());
        final var writable =
                Set.of(
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS);
        Object stagedKey = null;
        try {
            try (var channel =
                    directory.newByteChannel(
                            staging,
                            writable,
                            PosixFilePermissions.asFileAttribute(
                                    Set.of(
                                            PosixFilePermission.OWNER_READ,
                                            PosixFilePermission.OWNER_WRITE)))) {
                stagedKey = attributes(directory, staging).fileKey();
                if (stagedKey == null) throw unsupported("Cannot verify staged file identity");
                final var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    checkCancelled(cancelled);
                    channel.write(buffer);
                }
                if (original != null) {
                    preserveMode(directory, staging, original.mode, stagedKey);
                }
                if (!(channel instanceof FileChannel file))
                    throw unsupported("Cannot synchronize the staged file");
                file.force(true);
            }
            final var mode = writableMode(stageTarget, stagedKey).readAttributes();
            if (original != null) verifyPosixAttributes(mode, original.mode, stagedKey);
            final var metadata = nativeMetadata(stageTarget, stagedKey, cancelled);
            if (original != null) requireEqualMetadata(original.metadata, metadata);
            final var candidate =
                    new Publication(
                            stagedKey, SourceText.fingerprint(bytes), target.directoryKeys());
            if (!candidate.matches(observe(stageTarget, languageId, cancelled))) throw conflict();
            final var result =
                    new StagedFile(directory, staging, new Creation(candidate, mode, metadata));
            stagedKey = null;
            return result;
        } finally {
            if (stagedKey != null) removeStaging(directory, staging, stagedKey);
        }
    }

    private LocalSource writeTarget(
            Target target,
            LocalSource baseline,
            byte[] bytes,
            BeforePublication intent,
            Publication[] publicationAttempted,
            BooleanSupplier cancelled,
            boolean strictSync)
            throws IOException {
        if (isManaged(target.relative())) throw unsupported("Studio-managed files are read-only");
        if (!target.directoryKeys().equals(baseline.directoryKeys())) throw conflict();
        target.verifyDirectories();
        final var directory = target.directory();
        final var name = target.name();
        final var mode = writableMode(target, baseline.fileKey());
        final var original = mode.readAttributes();
        final var metadata = nativeMetadata(target, baseline.fileKey(), cancelled);
        final var staging =
                name.getFileSystem().getPath(".studio-save-" + UUID.randomUUID() + ".tmp");
        final var stageTarget =
                new Target(
                        directory,
                        staging,
                        target.relative().resolveSibling(staging),
                        target.guards());
        final var writable =
                Set.of(
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS);
        Object stagedKey = null;
        final var fingerprint = SourceText.fingerprint(bytes);
        try {
            try (var channel =
                    directory.newByteChannel(
                            staging,
                            writable,
                            PosixFilePermissions.asFileAttribute(
                                    Set.of(
                                            PosixFilePermission.OWNER_READ,
                                            PosixFilePermission.OWNER_WRITE)))) {
                stagedKey = attributes(directory, staging).fileKey();
                if (stagedKey == null) throw unsupported("Cannot verify staged file identity");
                requireEqualMetadata(metadata, nativeMetadata(stageTarget, stagedKey, cancelled));
                final var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    checkCancelled(cancelled);
                    channel.write(buffer);
                }
                preserveMode(directory, staging, original, stagedKey);
                requireEqualMetadata(metadata, nativeMetadata(stageTarget, stagedKey, cancelled));
                if (!(channel instanceof FileChannel file))
                    throw unsupported("Cannot synchronize the staged file");
                file.force(true);
            }
            final var staged = observe(stageTarget, baseline.snapshot().languageId(), cancelled);
            if (!Objects.equals(stagedKey, staged.fileKey())
                    || !staged.snapshot().format().sha256().equals(fingerprint)) throw conflict();
            verifyUnixIdentity(root.path().resolve(stageTarget.relative()), stagedKey);
            final var candidate = new Publication(stagedKey, fingerprint, target.directoryKeys());
            intent.authorize(candidate);
            requireEqualMetadata(metadata, nativeMetadata(target, baseline.fileKey(), cancelled));
            final var current = observe(target, baseline.snapshot().languageId(), cancelled);
            if (!sameBaseline(current, baseline)) throw conflict();
            final var currentMode = mode.readAttributes();
            verifyPosixAttributes(currentMode, original, baseline.fileKey());
            requireNoAcl(directory, name);
            verifyUnixIdentity(root.path().resolve(target.relative()), baseline.fileKey());
            target.verifyDirectories();
            if (!Objects.equals(attributes(directory, staging).fileKey(), stagedKey))
                throw conflict();
            checkCancelled(cancelled);
            publicationAttempted[0] = candidate;
            directory.move(staging, directory, name);
            stagedKey = null;
            if (strictSync) firstDirectorySync.sync(directory, name.getFileSystem().getPath("."));
            else directorySync.sync(directory, name.getFileSystem().getPath("."));
            final var result = observe(target, baseline.snapshot().languageId(), () -> false);
            if (!publicationAttempted[0].matches(result)) {
                throw conflict();
            }
            return result;
        } finally {
            if (stagedKey != null) removeStaging(directory, staging, stagedKey);
        }
    }

    private static void removeStaging(
            SecureDirectoryStream<Path> directory, Path staging, Object key) throws IOException {
        try {
            if (Objects.equals(attributes(directory, staging).fileKey(), key))
                directory.deleteFile(staging);
        } catch (NoSuchFileException removed) {
            // The staged name has already been consumed or removed.
        }
    }

    private static void synchronizeDirectory(SecureDirectoryStream<Path> directory, Path dot)
            throws IOException {
        try {
            forceDirectory(directory, dot);
        } catch (UnsupportedOperationException unsupported) {
            // Directory synchronization for an existing-file replacement is provider-dependent.
        }
    }

    private static void forceDirectory(SecureDirectoryStream<Path> directory, Path dot)
            throws IOException {
        try (var channel =
                directory.newByteChannel(
                        dot, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            if (!(channel instanceof FileChannel file)) {
                throw new UnsupportedOperationException(
                        "Cannot synchronize the publication directory");
            }
            file.force(true);
        }
    }

    private PosixFileAttributeView writableMode(Target target, Object key) throws IOException {
        final var path = root.path().resolve(target.relative());
        final var mode =
                target.directory()
                        .getFileAttributeView(
                                target.name(),
                                PosixFileAttributeView.class,
                                LinkOption.NOFOLLOW_LINKS);
        if (mode == null)
            throw unsupported("File permissions cannot be preserved on this filesystem");
        final var observed = mode.readAttributes();
        if (!observed.isRegularFile() || !Objects.equals(observed.fileKey(), key)) throw conflict();
        if (!observed.permissions().contains(PosixFilePermission.OWNER_WRITE)
                && !observed.permissions().contains(PosixFilePermission.GROUP_WRITE)
                && !observed.permissions().contains(PosixFilePermission.OTHERS_WRITE)) {
            throw unsupported("The file is read-only");
        }
        verifyUnixIdentity(path, key);
        requireNoAcl(target.directory(), target.name());
        if (!Files.isWritable(path)) throw unsupported("The file is not writable");
        return mode;
    }

    private static void verifyPosixAttributes(
            PosixFileAttributes observed, PosixFileAttributes expected, Object key)
            throws IOException {
        if (!Objects.equals(observed.fileKey(), key)
                || !observed.permissions().equals(expected.permissions())
                || !observed.owner().equals(expected.owner())
                || !observed.group().equals(expected.group())) {
            throw conflict();
        }
    }

    private static void preserveMode(
            SecureDirectoryStream<Path> directory,
            Path stage,
            PosixFileAttributes original,
            Object stagedKey)
            throws IOException {
        final var view =
                directory.getFileAttributeView(
                        stage, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null)
            throw unsupported("File permissions cannot be preserved on this filesystem");
        final var staged = view.readAttributes();
        if (!Objects.equals(stagedKey, staged.fileKey())) throw conflict();
        if (!staged.owner().equals(original.owner())) view.setOwner(original.owner());
        if (!staged.group().equals(original.group())) view.setGroup(original.group());
        view.setPermissions(original.permissions());
        verifyPosixAttributes(view.readAttributes(), original, stagedKey);
    }

    private static void requireNoAcl(SecureDirectoryStream<Path> directory, Path name)
            throws IOException {
        final var acl =
                directory.getFileAttributeView(
                        name, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl != null && !acl.getAcl().isEmpty())
            throw unsupported("File ACLs cannot be preserved");
    }

    private SourceFileMetadata.Observation nativeMetadata(
            Target target, Object key, BooleanSupplier cancelled) throws IOException {
        final var path = root.path().resolve(target.relative());
        target.verifyDirectories();
        final long inode = verifyUnixIdentity(path, key);
        requireNoAcl(target.directory(), target.name());
        final SourceFileMetadata.Observation observation;
        try {
            observation = metadataProbe.inspect(path, key, inode, cancelled);
        } catch (SourceFileMetadata.Unavailable unavailable) {
            throw unsupported(unavailable.getMessage());
        }
        target.verifyDirectories();
        if (!Objects.equals(attributes(target.directory(), target.name()).fileKey(), key)
                || verifyUnixIdentity(path, key) != inode) throw conflict();
        return observation;
    }

    private static void requireEqualMetadata(
            SourceFileMetadata.Observation original, SourceFileMetadata.Observation staged)
            throws IOException {
        if (!original.equals(staged)) throw unsupported("File provenance cannot be preserved");
    }

    public static boolean sameBaseline(LocalSource first, LocalSource second) {
        return first.snapshot().id().equals(second.snapshot().id())
                && first.snapshot().origin() == second.snapshot().origin()
                && first.directoryKeys().equals(second.directoryKeys())
                && Objects.equals(first.fileKey(), second.fileKey())
                && first.snapshot().format().sha256().equals(second.snapshot().format().sha256());
    }

    private static boolean isManaged(Path relative) {
        return ProjectFileOwnership.isStudioManaged(relative, ProjectFiles.Kind.FILE);
    }

    private static long verifyUnixIdentity(Path path, Object expectedKey) throws IOException {
        try {
            final var attrs =
                    Files.readAttributes(
                            path, "unix:nlink,fileKey,mode,ino", LinkOption.NOFOLLOW_LINKS);
            if (!Objects.equals(attrs.get("fileKey"), expectedKey)) throw conflict();
            if (!(attrs.get("nlink") instanceof Number count) || count.longValue() != 1) {
                throw unsupported("Hard-linked files are read-only");
            }
            if (!(attrs.get("mode") instanceof Number mode) || (mode.intValue() & 07000) != 0) {
                throw unsupported("Special file permissions cannot be preserved");
            }
            if (!(attrs.get("ino") instanceof Number inode))
                throw unsupported("Cannot verify the native file identity");
            return inode.longValue();
        } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
            throw unsupported("Cannot verify the file link count");
        }
    }

    public static WriteFailure unreconciledPublication() {
        return new WriteFailure(
                SaveStatus.UNCERTAIN, "The earlier save publication could not be reconciled");
    }

    private static WriteFailure conflict() {
        return new WriteFailure(SaveStatus.CONFLICT, "The file changed on disk");
    }

    private static WriteFailure unsupported(String message) {
        return new WriteFailure(SaveStatus.UNSUPPORTED, message);
    }

    private static Path emittedName(
            SecureDirectoryStream<Path> directory, Path requested, BooleanSupplier cancelled)
            throws IOException {
        // Use exact directory spelling even on providers whose Path equality folds case.
        for (final var entry : directory) {
            checkCancelled(cancelled);
            final var name = entry.getFileName();
            if (name.toString().equals(requested.toString())) {
                return name;
            }
        }
        checkCancelled(cancelled);
        throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
    }

    private static String displayPath(Path path) {
        return path.toString().replace(path.getFileSystem().getSeparator(), "/");
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory)
            throws IOException {
        final var view = directory.getFileAttributeView(BasicFileAttributeView.class);
        if (view == null) {
            throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
        }
        return view.readAttributes();
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory, Path name)
            throws IOException {
        final var view =
                directory.getFileAttributeView(
                        name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
        }
        return view.readAttributes();
    }

    private static Object directoryKey(BasicFileAttributes attributes) throws IOException {
        if (!attributes.isDirectory()) {
            throw new SourceText.ReadFailure(Issue.NOT_ADMITTED);
        }
        if (attributes.fileKey() == null) {
            throw new SourceText.ReadFailure(Issue.UNAVAILABLE);
        }
        return attributes.fileKey();
    }

    private static void requireKey(Object expected, BasicFileAttributes attributes)
            throws IOException {
        if (!Objects.equals(expected, directoryKey(attributes))) {
            throw new SourceText.ReadFailure(Issue.CHANGED);
        }
    }

    private static void requireSameFile(BasicFileAttributes before, BasicFileAttributes after)
            throws IOException {
        if (!after.isRegularFile()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new SourceText.ReadFailure(Issue.CHANGED);
        }
    }
}
