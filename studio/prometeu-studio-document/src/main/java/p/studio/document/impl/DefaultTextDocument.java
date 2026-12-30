package p.studio.document.impl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import p.studio.document.api.*;
import p.vfs.api.VfsEntry;
import p.vfs.api.VfsEntryKind;

final class DefaultTextDocument implements TextDocument {
    private volatile long stateStamp;

    long stateStamp() {
        return stateStamp;
    }

    private DocumentKey key;
    private final DocumentOrigin origin;
    private final DraftStore drafts;
    private final Consumer<DefaultTextDocument> onClose;
    private final java.util.function.BiPredicate<DefaultTextDocument, java.nio.file.Path> onMove;
    private final List<Consumer<DocumentSnapshot>> listeners = new ArrayList<>();
    private volatile VfsEntry entry;
    private byte[] base;
    private String baseFileKey;
    private String text;
    private String baseline;
    private long revision;
    private boolean conversion;
    private boolean unavailable;
    private boolean recoveryOnly;
    private boolean unbound;
    private boolean firstApplied;
    private boolean relocationPending;
    private boolean conflict;
    private String external;
    private VfsEntry externalEntry;
    private byte[] externalBytes;
    private boolean closed;
    private boolean closing;
    private boolean publishing;
    private final java.util.concurrent.ExecutorService draftWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "document-draft");
                thread.setDaemon(true);
                return thread;
            });
    private Draft queuedDraft;
    private boolean draftQueued;
    private boolean draftWriting;
    private IOException draftFailure;
    private byte[] receipt;
    private byte[] pendingBytes;
    private String pendingText;
    private java.nio.file.Path pendingCopyDestination;

    DefaultTextDocument(
            DocumentKey key,
            DocumentOrigin origin,
            DraftStore drafts,
            Consumer<DefaultTextDocument> onClose,
            java.util.function.BiPredicate<DefaultTextDocument, java.nio.file.Path> onMove)
            throws IOException {
        this(key, origin, drafts, onClose, onMove, null);
    }

    DefaultTextDocument(
            DocumentKey key,
            DocumentOrigin origin,
            DraftStore drafts,
            Consumer<DefaultTextDocument> onClose,
            java.util.function.BiPredicate<DefaultTextDocument, java.nio.file.Path> onMove,
            Draft recovery)
            throws IOException {
        this.key = key;
        this.origin = origin;
        this.drafts = drafts;
        this.onClose = onClose;
        this.onMove = onMove;
        Loaded loaded = null;
        String loadedText = null;
        try {
            loaded = recovery == null ? readForOpen() : readStable();
            loadedText = decode(loaded.bytes());
        } catch (IOException | RuntimeException failure) {
            if (recovery == null || Thread.currentThread().isInterrupted()) throw failure;
            loaded = null;
        }
        if (loaded != null) {
            entry = loaded.entry();
            baseFileKey = entry.fileKey();
            base = loaded.bytes();
            baseline = loadedText;
            text = baseline;
            conversion = hasCarriageReturn(base);
        } else {
            unavailable = true;
            recoveryOnly = true;
        }
        var draft =
                recovery != null
                        ? java.util.Optional.of(recovery)
                        : origin.readOnly() ? java.util.Optional.<Draft>empty() : drafts.load(key);
        if (draft.isPresent()) {
            var recovered = draft.get();
            text = recovered.text();
            if (loaded != null
                    && (!Arrays.equals(recovered.base(), base)
                            || recovered.baseFileKey() == null
                            || !Objects.equals(recovered.baseFileKey(), entry.fileKey()))) {
                conflict = true;
                external = baseline;
                externalEntry = entry;
                externalBytes = base.clone();
            }
            baseFileKey = recovered.baseFileKey();
            base = recovered.base();
            baseline = decode(base);
            conversion = hasCarriageReturn(base);
            receipt = recovered.receipt();
            pendingBytes = recovered.pending();
            pendingCopyDestination = recovered.copyDestination();
            if (pendingBytes != null) pendingText = decode(pendingBytes);
        }
    }

    DefaultTextDocument(
            DocumentKey key,
            DocumentOrigin origin,
            DraftStore drafts,
            Consumer<DefaultTextDocument> onClose,
            java.util.function.BiPredicate<DefaultTextDocument, java.nio.file.Path> onMove,
            boolean unbound) {
        this.key = key;
        this.origin = origin;
        this.drafts = drafts;
        this.onClose = onClose;
        this.onMove = onMove;
        this.base = new byte[0];
        this.baseline = "";
        this.text = "";
        this.unbound = unbound;
    }

    DefaultTextDocument(
            DocumentKey key,
            DocumentOrigin origin,
            DraftStore drafts,
            Consumer<DefaultTextDocument> onClose,
            java.util.function.BiPredicate<DefaultTextDocument, java.nio.file.Path> onMove,
            Draft recovery,
            long revision)
            throws IOException {
        this(key, origin, drafts, onClose, onMove, true);
        this.text = recovery.text();
        this.base = recovery.base();
        this.baseline = decode(base);
        this.baseFileKey = recovery.baseFileKey();
        this.receipt = recovery.receipt();
        this.pendingBytes = recovery.pending();
        this.pendingCopyDestination = recovery.copyDestination();
        this.pendingText = pendingBytes == null ? null : decode(pendingBytes);
        this.revision = revision;
    }

    private Loaded readForOpen() throws IOException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (true) {
            try {
                return readStable();
            } catch (IOException failure) {
                var observed = origin.vfs().snapshot();
                if (System.nanoTime() >= deadline
                        || (!observed.degraded() && !observed.entries().containsKey(key.path())))
                    throw failure;
                try {
                    Thread.sleep(25);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Opening cancelled", interrupted);
                }
            }
        }
    }

    private Loaded readStable() throws IOException {
        return readStable(key.path());
    }

    private Loaded readStable(java.nio.file.Path path) throws IOException {
        var vfs = origin.vfs();
        for (int attempt = 0; attempt < 8; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            var before = vfs.snapshot();
            var candidate = before.entries().get(path);
            if ((before.degraded() || candidate == null) && attempt == 0) {
                before = vfs.refresh();
                candidate = before.entries().get(path);
            }
            if (before.degraded()
                    || candidate == null
                    || candidate.kind() != VfsEntryKind.FILE
                    || candidate.size() > origin.limitFor(key.path()))
                throw new IOException("Source unavailable");
            var bytes = vfs.read(path);
            if (bytes.length > origin.limitFor(key.path()))
                throw new IOException("Source exceeds size limit");
            var after = vfs.snapshot();
            var latest = after.entries().get(path);
            if (!after.degraded()
                    && latest != null
                    && latest.id().equals(candidate.id())
                    && latest.revision() == candidate.revision()) return new Loaded(latest, bytes);
        }
        throw new IOException("Source changed during read");
    }

    private static String decode(byte[] bytes) throws IOException {
        try {
            var str =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
            if (str.startsWith("\ufeff")) str = str.substring(1);
            return str.replace("\r\n", "\n").replace('\r', '\n');
        } catch (CharacterCodingException e) {
            throw new IOException("Invalid UTF-8", e);
        }
    }

    private static byte[] encode(String text, byte[] base) {
        var payload = text.getBytes(StandardCharsets.UTF_8);
        if (base.length >= 3
                && base[0] == (byte) 0xef
                && base[1] == (byte) 0xbb
                && base[2] == (byte) 0xbf) {
            var withBom = new byte[payload.length + 3];
            withBom[0] = (byte) 0xef;
            withBom[1] = (byte) 0xbb;
            withBom[2] = (byte) 0xbf;
            System.arraycopy(payload, 0, withBom, 3, payload.length);
            return withBom;
        }
        return payload;
    }

    private static boolean hasCarriageReturn(byte[] bytes) {
        for (var b : bytes) if (b == '\r') return true;
        return false;
    }

    private synchronized boolean dirty() {
        return unbound || recoveryOnly || !text.equals(baseline);
    }

    @Override
    public synchronized DocumentSnapshot snapshot() {
        return new DocumentSnapshot(
                key,
                text,
                revision,
                dirty(),
                origin.readOnly(),
                unavailable,
                conflict,
                external,
                conversion,
                receipt != null || relocationPending,
                closed,
                draftFailure == null ? null : draftFailure.getMessage(),
                baseline);
    }

    private void changed() {
        DocumentSnapshot snapshot;
        List<Consumer<DocumentSnapshot>> copy;
        synchronized (this) {
            if (closed) return;
            snapshot = snapshot();
            copy = List.copyOf(listeners);
        }
        for (var listener : copy) {
            synchronized (this) {
                if (closed || !listeners.contains(listener)) continue;
                try {
                    listener.accept(snapshot);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    @Override
    public boolean replace(long expectedRevision, String value) throws IOException {
        Objects.requireNonNull(value);
        synchronized (this) {
            checkOpen();
            if (revision != expectedRevision) return false;
            if (origin.readOnly()) throw new IllegalStateException("Read-only document");
            value = value.replace("\r\n", "\n").replace('\r', '\n');
            try {
                var encoded =
                        StandardCharsets.UTF_8
                                .newEncoder()
                                .onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT)
                                .encode(java.nio.CharBuffer.wrap(value));
                if (encoded.remaining()
                                + (base.length >= 3
                                                && base[0] == (byte) 0xef
                                                && base[1] == (byte) 0xbb
                                                && base[2] == (byte) 0xbf
                                        ? 3
                                        : 0)
                        > origin.limitFor(key.path()))
                    throw new IOException("Text exceeds size limit");
            } catch (CharacterCodingException failure) {
                throw new IOException("Text contains invalid Unicode", failure);
            }
            if (text.equals(value)) return true;
            stateStamp++;
            text = value;
            revision++;
            queueDraft(
                    value.equals(baseline)
                                    && !conflict
                                    && !recoveryOnly
                                    && !unbound
                                    && receipt == null
                            ? null
                            : new Draft(
                                    value,
                                    base,
                                    pendingBytes,
                                    receipt,
                                    baseFileKey,
                                    pendingCopyDestination));
        }
        changed();
        return true;
    }

    private void queueDraft(Draft draft) {
        queuedDraft = draft;
        draftQueued = true;
        if (!draftWriting) {
            draftWriting = true;
            try {
                draftWorker.execute(this::drainDrafts);
            } catch (java.util.concurrent.RejectedExecutionException failure) {
                // The text revision has already been accepted. Report the failed
                // checkpoint through the document state instead of making callers
                // believe that the edit itself did not happen.
                draftWriting = false;
                draftFailure = new IOException("Draft checkpoint could not be scheduled", failure);
                notifyAll();
            }
        }
    }

    private void drainDrafts() {
        while (true) {
            Draft next;
            synchronized (this) {
                if (!draftQueued) {
                    draftWriting = false;
                    notifyAll();
                    break;
                }
                next = queuedDraft;
                draftQueued = false;
            }
            try {
                if (next == null) drafts.remove(key);
                else drafts.save(key, next);
                synchronized (this) {
                    draftFailure = null;
                }
            } catch (IOException | RuntimeException failure) {
                synchronized (this) {
                    draftFailure =
                            failure instanceof IOException io
                                    ? io
                                    : new IOException("Draft checkpoint failed", failure);
                }
            }
            synchronized (this) {
                notifyAll();
            }
        }
        changed();
    }

    void flushDraft() throws IOException {
        synchronized (this) {
            while (draftWriting) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while saving draft", e);
                }
            }
            if (draftFailure != null)
                throw new IOException("Draft persistence failed", draftFailure);
        }
    }

    @Override
    public SaveResult save(long expectedRevision, boolean allowConversion) throws IOException {
        VfsEntry expected;
        byte[] prior;
        byte[] bytes;
        String captured;
        synchronized (this) {
            checkOpen();
            if (origin.readOnly()) return SaveResult.READ_ONLY;
            if (revision != expectedRevision) return SaveResult.CONFLICT;
            if (receipt != null || publishing) return SaveResult.UNCERTAIN;
            if (conflict) return SaveResult.CONFLICT;
            if (unbound || unavailable) return SaveResult.UNAVAILABLE;
            if (!dirty()) return SaveResult.CLEAN;
            if (conversion && !allowConversion) return SaveResult.CONVERSION_REQUIRED;
            expected = entry;
            prior = base.clone();
            captured = text;
            bytes = encode(captured, base);
            publishing = true;
        }
        try {
            flushDraft();
        } catch (IOException failure) {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            throw failure;
        }
        Publication result;
        byte[] token;
        try {
            token = origin.publisher().prepare(key, expected, prior, bytes);
            synchronized (this) {
                if (closed) {
                    publishing = false;
                    return SaveResult.UNAVAILABLE;
                }
                stateStamp++;
                receipt = token.clone();
                pendingBytes = bytes;
                pendingText = captured;
                queueDraft(
                        new Draft(
                                text,
                                base,
                                pendingBytes,
                                receipt,
                                baseFileKey,
                                pendingCopyDestination));
            }
            flushDraft();
            result =
                    origin.publisher()
                            .publish(
                                    key,
                                    expected,
                                    prior,
                                    bytes,
                                    token,
                                    updated -> {
                                        synchronized (this) {
                                            stateStamp++;
                                            receipt = updated.clone();
                                            queueDraft(
                                                    new Draft(
                                                            text,
                                                            base,
                                                            pendingBytes,
                                                            receipt,
                                                            baseFileKey,
                                                            pendingCopyDestination));
                                        }
                                        flushDraft();
                                    });
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            throw e;
        }
        synchronized (this) {
            publishing = false;
            notifyAll();
            if (closed) return SaveResult.UNAVAILABLE;
        }
        if (result.status() == PublicationStatus.APPLIED) return confirm(bytes, captured);
        if (result.status() == PublicationStatus.CONFLICT
                || result.status() == PublicationStatus.FAILED) {
            synchronized (this) {
                stateStamp++;
                receipt = null;
                pendingBytes = null;
                pendingText = null;
                pendingCopyDestination = null;
                queueDraft(new Draft(text, base, null, null, baseFileKey));
            }
            reconcile();
            if (result.status() == PublicationStatus.CONFLICT) return SaveResult.CONFLICT;
        }
        changed();
        return result.status() == PublicationStatus.UNCERTAIN
                ? SaveResult.UNCERTAIN
                : SaveResult.FAILED;
    }

    private SaveResult confirm(byte[] bytes, String captured) throws IOException {
        Loaded loaded;
        try {
            origin.vfs().refresh();
            loaded = readStable();
        } catch (IOException e) {
            synchronized (this) {
                stateStamp++;
                unavailable = true;
            }
            changed();
            return SaveResult.UNCERTAIN;
        }
        synchronized (this) {
            if (!Arrays.equals(bytes, loaded.bytes())) return SaveResult.UNCERTAIN;
        }
        synchronized (this) {
            if (closed) return SaveResult.UNAVAILABLE;
            entry = loaded.entry();
            stateStamp++;
            recoveryOnly = false;
            baseFileKey = entry.fileKey();
            base = loaded.bytes();
            if (!baseline.equals(captured)) revision++;
            stateStamp++;
            baseline = captured;
            conversion = false;
            unavailable = false;
            conflict = false;
            external = null;
            receipt = null;
            pendingBytes = null;
            pendingText = null;
            queueDraft(
                    text.equals(baseline)
                            ? null
                            : new Draft(
                                    text,
                                    base,
                                    pendingBytes,
                                    receipt,
                                    baseFileKey,
                                    pendingCopyDestination));
        }
        flushDraft();
        changed();
        return SaveResult.SAVED;
    }

    @Override
    public SaveResult saveCopy(
            long expectedRevision, DocumentKey destination, boolean allowConversion)
            throws IOException {
        Objects.requireNonNull(destination);
        byte[] bytes;
        synchronized (this) {
            checkOpen();
            if (origin.readOnly()) return SaveResult.READ_ONLY;
            if (unbound) return SaveResult.UNAVAILABLE;
            if (!key.origin().equals(destination.origin()) || key.path().equals(destination.path()))
                throw new IllegalArgumentException(
                        "Copy destination must be another path in the same origin");
            if (revision != expectedRevision) return SaveResult.CONFLICT;
            if (receipt != null || publishing) return SaveResult.UNCERTAIN;
            if (conversion && !allowConversion) return SaveResult.CONVERSION_REQUIRED;
            bytes = encode(text, base);
            publishing = true;
        }
        try {
            flushDraft();
            var snapshot = origin.vfs().refresh();
            if (snapshot.degraded()) return SaveResult.UNAVAILABLE;
            if (snapshot.entries().containsKey(destination.path())) return SaveResult.CONFLICT;
            byte[] token = origin.publisher().prepareCopy(key, destination, bytes);
            synchronized (this) {
                stateStamp++;
                receipt = token.clone();
                pendingBytes = bytes;
                pendingText = decode(bytes);
                pendingCopyDestination = destination.path();
                queueDraft(
                        new Draft(
                                text,
                                base,
                                pendingBytes,
                                receipt,
                                baseFileKey,
                                pendingCopyDestination));
            }
            flushDraft();
            var result =
                    origin.publisher()
                            .copy(
                                    key,
                                    destination,
                                    bytes,
                                    token,
                                    updated -> {
                                        synchronized (this) {
                                            stateStamp++;
                                            receipt = updated.clone();
                                            queueDraft(
                                                    new Draft(
                                                            text,
                                                            base,
                                                            pendingBytes,
                                                            receipt,
                                                            baseFileKey,
                                                            pendingCopyDestination));
                                        }
                                        flushDraft();
                                    });
            if (result.status() == PublicationStatus.APPLIED)
                return confirmCopy(destination, bytes);
            if (result.status() == PublicationStatus.UNCERTAIN) return SaveResult.UNCERTAIN;
            clearCopyIntent();
            return result.status() == PublicationStatus.CONFLICT
                    ? SaveResult.CONFLICT
                    : SaveResult.FAILED;
        } finally {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            changed();
        }
    }

    /** Starts first publication and retains its durable intent until binding is committed. */
    SaveResult publishFirst(long expectedRevision, DocumentKey destination, boolean allowConversion)
            throws IOException {
        final byte[] bytes;
        synchronized (this) {
            checkOpen();
            if (origin.readOnly()) return SaveResult.READ_ONLY;
            if (!unbound && !key.origin().equals(destination.origin())) return SaveResult.CONFLICT;
            if (conversion && !allowConversion) return SaveResult.CONVERSION_REQUIRED;
            if (revision != expectedRevision) return SaveResult.CONFLICT;
            if (receipt != null || publishing) return SaveResult.UNCERTAIN;
            bytes = encode(text, base);
            publishing = true;
        }
        try {
            var snapshot = origin.vfs().refresh();
            if (snapshot.degraded()) return SaveResult.UNAVAILABLE;
            if (snapshot.entries().containsKey(destination.path())) return SaveResult.CONFLICT;
            if (!unbound) {
                final Loaded observed;
                try {
                    observed = readStable();
                } catch (IOException missingOrChanged) {
                    return SaveResult.CONFLICT;
                }
                synchronized (this) {
                    var reviewedEntry = conflict ? externalEntry : entry;
                    var reviewedBytes = conflict ? externalBytes : base;
                    if (revision != expectedRevision
                            || reviewedEntry == null
                            || reviewedBytes == null
                            || !reviewedEntry.id().equals(observed.entry().id())
                            || reviewedEntry.revision() != observed.entry().revision()
                            || !Arrays.equals(reviewedBytes, observed.bytes()))
                        return SaveResult.CONFLICT;
                }
            }
            // A draft's identity is not a filesystem source; the publisher only uses
            // this synthetic source to scope the exclusive create to the destination origin.
            var source = unbound ? new DocumentKey(destination.origin(), key.path()) : key;
            if (source.equals(destination)) return SaveResult.CONFLICT;
            var token = origin.publisher().prepareCopy(source, destination, bytes);
            synchronized (this) {
                stateStamp++;
                receipt = token.clone();
                pendingBytes = bytes;
                pendingText = decode(bytes);
                pendingCopyDestination = destination.path();
                queueDraft(
                        new Draft(
                                text,
                                base,
                                pendingBytes,
                                receipt,
                                baseFileKey,
                                pendingCopyDestination));
            }
            flushDraft();
            var result =
                    origin.publisher()
                            .copy(
                                    source,
                                    destination,
                                    bytes,
                                    token,
                                    updated -> {
                                        synchronized (this) {
                                            stateStamp++;
                                            receipt = updated.clone();
                                            queueDraft(
                                                    new Draft(
                                                            text,
                                                            base,
                                                            pendingBytes,
                                                            receipt,
                                                            baseFileKey,
                                                            pendingCopyDestination));
                                        }
                                        flushDraft();
                                    });
            if (result.status() == PublicationStatus.APPLIED) {
                synchronized (this) {
                    firstApplied = true;
                }
                return SaveResult.UNCERTAIN;
            }
            // Keep the durable intent even for an unsuccessful result until recovery
            // can retire it together with the corresponding layout transition.
            return SaveResult.UNCERTAIN;
        } finally {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            changed();
        }
    }

    @Override
    public synchronized java.util.Optional<java.nio.file.Path> pendingCopyDestination() {
        return java.util.Optional.ofNullable(pendingCopyDestination);
    }

    SaveResult reconcileBindingCopy(DocumentKey destination) throws IOException {
        final byte[] token;
        final DocumentKey source;
        synchronized (this) {
            checkOpen();
            if (receipt == null
                    || pendingCopyDestination == null
                    || !pendingCopyDestination.equals(destination.path()))
                return SaveResult.CONFLICT;
            if (firstApplied) return SaveResult.SAVED;
            if (publishing) return SaveResult.UNCERTAIN;
            token = receipt.clone();
            source = unbound ? new DocumentKey(destination.origin(), key.path()) : key;
            publishing = true;
        }
        try {
            var result = origin.publisher().reconcileCopy(source, destination, token);
            if (result.status() != PublicationStatus.APPLIED) return SaveResult.UNCERTAIN;
            synchronized (this) {
                firstApplied = true;
            }
            return SaveResult.SAVED;
        } finally {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            changed();
        }
    }

    /** Verifies the published bytes and commits the recovery identity with its layout. */
    synchronized boolean finishFirst(
            DocumentKey destination, long expectedRevision, long layoutRevision, byte[] layout)
            throws IOException {
        checkOpen();
        if (revision != expectedRevision
                || !firstApplied
                || publishing
                || receipt == null
                || pendingCopyDestination == null
                || !pendingCopyDestination.equals(destination.path())
                || !(drafts instanceof TransactionalDraftStore transactional)) return false;
        var source = unbound ? new DocumentKey(destination.origin(), key.path()) : key;
        var verified = origin.publisher().verifiedCopyIdentity(source, destination, receipt);
        if (verified.isEmpty()) return false;
        var loaded = readStable(destination.path());
        if (!Arrays.equals(loaded.bytes(), pendingBytes)
                || !verified.orElseThrow().equals(loaded.entry().fileKey())) return false;
        flushDraft();
        transactional.move(key, destination, layoutRevision, layout);
        var completedReceipt = receipt.clone();
        stateStamp++;
        key = destination;
        entry = loaded.entry();
        baseFileKey = entry.fileKey();
        base = loaded.bytes();
        baseline = pendingText;
        unbound = false;
        firstApplied = false;
        unavailable = false;
        receipt = null;
        pendingBytes = null;
        pendingText = null;
        pendingCopyDestination = null;
        queueDraft(text.equals(baseline) ? null : new Draft(text, base, null, null, baseFileKey));
        origin.publisher().forgetCopy(source, destination, completedReceipt);
        return true;
    }

    private SaveResult confirmCopy(DocumentKey destination, byte[] bytes) throws IOException {
        try {
            origin.vfs().refresh();
            var loaded = readStable(destination.path());
            if (!Arrays.equals(bytes, loaded.bytes())) return SaveResult.UNCERTAIN;
        } catch (IOException failure) {
            return SaveResult.UNCERTAIN;
        }
        byte[] completed;
        synchronized (this) {
            completed = receipt == null ? null : receipt.clone();
        }
        clearCopyIntent();
        if (completed != null) origin.publisher().forgetCopy(key, destination, completed);
        return SaveResult.SAVED;
    }

    private void clearCopyIntent() throws IOException {
        synchronized (this) {
            stateStamp++;
            receipt = null;
            pendingBytes = null;
            pendingText = null;
            pendingCopyDestination = null;
            queueDraft(new Draft(text, base, null, null, baseFileKey));
        }
        flushDraft();
    }

    @Override
    public SaveResult reconcilePublication() throws IOException {
        byte[] token;
        byte[] bytes;
        String captured;
        java.nio.file.Path copy;
        synchronized (this) {
            checkOpen();
            if (receipt == null) return SaveResult.CLEAN;
            if (unbound) return SaveResult.UNCERTAIN;
            if (publishing) return SaveResult.UNCERTAIN;
            publishing = true;
            token = receipt;
            bytes = pendingBytes;
            captured = pendingText;
            copy = pendingCopyDestination;
        }
        try {
            var result =
                    copy == null
                            ? origin.publisher().reconcile(key, token)
                            : origin.publisher()
                                    .reconcileCopy(key, new DocumentKey(key.origin(), copy), token);
            if (result.status() == PublicationStatus.APPLIED)
                return copy == null
                        ? confirm(bytes, captured)
                        : confirmCopy(new DocumentKey(key.origin(), copy), bytes);
            if (result.status() == PublicationStatus.UNCERTAIN) return SaveResult.UNCERTAIN;
            synchronized (this) {
                stateStamp++;
                receipt = null;
                pendingBytes = null;
                pendingText = null;
                pendingCopyDestination = null;
                queueDraft(new Draft(text, base, null, null, baseFileKey));
            }
            flushDraft();
            return result.status() == PublicationStatus.CONFLICT
                    ? SaveResult.CONFLICT
                    : SaveResult.FAILED;
        } finally {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
            changed();
        }
    }

    void reconcile() {
        synchronized (this) {
            if (unbound || relocationPending || closed || closing || publishing || receipt != null)
                return;
        }
        Loaded loaded;
        try {
            loaded = readStable();
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                if (relocationPending || closed || closing || publishing || receipt != null) return;
            }
            try {
                var snapshot = origin.vfs().snapshot();
                if (!origin.readOnly()
                        && !snapshot.degraded()
                        && !snapshot.entries().containsKey(key.path())
                        && entry != null) {
                    var matches =
                            snapshot.entries().values().stream()
                                    .filter(candidate -> candidate.id().equals(entry.id()))
                                    .toList();
                    if (matches.size() == 1) {
                        if (onMove.test(this, matches.get(0).path())) {
                            reconcile();
                            return;
                        }
                        synchronized (this) {
                            stateStamp++;
                            unavailable = true;
                        }
                        changed();
                        return;
                    }
                    synchronized (this) {
                        if (relocationPending || closed || closing || publishing || receipt != null)
                            return;
                    }
                    close(true);
                    return;
                }
            } catch (RuntimeException ignored) {
            }
            synchronized (this) {
                if (closed || relocationPending || closing || publishing || receipt != null) return;
                stateStamp++;
                unavailable = true;
            }
            changed();
            return;
        }
        String incoming;
        try {
            incoming = decode(loaded.bytes());
        } catch (IOException e) {
            synchronized (this) {
                if (closed) return;
                stateStamp++;
                unavailable = true;
            }
            changed();
            return;
        }
        synchronized (this) {
            if (closed || closing || publishing || receipt != null || relocationPending) return;
            boolean recovered = unavailable;
            if (recovered) stateStamp++;
            unavailable = false;
            if (entry == null) {
                entry = loaded.entry();
                stateStamp++;
                recoveryOnly = false;
                // A missing binding cannot be proven continuous using a reusable file key.
                conflict = true;
                external = incoming;
                externalEntry = entry;
                externalBytes = loaded.bytes();
                revision++;
                changed();
                return;
            }
            if (!conflict
                    && Arrays.equals(base, loaded.bytes())
                    && entry.id().equals(loaded.entry().id())) {
                entry = loaded.entry();
                if (recovered) changed();
                return;
            }
            if (dirty() || conflict) {
                stateStamp++;
                if (!conflict
                        || externalEntry == null
                        || !externalEntry.id().equals(loaded.entry().id())
                        || externalEntry.revision() != loaded.entry().revision()
                        || !Arrays.equals(externalBytes, loaded.bytes())) revision++;
                stateStamp++;
                conflict = true;
                external = incoming;
                externalEntry = loaded.entry();
                externalBytes = loaded.bytes();
            } else {
                entry = loaded.entry();
                baseFileKey = entry.fileKey();
                base = loaded.bytes();
                stateStamp++;
                baseline = incoming;
                conversion = hasCarriageReturn(base);
                conflict = false;
                external = null;
                if (!text.equals(incoming)) {
                    stateStamp++;
                    text = incoming;
                    revision++;
                }
            }
        }
        changed();
    }

    @Override
    public boolean resolve(long expectedRevision, ConflictResolution action) throws IOException {
        Objects.requireNonNull(action);
        origin.vfs().refresh();
        Loaded latest = readStable();
        synchronized (this) {
            checkOpen();
            if (receipt != null
                    || publishing
                    || revision != expectedRevision
                    || !conflict
                    || externalEntry == null
                    || !latest.entry().id().equals(externalEntry.id())
                    || latest.entry().revision() != externalEntry.revision()
                    || !Arrays.equals(latest.bytes(), externalBytes)) return false;
            entry = latest.entry();
            baseFileKey = entry.fileKey();
            base = latest.bytes();
            stateStamp++;
            baseline = external;
            conversion = hasCarriageReturn(base);
            conflict = false;
            external = null;
            if (action == ConflictResolution.LOAD_EXTERNAL) text = baseline;
            stateStamp++;
            revision++;
            queueDraft(
                    text.equals(baseline)
                            ? null
                            : new Draft(
                                    text,
                                    base,
                                    pendingBytes,
                                    receipt,
                                    baseFileKey,
                                    pendingCopyDestination));
        }
        if (action == ConflictResolution.LOAD_EXTERNAL) flushDraft();
        changed();
        return true;
    }

    @Override
    public void discard() throws IOException {
        long expected;
        synchronized (this) {
            checkOpen();
            if (receipt != null || publishing)
                throw new IOException("Publication requires reconciliation");
            if (!conflict) {
                stateStamp++;
                text = baseline;
                revision++;
                queueDraft(null);
                expected = -1;
            } else expected = revision;
        }
        if (expected >= 0 && !resolve(expected, ConflictResolution.LOAD_EXTERNAL))
            throw new IOException("External source changed while discarding");
        if (expected < 0) {
            flushDraft();
            changed();
        }
    }

    @Override
    public synchronized DocumentObservation observeWithSnapshot(
            Consumer<DocumentSnapshot> listener) {
        return new DocumentObservation(snapshot(), observe(listener));
    }

    @Override
    public synchronized DocumentSubscription observe(Consumer<DocumentSnapshot> listener) {
        checkOpen();
        listeners.add(Objects.requireNonNull(listener));
        return () -> {
            synchronized (this) {
                listeners.remove(listener);
            }
        };
    }

    synchronized void ensureRecoveryDraft() {
        if (unbound && !closed && !closing)
            queueDraft(
                    new Draft(
                            text,
                            base,
                            pendingBytes,
                            receipt,
                            baseFileKey,
                            pendingCopyDestination));
    }

    synchronized boolean checkpointReady(long expectedRevision, boolean allowRelocation) {
        return !closed
                && !closing
                && !publishing
                && (allowRelocation || !relocationPending)
                && revision == expectedRevision
                && !draftWriting
                && draftFailure == null;
    }

    synchronized boolean reconciliationBlocked() {
        return publishing || receipt != null || (closing && !closed) || relocationPending;
    }

    boolean belongsTo(DocumentOrigin candidate) {
        return origin == candidate;
    }

    void beginRelocation() {
        synchronized (this) {
            checkOpen();
            stateStamp++;
            relocationPending = true;
        }
        changed();
    }

    @Override
    public synchronized boolean editingBlocked() {
        return relocationPending;
    }

    void cancelRelocation() {
        synchronized (this) {
            stateStamp++;
            relocationPending = false;
        }
        changed();
    }

    synchronized boolean relocationPending() {
        return relocationPending;
    }

    synchronized boolean matchesRenameBaseline(byte[] expectedBytes, String expectedFileKey) {
        return !closed
                && !closing
                && !unavailable
                && !conflict
                && receipt == null
                && draftFailure == null
                && java.util.Arrays.equals(base, expectedBytes)
                && java.util.Objects.equals(baseFileKey, expectedFileKey);
    }

    synchronized ResourceDocumentAdoption prepareResourceAdoption(
            long expectedRevision,
            String expectedDiskText,
            String editorText,
            String expectedFileKey)
            throws IOException {
        if (closed
                || closing
                || !relocationPending
                || revision != expectedRevision
                || receipt != null)
            throw new IOException("Document changed during resource publication");
        origin.vfs().refresh();
        var loaded = readStable();
        var baseline = decode(loaded.bytes());
        if (!baseline.equals(expectedDiskText)
                || !java.util.Objects.equals(expectedFileKey, loaded.entry().fileKey()))
            throw new IOException("Published source differs from preview");
        return new ResourceDocumentAdoption(
                key, revision, editorText, baseline, loaded.entry(), loaded.bytes());
    }

    synchronized void applyResourceAdoption(ResourceDocumentAdoption adoption) throws IOException {
        if (closed
                || closing
                || !relocationPending
                || !key.equals(adoption.key())
                || revision != adoption.revision())
            throw new IOException("Document changed before resource adoption");
        entry = adoption.entry();
        baseFileKey = entry.fileKey();
        base = adoption.bytes();
        stateStamp++;
        baseline = adoption.baselineText();
        text = adoption.editorText();
        conversion = hasCarriageReturn(base);
        unavailable = false;
        conflict = false;
        external = null;
        externalEntry = null;
        externalBytes = null;
        revision++;
    }

    synchronized boolean adoptRelocation(DocumentKey destination, String expectedFileKey)
            throws IOException {
        if (!relocationPending || closed || closing) return false;
        origin.vfs().refresh();
        var loaded = readStable(destination.path());
        if (!Arrays.equals(base, loaded.bytes())
                || !java.util.Objects.equals(expectedFileKey, loaded.entry().fileKey()))
            return false;
        stateStamp++;
        key = destination;
        entry = loaded.entry();
        baseFileKey = entry.fileKey();
        unavailable = false;
        return true;
    }

    synchronized DocumentKey key() {
        return key;
    }

    void relocate(DocumentKey destination) throws IOException {
        DocumentKey old;
        synchronized (this) {
            checkOpen();
            if (publishing || receipt != null) throw new IOException("Pending publication");
            closing = true;
            old = key;
        }
        try {
            flushDraft();
            synchronized (this) {
                if (dirty() || conflict)
                    drafts.save(destination, new Draft(text, base, null, null, baseFileKey));
                drafts.remove(old);
                stateStamp++;
                key = destination;
            }
        } finally {
            synchronized (this) {
                closing = false;
                notifyAll();
            }
        }
        changed();
    }

    private void checkOpen() {
        if (closed || closing) throw new IllegalStateException("Document closed");
        if (relocationPending)
            throw new IllegalStateException("Document relocation requires reconciliation");
    }

    @Override
    public void close() {
        close(false);
    }

    private void close(boolean observation) {
        synchronized (this) {
            if (observation && relocationPending) return;
            while (closing && !closed) {
                try {
                    wait();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while closing document", failure);
                }
            }
            if (closed) return;
            closing = true;
            while (publishing) {
                try {
                    wait();
                } catch (InterruptedException failure) {
                    closing = false;
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while closing document", failure);
                }
            }
        }
        try {
            flushDraft();
        } catch (IOException failure) {
            synchronized (this) {
                closing = false;
                notifyAll();
            }
            throw new java.io.UncheckedIOException(failure);
        }
        synchronized (this) {
            stateStamp++;
            closed = true;
            var finalSnapshot = snapshot();
            for (var listener : List.copyOf(listeners)) {
                try {
                    listener.accept(finalSnapshot);
                } catch (RuntimeException ignored) {
                }
            }
            listeners.clear();
            notifyAll();
        }
        draftWorker.shutdown();
        try {
            if (!unbound) origin.release().accept(key.path());
        } finally {
            onClose.accept(this);
        }
    }
}
