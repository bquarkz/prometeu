package p.studio.document.impl;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import p.studio.document.api.*;

/** Serializes recovery state across processes sharing this private directory. */
public final class TransactionalRecoveryStore {
    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();
    private final Path directory;
    private final FileDraftStore blobs;
    private final FileRecoveryLayoutJournal journal;

    public TransactionalRecoveryStore(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        FileDraftStore.createPrivateDirectories(this.directory);
        if (Files.isSymbolicLink(this.directory)
                || Files.getPosixFilePermissions(this.directory, LinkOption.NOFOLLOW_LINKS).stream()
                        .anyMatch(p ->
                                p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_")))
            throw new IOException("Recovery directory must be private");
        blobs = new FileDraftStore(this.directory.resolve("blobs"));
        journal = new FileRecoveryLayoutJournal(this.directory.resolve("journal"));
    }

    private <T> T locked(RecoveryStoreOperation<T> op) throws IOException {
        synchronized (LOCKS.computeIfAbsent(directory, ignored -> new Object())) {
            try (var raw = Files.newDirectoryStream(directory)) {
                if (!(raw instanceof SecureDirectoryStream<Path> secure))
                    throw new IOException("Secure recovery directory unavailable");
                var view = secure.getFileAttributeView(PosixFileAttributeView.class);
                if (view == null) throw new IOException("Private recovery attributes unavailable");
                var before = view.readAttributes();
                if (!before.isDirectory()
                        || before.fileKey() == null
                        || !before.fileKey()
                                .equals(
                                        Files.readAttributes(
                                                        directory,
                                                        BasicFileAttributes.class,
                                                        LinkOption.NOFOLLOW_LINKS)
                                                .fileKey()))
                    throw new IOException("Recovery directory identity changed");
                PrivateStorage.verify(directory, before.fileKey(), true);
                var lockPath = Path.of("lock");
                try (var opened =
                        secure.newByteChannel(
                                lockPath,
                                Set.of(
                                        StandardOpenOption.CREATE,
                                        StandardOpenOption.WRITE,
                                        LinkOption.NOFOLLOW_LINKS),
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------")))) {
                    if (!(opened instanceof FileChannel channel))
                        throw new IOException("Recovery lock unavailable");
                    var lockView =
                            secure.getFileAttributeView(
                                    lockPath,
                                    PosixFileAttributeView.class,
                                    LinkOption.NOFOLLOW_LINKS);
                    if (lockView == null)
                        throw new IOException("Recovery lock attributes unavailable");
                    var lockAttributes = lockView.readAttributes();
                    if (!lockAttributes.isRegularFile()
                            || lockAttributes.fileKey() == null
                            || !lockAttributes.owner().equals(before.owner())
                            || lockAttributes.permissions().stream()
                                    .anyMatch(p ->
                                            p.name().startsWith("GROUP_")
                                                    || p.name().startsWith("OTHERS_")))
                        throw new IOException("Recovery lock is not private");
                    PrivateStorage.verify(
                            directory.resolve(lockPath), lockAttributes.fileKey(), false);
                    try (var lock = channel.lock()) {
                        if (!lockAttributes.fileKey().equals(lockView.readAttributes().fileKey()))
                            throw new IOException("Recovery lock identity changed");
                        var result = op.run();
                        if (!lockAttributes.fileKey().equals(lockView.readAttributes().fileKey()))
                            throw new IOException("Recovery lock identity changed");
                        if (!before.fileKey()
                                .equals(
                                        Files.readAttributes(
                                                        directory,
                                                        BasicFileAttributes.class,
                                                        LinkOption.NOFOLLOW_LINKS)
                                                .fileKey()))
                            throw new IOException("Recovery directory identity changed");
                        return result;
                    }
                }
            }
        }
    }

    private RecoveryStoreState read() throws IOException {
        var marker = directory.resolve("initialized");
        boolean marked = SecureDraftFiles.exists(marker);
        if (marked) {
            var attrs =
                    Files.readAttributes(
                            marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.fileKey() == null)
                throw new IOException("Invalid recovery marker");
            try (var input = PrivateStorage.read(marker, attrs.fileKey())) {
                if (input.read() != 1 || input.read() != -1)
                    throw new IOException("Invalid recovery marker");
            }
        }
        var snapshot = journal.load();
        if (marked != (snapshot.revision() != 0))
            throw new IOException("Recovery journal initialization is incomplete");
        var state = new RecoveryStoreState();
        state.revision = snapshot.revision();
        if (snapshot.layout().length == 0) {
            state.layout = new byte[0];
            return state;
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(snapshot.layout()))) {
            if (in.readInt() != 0x54525331) throw new IOException("Invalid recovery state");
            int size = in.readInt();
            if (size < 0 || size > 8 * 1024 * 1024) throw new IOException("Invalid layout length");
            state.layout = in.readNBytes(size);
            if (state.layout.length != size) throw new IOException("Truncated layout");
            int count = in.readInt();
            if (count < 0 || count > 100000) throw new IOException("Invalid entry count");
            for (int i = 0; i < count; i++) {
                var key = new DocumentKey(in.readUTF(), Path.of(in.readUTF()));
                var incarnation = UUID.fromString(in.readUTF());
                var blob = in.readBoolean() ? UUID.fromString(in.readUTF()) : null;
                if (state.entries.put(key, new RecoveryStoreEntry(incarnation, blob)) != null)
                    throw new IOException("Duplicate document");
            }
            if (in.available() > 0) {
                int intents = in.readInt();
                if (intents < 0 || intents > 10000) throw new IOException("Invalid intent count");
                for (int i = 0; i < intents; i++) {
                    var id = UUID.fromString(in.readUTF());
                    int length = in.readInt();
                    if (length < 0 || length > 1024 * 1024)
                        throw new IOException("Invalid intent length");
                    byte[] data = in.readNBytes(length);
                    if (data.length != length || state.fileIntents.put(id, data) != null)
                        throw new IOException("Invalid file intent");
                }
            }
            if (in.available() > 0 && in.readBoolean()) {
                state.legacyMarker = in.readNBytes(32);
                if (state.legacyMarker.length != 32) throw new IOException("Invalid legacy marker");
            }
            if (in.available() > 0 && in.readBoolean()) {
                state.resourceNamespace = in.readLong();
                state.resourceSequence = in.readLong();
                if (state.resourceSequence < 0) throw new IOException("Invalid resource sequence");
            }
            if (in.read() != -1) throw new IOException("Trailing recovery data");
            return state;
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid recovery state", ex);
        }
    }

    private void write(RecoveryStoreState state) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(0x54525331);
            out.writeInt(state.layout.length);
            out.write(state.layout);
            out.writeInt(state.entries.size());
            for (var item : state.entries.entrySet()) {
                out.writeUTF(item.getKey().origin());
                out.writeUTF(item.getKey().path().toString());
                out.writeUTF(item.getValue().incarnation.toString());
                out.writeBoolean(item.getValue().blob != null);
                if (item.getValue().blob != null) out.writeUTF(item.getValue().blob.toString());
            }
            out.writeInt(state.fileIntents.size());
            for (var intent : state.fileIntents.entrySet()) {
                out.writeUTF(intent.getKey().toString());
                out.writeInt(intent.getValue().length);
                out.write(intent.getValue());
            }
            out.writeBoolean(state.legacyMarker != null);
            if (state.legacyMarker != null) out.write(state.legacyMarker);
            out.writeBoolean(state.resourceNamespace != null);
            if (state.resourceNamespace != null) {
                out.writeLong(state.resourceNamespace);
                out.writeLong(state.resourceSequence);
            }
        }
        if (state.revision == 0)
            SecureDraftFiles.replace(directory.resolve("initialized"), new byte[] {1});
        journal.commit(state.revision, bytes.toByteArray(), Set.of());
    }

    private static DocumentKey physical(UUID blob) {
        return new DocumentKey("blob", Path.of(blob.toString()));
    }

    /** Durably records an opaque file operation before its filesystem effect. */
    public UUID beginFileIntent(byte[] data) throws IOException {
        if (data.length > 1024 * 1024) throw new IOException("File intent too large");
        byte[] copy = data.clone();
        return locked(() -> {
            var state = read();
            if (state.fileIntents.size() >= 10000) throw new IOException("Too many file intents");
            var id = UUID.randomUUID();
            state.fileIntents.put(id, copy);
            write(state);
            return id;
        });
    }

    /** Reserves the journal only when no other file operation needs reconciliation. */
    public UUID beginExclusiveFileIntent(byte[] data) throws IOException {
        if (data.length > 1024 * 1024) throw new IOException("File intent too large");
        byte[] copy = data.clone();
        return locked(() -> {
            var state = read();
            if (!state.fileIntents.isEmpty()) throw new IOException("Unresolved file intent");
            var id = UUID.randomUUID();
            state.fileIntents.put(id, copy);
            write(state);
            return id;
        });
    }

    /** Keeps the interprocess recovery lock throughout the effect and its journal commit. */
    public boolean publishFileIntent(byte[] data, FilePublication publication) throws IOException {
        if (data.length > 1024 * 1024) throw new IOException("File intent too large");
        byte[] copy = data.clone();
        return locked(() -> {
            var state = read();
            if (!state.fileIntents.isEmpty()) throw new IOException("Unresolved file intent");
            var id = UUID.randomUUID();
            state.fileIntents.put(id, copy);
            write(state);
            if (!publication.publish()) return false;
            state = read();
            if (state.fileIntents.remove(id) == null) throw new IOException("Missing file intent");
            write(state);
            return true;
        });
    }

    /**
     * Returns the next sequence-scoped resource attempt ID; concurrent callers may receive the same
     * ID.
     */
    public UUID nextResourceIntentId() throws IOException {
        return locked(() -> {
            var state = read();
            if (state.resourceNamespace == null) {
                state.resourceNamespace = UUID.randomUUID().getMostSignificantBits();
                write(state);
            }
            if (state.resourceSequence == Long.MAX_VALUE)
                throw new IOException("Resource sequence exhausted");
            return new UUID(state.resourceNamespace, state.resourceSequence + 1);
        });
    }

    /** Publishes resources once and commits all resulting drafts before adopting them in memory. */
    public boolean publishResourceIntent(
            UUID id,
            byte[] description,
            Map<DocumentKey, UUID> expectedTokens,
            ResourcePublication publication,
            FilePublication adoption)
            throws IOException {
        Objects.requireNonNull(id);
        if (description.length > 1024 * 1024 - 32)
            throw new IOException("Resource intent too large");
        var tokens = Map.copyOf(expectedTokens);
        var prepared = resourceIntent("resource-prepared\n", description);
        var ready = resourceIntent("resource-adopt\n", description);
        return locked(() -> {
            var state = read();
            if (!state.fileIntents.isEmpty()
                    || state.resourceNamespace == null
                    || state.resourceSequence == Long.MAX_VALUE
                    || id.getMostSignificantBits() != state.resourceNamespace
                    || id.getLeastSignificantBits() != state.resourceSequence + 1) return false;
            for (var item : tokens.entrySet()) {
                var entry = state.entries.get(item.getKey());
                if (entry == null || !entry.incarnation.equals(item.getValue())) return false;
            }
            state.fileIntents.put(id, prepared);
            state.resourceSequence = id.getLeastSignificantBits();
            write(state);
            var drafts = Map.copyOf(publication.publish());
            if (!drafts.keySet().equals(tokens.keySet()))
                throw new IOException("Resource draft set changed");
            state = read();
            if (!Arrays.equals(state.fileIntents.get(id), prepared))
                throw new IOException("Resource intent changed");
            for (var item : tokens.entrySet()) {
                var entry = state.entries.get(item.getKey());
                if (entry == null || !entry.incarnation.equals(item.getValue()))
                    throw new IOException("Resource draft incarnation changed");
                var draft = drafts.get(item.getKey());
                UUID blob = null;
                if (draft.isPresent()) {
                    blob = UUID.randomUUID();
                    blobs.save(physical(blob), draft.orElseThrow());
                }
                state.entries.put(item.getKey(), new RecoveryStoreEntry(id, blob));
            }
            state.fileIntents.put(id, ready);
            write(state);
            if (!adoption.publish()) return false;
            state = read();
            if (!Arrays.equals(state.fileIntents.get(id), ready))
                throw new IOException("Resource intent changed");
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Retries adoption of already committed drafts without publishing the resource again. */
    public boolean retryResourceAdoption(
            UUID id, byte[] description, Set<DocumentKey> keys, FilePublication adoption)
            throws IOException {
        var expected = resourceIntent("resource-adopt\n", description);
        var selected = Set.copyOf(keys);
        return locked(() -> {
            var state = read();
            if (state.resourceNamespace == null
                    || id.getMostSignificantBits() != state.resourceNamespace
                    || id.getLeastSignificantBits() <= 0
                    || id.getLeastSignificantBits() > state.resourceSequence) return false;
            var actual = new HashSet<DocumentKey>();
            state.entries.forEach((key, entry) -> {
                if (id.equals(entry.incarnation)) actual.add(key);
            });
            if (!actual.equals(selected)) return false;
            if (state.fileIntents.get(id) == null) {
                // A failed post-commit check can lose the acknowledgment response.
                if (selected.isEmpty() || !state.fileIntents.isEmpty()) return false;
                return adoption.publish();
            }
            if (!Arrays.equals(state.fileIntents.get(id), expected)) return false;
            if (!adoption.publish()) return false;
            state = read();
            if (!Arrays.equals(state.fileIntents.get(id), expected))
                throw new IOException("Resource intent changed");
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    private static byte[] resourceIntent(String prefix, byte[] description) {
        var header = prefix.getBytes(StandardCharsets.UTF_8);
        var result = Arrays.copyOf(header, header.length + description.length);
        System.arraycopy(description, 0, result, header.length, description.length);
        return result;
    }

    /** Acknowledges an explicitly reviewed resource state without publishing it again. */
    public boolean acknowledgeReviewedResource(
            UUID id,
            String stage,
            byte[] description,
            long expectedRevision,
            byte[] expectedLayout,
            FilePublication validation)
            throws IOException {
        if (!stage.equals("resource-prepared") && !stage.equals("resource-adopt"))
            throw new IOException("Invalid resource intent stage");
        var expectedIntent = resourceIntent(stage + "\n", description);
        var layout = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            if (state.resourceNamespace == null
                    || id.getMostSignificantBits() != state.resourceNamespace
                    || id.getLeastSignificantBits() <= 0
                    || id.getLeastSignificantBits() > state.resourceSequence
                    || !Arrays.equals(state.layout, layout)) return false;
            if (state.revision == expectedRevision + 1 && state.fileIntents.isEmpty())
                return validation.publish();
            if (state.revision != expectedRevision
                    || !Arrays.equals(state.fileIntents.get(id), expectedIntent)) return false;
            if (!validation.publish()) return false;
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Publishes an effect and commits its recovery layout and document identity together. */
    public Optional<UUID> publishFileIntentAndTransition(
            byte[] data,
            FilePublication publication,
            long expectedRevision,
            byte[] expectedLayout,
            byte[] nextLayout,
            DocumentKey source,
            UUID incarnation,
            DocumentKey destination)
            throws IOException {
        if (data.length > 1024 * 1024) throw new IOException("File intent too large");
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        byte[] next = nextLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(source);
            if (!state.fileIntents.isEmpty()
                    || state.revision != expectedRevision
                    || !Arrays.equals(state.layout, expected)
                    || (incarnation == null
                            ? entry != null
                            : entry == null || !entry.incarnation.equals(incarnation))
                    || (destination != null && state.entries.containsKey(destination)))
                return Optional.empty();
            var id = UUID.randomUUID();
            state.fileIntents.put(id, copy);
            write(state);
            if (!publication.publish()) return Optional.empty();
            state = read();
            entry = state.entries.get(source);
            if ((incarnation == null
                            ? entry != null
                            : entry == null || !entry.incarnation.equals(incarnation))
                    || state.fileIntents.remove(id) == null)
                throw new IOException("Recovery state changed during publication");
            state.entries.remove(source);
            var token = UUID.randomUUID();
            if (destination != null)
                state.entries.put(
                        destination,
                        new RecoveryStoreEntry(token, entry == null ? null : entry.blob));
            state.layout = next;
            write(state);
            return Optional.of(token);
        });
    }

    /** Keeps a move intent until the committed destination is adopted by the live document. */
    public boolean publishFileMoveForAdoption(
            UUID id,
            byte[] data,
            FilePublication publication,
            long expectedRevision,
            byte[] expectedLayout,
            byte[] nextLayout,
            DocumentKey source,
            UUID incarnation,
            DocumentKey destination,
            FilePublication adoption)
            throws IOException {
        Objects.requireNonNull(id);
        Objects.requireNonNull(destination);
        if (data.length > 1024 * 1024) throw new IOException("File intent too large");
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        byte[] next = nextLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(source);
            if (!state.fileIntents.isEmpty()
                    || state.revision != expectedRevision
                    || !Arrays.equals(state.layout, expected)
                    || (incarnation == null
                            ? entry != null
                            : entry == null || !entry.incarnation.equals(incarnation))
                    || state.entries.containsKey(destination)) return false;
            state.fileIntents.put(id, copy);
            write(state);
            if (!publication.publish()) return false;
            state = read();
            entry = state.entries.get(source);
            if ((incarnation == null
                            ? entry != null
                            : entry == null || !entry.incarnation.equals(incarnation))
                    || !Arrays.equals(state.fileIntents.get(id), copy)
                    || state.entries.containsKey(destination))
                throw new IOException("Recovery state changed during publication");
            state.entries.remove(source);
            state.entries.put(
                    destination, new RecoveryStoreEntry(id, entry == null ? null : entry.blob));
            state.layout = next;
            write(state);
            if (!adoption.publish()) return false;
            state = read();
            entry = state.entries.get(destination);
            if (entry == null
                    || !id.equals(entry.incarnation)
                    || !Arrays.equals(state.fileIntents.get(id), copy))
                throw new IOException("Recovery state changed during adoption");
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Retries only adoption of an already committed move while retaining the recovery lock. */
    public boolean retryFileMoveAdoption(
            UUID id,
            byte[] data,
            byte[] expectedLayout,
            DocumentKey source,
            DocumentKey destination,
            FilePublication adoption)
            throws IOException {
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(destination);
            if (!Arrays.equals(state.fileIntents.get(id), copy)
                    || !Arrays.equals(state.layout, expected)
                    || state.entries.containsKey(source)
                    || entry == null
                    || !id.equals(entry.incarnation)) return false;
            if (!adoption.publish()) return false;
            state = read();
            entry = state.entries.get(destination);
            if (!Arrays.equals(state.fileIntents.get(id), copy)
                    || !Arrays.equals(state.layout, expected)
                    || state.entries.containsKey(source)
                    || entry == null
                    || !id.equals(entry.incarnation))
                throw new IOException("Recovery state changed during adoption");
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Commits a reviewed existing move without repeating its filesystem effect. */
    public boolean adoptReviewedFileMove(
            UUID id,
            byte[] data,
            long expectedRevision,
            byte[] expectedLayout,
            byte[] nextLayout,
            DocumentKey source,
            UUID incarnation,
            DocumentKey destination,
            FilePublication validation,
            FilePublication adoption)
            throws IOException {
        Objects.requireNonNull(id);
        Objects.requireNonNull(destination);
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        byte[] next = nextLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(source);
            if (state.revision != expectedRevision
                    || !Arrays.equals(state.layout, expected)
                    || !Arrays.equals(state.fileIntents.get(id), copy)
                    || (incarnation == null
                            ? entry != null
                            : entry == null || !entry.incarnation.equals(incarnation))
                    || state.entries.containsKey(destination)) return false;
            if (!validation.publish()) return false;
            state.entries.remove(source);
            state.entries.put(
                    destination, new RecoveryStoreEntry(id, entry == null ? null : entry.blob));
            state.layout = next;
            write(state);
            if (!adoption.publish()) return false;
            state = read();
            entry = state.entries.get(destination);
            if (!Arrays.equals(state.fileIntents.get(id), copy)
                    || !Arrays.equals(state.layout, next)
                    || state.entries.containsKey(source)
                    || entry == null
                    || !id.equals(entry.incarnation))
                throw new IOException("Recovery state changed during reviewed adoption");
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Acknowledges a reviewed move with no effect, without changing layout or files. */
    public boolean acknowledgeReviewedNoMove(
            UUID id,
            byte[] data,
            long expectedRevision,
            byte[] expectedLayout,
            FilePublication validation)
            throws IOException {
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            if (state.revision == expectedRevision + 1
                    && Arrays.equals(state.layout, expected)
                    && state.fileIntents.isEmpty()
                    && state.entries.values().stream()
                            .noneMatch(entry -> id.equals(entry.incarnation)))
                return validation.publish();
            if (state.revision != expectedRevision
                    || !Arrays.equals(state.layout, expected)
                    || !Arrays.equals(state.fileIntents.get(id), copy)
                    || state.entries.values().stream()
                            .anyMatch(entry -> id.equals(entry.incarnation))) return false;
            if (!validation.publish()) return false;
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Acknowledges a committed move after explicit review and endpoint revalidation. */
    public boolean acknowledgeReviewedCommittedMove(
            UUID id,
            byte[] data,
            byte[] expectedLayout,
            DocumentKey source,
            DocumentKey destination,
            FilePublication validation)
            throws IOException {
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(destination);
            if (!Arrays.equals(state.fileIntents.get(id), copy)
                    || !Arrays.equals(state.layout, expected)
                    || state.entries.containsKey(source)
                    || entry == null
                    || !id.equals(entry.incarnation)) return false;
            if (!validation.publish()) return false;
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Checks whether the specific intent committed its layout and destination incarnation. */
    public boolean fileMoveAdoptionCommitted(
            UUID id,
            byte[] data,
            byte[] expectedLayout,
            DocumentKey source,
            DocumentKey destination)
            throws IOException {
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(destination);
            return Arrays.equals(state.fileIntents.get(id), copy)
                    && Arrays.equals(state.layout, expected)
                    && !state.entries.containsKey(source)
                    && entry != null
                    && id.equals(entry.incarnation);
        });
    }

    /** Acknowledges an adopted move, including a retry after an uncertain acknowledgment. */
    public boolean acknowledgeFileMove(
            UUID id,
            byte[] data,
            byte[] expectedLayout,
            DocumentKey source,
            DocumentKey destination)
            throws IOException {
        byte[] copy = data.clone();
        byte[] expected = expectedLayout.clone();
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(destination);
            if (!Arrays.equals(state.layout, expected)
                    || state.entries.containsKey(source)
                    || entry == null
                    || !id.equals(entry.incarnation)) return false;
            var intent = state.fileIntents.get(id);
            if (intent == null) return true;
            if (!Arrays.equals(intent, copy)) return false;
            state.fileIntents.remove(id);
            write(state);
            return true;
        });
    }

    /** Returns defensive copies of all unresolved file operations. */
    public Map<UUID, byte[]> fileIntents() throws IOException {
        return locked(() -> {
            var result = new HashMap<UUID, byte[]>();
            read().fileIntents.forEach((id, data) -> result.put(id, data.clone()));
            return Map.copyOf(result);
        });
    }

    /** Resolves an operation only after its effect has been verified and adopted. */
    public void completeFileIntent(UUID id) throws IOException {
        locked(() -> {
            var state = read();
            if (state.entries.values().stream().anyMatch(entry -> id.equals(entry.incarnation)))
                throw new IOException("Move adoption must be acknowledged explicitly");
            if (state.fileIntents.remove(id) == null) throw new IOException("Unknown file intent");
            write(state);
            return null;
        });
    }

    /** Commits a layout transition and resolves its file intent in the same journal entry. */
    public boolean completeFileIntent(
            UUID id, long expectedRevision, byte[] expectedLayout, byte[] nextLayout)
            throws IOException {
        byte[] expected = expectedLayout.clone();
        byte[] next = nextLayout.clone();
        return locked(() -> {
            var state = read();
            if (state.revision != expectedRevision || !Arrays.equals(state.layout, expected))
                return false;
            if (state.entries.values().stream().anyMatch(entry -> id.equals(entry.incarnation)))
                throw new IOException("Move adoption must be acknowledged explicitly");
            if (state.fileIntents.remove(id) == null) throw new IOException("Unknown file intent");
            state.layout = next;
            write(state);
            return true;
        });
    }

    /** Begins a new incarnation, invalidating any earlier editor token. */
    public UUID begin(DocumentKey key) throws IOException {
        return locked(() -> {
            var state = read();
            var id = UUID.randomUUID();
            var old = state.entries.get(key);
            if (old != null && state.fileIntents.containsKey(old.incarnation))
                throw new IOException("File move adoption requires review");
            state.entries.put(key, new RecoveryStoreEntry(id, old == null ? null : old.blob));
            write(state);
            return id;
        });
    }

    public void save(DocumentKey key, UUID incarnation, Draft draft) throws IOException {
        locked(() -> {
            var state = read();
            var entry = state.entries.get(key);
            if (entry == null || !entry.incarnation.equals(incarnation))
                throw new IOException("Stale document incarnation");
            var blob = UUID.randomUUID();
            blobs.save(physical(blob), draft);
            entry.blob = blob;
            write(state);
            return null;
        });
    }

    public Optional<Draft> load(DocumentKey key) throws IOException {
        return locked(() -> {
            var entry = read().entries.get(key);
            if (entry == null || entry.blob == null) return Optional.empty();
            return Optional.of(
                    blobs.load(physical(entry.blob))
                            .orElseThrow(() -> new IOException("Missing recovery blob")));
        });
    }

    public Set<DocumentKey> list() throws IOException {
        return locked(() -> {
            var keys = new HashSet<DocumentKey>();
            read().entries
                    .forEach((key, entry) -> {
                        if (entry.blob != null) keys.add(key);
                    });
            return Set.copyOf(keys);
        });
    }

    /** Removes a draft while preserving the committed layout. */
    public void remove(DocumentKey key, UUID incarnation) throws IOException {
        locked(() -> {
            var state = read();
            var entry = state.entries.get(key);
            if (entry == null || !entry.incarnation.equals(incarnation))
                throw new IOException("Stale document incarnation");
            state.entries.remove(key);
            write(state);
            return null;
        });
    }

    /** Moves an incarnation to an unoccupied key and returns its new token. */
    public UUID move(DocumentKey source, UUID incarnation, DocumentKey destination)
            throws IOException {
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(source);
            if (entry == null
                    || !entry.incarnation.equals(incarnation)
                    || state.entries.containsKey(destination))
                throw new IOException("Stale source or occupied destination");
            var next = UUID.randomUUID();
            state.entries.remove(source);
            state.entries.put(destination, new RecoveryStoreEntry(next, entry.blob));
            write(state);
            return next;
        });
    }

    /** Returns layout and revision together for a subsequent conditional move. */
    public RecoveryLayout snapshot() throws IOException {
        return locked(() -> {
            var state = read();
            return new RecoveryLayout(state.revision, state.layout, Set.of());
        });
    }

    /** Replaces layout only when both the journal revision and previous layout match. */
    public boolean compareAndSetLayout(
            long expectedRevision, byte[] expectedLayout, byte[] nextLayout) throws IOException {
        return locked(() -> {
            var state = read();
            if (state.revision != expectedRevision || !Arrays.equals(state.layout, expectedLayout))
                return false;
            state.layout = nextLayout.clone();
            write(state);
            return true;
        });
    }

    /** Moves an incarnation and replaces its layout in the same conditional commit. */
    public UUID move(
            DocumentKey source,
            UUID incarnation,
            DocumentKey destination,
            long expectedRevision,
            byte[] layout)
            throws IOException {
        return locked(() -> {
            var state = read();
            var entry = state.entries.get(source);
            if (state.revision != expectedRevision
                    || entry == null
                    || !entry.incarnation.equals(incarnation)
                    || state.entries.containsKey(destination))
                throw new IOException("Stale recovery state or occupied destination");
            var next = UUID.randomUUID();
            state.entries.remove(source);
            state.entries.put(destination, new RecoveryStoreEntry(next, entry.blob));
            state.layout = layout.clone();
            write(state);
            return next;
        });
    }

    /** Removes unreferenced blobs only after reading an established durable manifest. */
    public void collectOrphans() throws IOException {
        locked(() -> {
            var state = read();
            if (state.revision == 0) return null;
            var live = new HashSet<DocumentKey>();
            for (var entry : state.entries.values()) {
                if (entry.blob != null) {
                    var key = physical(entry.blob);
                    if (blobs.load(key).isEmpty()) throw new IOException("Missing recovery blob");
                    live.add(key);
                }
            }
            for (var key : blobs.list()) if (!live.contains(key)) blobs.remove(key);
            return null;
        });
    }

    public byte[] layout() throws IOException {
        return locked(() -> read().layout.clone());
    }

    /** Conditionally publishes the layout and removes the selected incarnations together. */
    public void discard(byte[] layout, Map<DocumentKey, UUID> discarded, long expectedRevision)
            throws IOException {
        locked(() -> {
            var state = read();
            if (state.revision != expectedRevision) throw new IOException("Recovery state changed");
            for (var item : discarded.entrySet()) {
                var entry = state.entries.get(item.getKey());
                if (entry == null || !entry.incarnation.equals(item.getValue()))
                    throw new IOException("Stale document incarnation");
            }
            discarded.keySet().forEach(state.entries::remove);
            state.layout = layout.clone();
            write(state);
            return null;
        });
    }

    /** Publishes the updated layout and removes the selected incarnations together. */
    public void discard(byte[] layout, Map<DocumentKey, UUID> discarded) throws IOException {
        locked(() -> {
            var state = read();
            for (var item : discarded.entrySet()) {
                var entry = state.entries.get(item.getKey());
                if (entry == null || !entry.incarnation.equals(item.getValue()))
                    throw new IOException("Stale document incarnation");
            }
            discarded.keySet().forEach(state.entries::remove);
            state.layout = layout.clone();
            write(state);
            return null;
        });
    }
}
