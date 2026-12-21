package p.studio.core.session;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.studio.document.api.PublicationStatus;
import p.vfs.api.VfsEntry;
import p.vfs.impl.LocalVfs;

/**
 * Transitional guarded publication bridge. Remove when the document publisher uses a durable VFS
 * protocol; restart reconciliation remains unavailable until file identities and directory chains
 * have a portable durable representation.
 */
final class ProjectDocumentPublisher implements DocumentPublisher {
    private final LocalVfs vfs;
    private final ProjectSourceFileReader files;
    private final String language;
    private final Map<String, ProjectDocumentPending> pending = new ConcurrentHashMap<>();
    private final Map<String, ProjectDocumentCopyPending> copies = new ConcurrentHashMap<>();

    ProjectDocumentPublisher(LocalVfs vfs, ProjectSourceFileReader files, String language) {
        this.vfs = vfs;
        this.files = files;
        this.language = language;
    }

    @Override
    public byte[] prepare(DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes) {
        return UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    @Override
    public Publication publish(
            DocumentKey key,
            VfsEntry expected,
            byte[] base,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var baseline = files.observeForEdit(key.path().toString(), language, () -> false);
        if (!baseline.snapshot().format().sha256().equals(hash(base)))
            return new Publication(PublicationStatus.CONFLICT);
        var snapshot = vfs.refresh();
        var current = snapshot.entries().get(key.path());
        if (snapshot.degraded()
                || current == null
                || !current.id().equals(expected.id())
                || current.revision() != expected.revision())
            return new Publication(PublicationStatus.CONFLICT);
        try {
            var result =
                    vfs.writeGuarded(
                            key.path(),
                            expected.revision(),
                            bytes,
                            content -> {
                                var written =
                                        files.writeBytes(
                                                baseline,
                                                content,
                                                publication -> {
                                                    pending.put(
                                                            token,
                                                            new ProjectDocumentPending(
                                                                    key, baseline, publication));
                                                    journal.record(receipt);
                                                },
                                                () -> false);
                                return String.valueOf(written.fileKey());
                            });
            return switch (result.status()) {
                case APPLIED -> {
                    pending.remove(token);
                    yield new Publication(PublicationStatus.APPLIED);
                }
                case UNCERTAIN -> new Publication(PublicationStatus.UNCERTAIN);
                case CONFLICT, NOT_FOUND, ALREADY_EXISTS ->
                        new Publication(PublicationStatus.CONFLICT);
                default -> new Publication(PublicationStatus.FAILED);
            };
        } catch (IOException | RuntimeException failure) {
            if (pending.containsKey(token)) return new Publication(PublicationStatus.UNCERTAIN);
            if (failure instanceof IOException error) throw error;
            throw failure;
        }
    }

    @Override
    public Publication reconcile(DocumentKey key, byte[] receipt) {
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var candidate = pending.get(token);
        if (candidate == null || !candidate.key().equals(key))
            return new Publication(PublicationStatus.UNCERTAIN);
        try {
            files.reconcileWrittenDurably(
                    candidate.baseline(), candidate.publication(), () -> false);
            var refreshed = vfs.refresh();
            if (refreshed.degraded() || !refreshed.entries().containsKey(key.path()))
                return new Publication(PublicationStatus.UNCERTAIN);
            pending.remove(token, candidate);
            return new Publication(PublicationStatus.APPLIED);
        } catch (IOException | RuntimeException failure) {
            return new Publication(PublicationStatus.UNCERTAIN);
        }
    }

    @Override
    public byte[] prepareCopy(DocumentKey source, DocumentKey destination, byte[] bytes) {
        return prepare(source, null, null, bytes);
    }

    @Override
    public Publication copy(
            DocumentKey source,
            DocumentKey destination,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        if (!source.origin().equals(destination.origin()) || source.equals(destination))
            return new Publication(PublicationStatus.CONFLICT);
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var vacant = files.prepareDestination(destination.path().toString(), () -> false);
        boolean bom =
                bytes.length >= 3
                        && bytes[0] == (byte) 0xef
                        && bytes[1] == (byte) 0xbb
                        && bytes[2] == (byte) 0xbf;
        var payload = java.nio.ByteBuffer.wrap(bytes, bom ? 3 : 0, bytes.length - (bom ? 3 : 0));
        var text =
                java.nio.charset.StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(payload)
                        .toString();
        var format =
                new p.studio.api.project.ProjectSourceReader.Format(
                        bom,
                        p.studio.api.project.ProjectSourceReader.LineEndings.LF,
                        text.endsWith("\n"),
                        "",
                        0);
        try {
            var result =
                    vfs.createGuarded(
                            destination.path(),
                            bytes,
                            content -> {
                                var written =
                                        files.copy(
                                                vacant,
                                                text,
                                                format,
                                                publication -> {
                                                    copies.put(
                                                            token,
                                                            new ProjectDocumentCopyPending(
                                                                    source,
                                                                    destination,
                                                                    publication));
                                                    journal.record(receipt);
                                                },
                                                () -> false);
                                return String.valueOf(written.fileKey());
                            });
            return switch (result.status()) {
                case APPLIED -> new Publication(PublicationStatus.APPLIED);
                case UNCERTAIN -> new Publication(PublicationStatus.UNCERTAIN);
                case CONFLICT, NOT_FOUND, ALREADY_EXISTS ->
                        new Publication(PublicationStatus.CONFLICT);
                default -> new Publication(PublicationStatus.FAILED);
            };
        } catch (IOException | RuntimeException failure) {
            if (copies.containsKey(token)) return new Publication(PublicationStatus.UNCERTAIN);
            if (failure instanceof IOException error) throw error;
            throw failure;
        }
    }

    @Override
    public java.util.Optional<String> verifiedCopyIdentity(
            DocumentKey source, DocumentKey destination, byte[] receipt) {
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var candidate = copies.get(token);
        if (candidate == null
                || !candidate.source().equals(source)
                || !candidate.destination().equals(destination)) return java.util.Optional.empty();
        try {
            files.reconcileCreated(
                    destination.path().toString(), language, candidate.publication(), () -> false);
            var snapshot = vfs.refresh();
            var entry = snapshot.entries().get(destination.path());
            var identity = String.valueOf(candidate.publication().fileKey());
            return !snapshot.degraded() && entry != null && identity.equals(entry.fileKey())
                    ? java.util.Optional.of(identity)
                    : java.util.Optional.empty();
        } catch (IOException | RuntimeException failure) {
            return java.util.Optional.empty();
        }
    }

    @Override
    public void forgetCopy(DocumentKey source, DocumentKey destination, byte[] receipt) {
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var candidate = copies.get(token);
        if (candidate != null
                && candidate.source().equals(source)
                && candidate.destination().equals(destination)) copies.remove(token, candidate);
    }

    @Override
    public Publication reconcileCopy(DocumentKey source, DocumentKey destination, byte[] receipt) {
        var token = new String(receipt, java.nio.charset.StandardCharsets.US_ASCII);
        var candidate = copies.get(token);
        if (candidate == null
                || !candidate.source().equals(source)
                || !candidate.destination().equals(destination))
            return new Publication(PublicationStatus.UNCERTAIN);
        try {
            files.reconcileCreated(
                    destination.path().toString(), language, candidate.publication(), () -> false);
            var refreshed = vfs.refresh();
            if (refreshed.degraded() || !refreshed.entries().containsKey(destination.path()))
                return new Publication(PublicationStatus.UNCERTAIN);
            return new Publication(PublicationStatus.APPLIED);
        } catch (IOException | RuntimeException failure) {
            return new Publication(PublicationStatus.UNCERTAIN);
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
