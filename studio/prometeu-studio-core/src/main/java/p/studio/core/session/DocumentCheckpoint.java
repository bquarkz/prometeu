package p.studio.core.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader.Format;
import p.studio.api.project.ProjectSourceReader.LineEndings;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocumentRecovery.Tab;
import p.studio.core.project.ProjectSourceFileReader.LocalSource;
import p.studio.core.project.ProjectSourceFileReader.Publication;

record DocumentCheckpoint(
        long generation,
        Layout layout,
        Map<String, DocumentCheckpoint.Draft> drafts,
        Map<String, String> cleanHashes) {
    private static final int MAGIC = 0x5044524a;
    private static final int VERSION = 2;
    private static final int CHECKSUM_BYTES = 32;
    static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final int MAX_TABS = 1024;
    private static final int MAX_TEXT = 8 * 1024 * 1024;
    private static final int MAX_FIELD = 16384;
    private static final int MAX_DIRECTORIES = 256;

    record Identity(String fileKey, List<String> directories, String sha256) {
        static Identity of(LocalSource source) {
            return of(
                    new Publication(
                            source.fileKey(),
                            source.snapshot().format().sha256(),
                            source.directoryKeys()));
        }

        static Identity of(Publication publication) {
            return new Identity(
                    publication.fileKey().toString(),
                    publication.directoryKeys().stream().map(Object::toString).toList(),
                    publication.sha256());
        }
    }

    record Origin(
            String path,
            String sourceId,
            String language,
            Format format,
            Identity identity,
            String baseText) {}

    enum PendingKind {
        IN_PLACE,
        FIRST_COPY,
        BOUND_COPY,
        MOVE
    }

    record Pending(
            String path,
            String sourceId,
            Identity identity,
            String text,
            int revision,
            PendingKind kind,
            boolean published) {
        Pending(String path, String sourceId, Identity identity, String text, int revision) {
            this(path, sourceId, identity, text, revision, PendingKind.IN_PLACE, true);
        }

        boolean relocates() {
            return kind == PendingKind.BOUND_COPY || kind == PendingKind.MOVE;
        }
    }

    record Draft(String text, int revision, Origin origin, Pending publication, boolean detached) {}

    DocumentCheckpoint {
        drafts = Map.copyOf(drafts);
        cleanHashes = Map.copyOf(cleanHashes);
    }

    static void validate(Layout layout, Map<String, Draft> drafts, Map<String, String> cleanHashes)
            throws IOException {
        if (layout.tabs().size() > MAX_TABS) throw bad();
        final var ids = new HashSet<String>();
        final var sources = new HashSet<CodeDocumentRef>();
        for (final var tab : layout.tabs()) {
            final var source = tab.source();
            if (!ids.add(tab.id())
                    || source != null && !sources.add(source)
                    || source == null && !drafts.containsKey(tab.id())
                    || tab.revision() == Integer.MAX_VALUE) throw bad();
            final var draft = drafts.get(tab.id());
            final var hash = cleanHashes.get(tab.id());
            if (draft != null) {
                validateDraft(tab, draft);
                if (hash != null) throw bad();
            } else if (hash != null
                    && (!hash.matches("[a-f0-9]{64}")
                            || source == null
                            || source.kind() == CodeDocumentRef.Kind.INSTALLED)) {
                throw bad();
            }
        }
        if (!ids.containsAll(drafts.keySet())
                || !ids.containsAll(cleanHashes.keySet())
                || layout.activeId() != null && !ids.contains(layout.activeId())) throw bad();
    }

    private static void validateDraft(Tab tab, Draft draft) throws IOException {
        final var source = tab.source();
        final var origin = draft.origin();
        final var pending = draft.publication();
        if (tab.revision() != draft.revision()
                || draft.revision() <= 0
                || tab.caret() > draft.text().length()
                || tab.anchor() > draft.text().length()
                || draft.text().indexOf('\r') >= 0
                || draft.detached() && (origin == null || source != null)
                || !draft.detached() && (origin == null) != (source == null)
                || source != null && source.kind() == CodeDocumentRef.Kind.INSTALLED) throw bad();
        if (origin != null
                && (origin.baseText().indexOf('\r') >= 0
                        || !safeRelativePath(origin.path())
                        || source != null
                                && source.kind() == CodeDocumentRef.Kind.FILE
                                && !source.value().equals(origin.path()))) throw bad();
        if (pending != null
                && (pending.revision() <= 0
                        || pending.revision() > draft.revision()
                        || pending.text().indexOf('\r') >= 0
                        || !safeRelativePath(pending.path())
                        || pending.relocates()
                                && (origin == null
                                        || origin.path().equals(pending.path())
                                        || origin.sourceId().equals(pending.sourceId()))
                        || !pending.relocates()
                                && !draft.detached()
                                && origin != null
                                && (!origin.path().equals(pending.path())
                                        || !origin.sourceId().equals(pending.sourceId())))) {
            throw bad();
        }
    }

    private static boolean safeRelativePath(String path) {
        for (final var component : path.split("/", -1)) {
            if (component.isEmpty()
                    || component.equals(".")
                    || component.equals("..")
                    || component.indexOf(0) >= 0) return false;
        }
        return true;
    }

    byte[] encode(String projectIdentity) throws IOException {
        validate(layout, drafts, cleanHashes);
        if (generation <= 0) throw bad();
        final var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new BoundedOutput(bytes))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeLong(generation);
            writeString(out, projectIdentity, MAX_FIELD);
            writeNullable(out, layout.activeId());
            out.writeInt(layout.tabs().size());
            for (final var tab : layout.tabs()) {
                writeString(out, tab.id(), MAX_FIELD);
                writeNullable(out, tab.source() == null ? null : tab.source().kind().name());
                if (tab.source() != null) writeString(out, tab.source().value(), MAX_FIELD);
                out.writeInt(tab.revision());
                out.writeBoolean(tab.pinned());
                out.writeInt(tab.caret());
                out.writeInt(tab.anchor());
                out.writeDouble(tab.scrollX());
                out.writeDouble(tab.scrollY());
                final var draft = drafts.get(tab.id());
                out.writeBoolean(draft != null);
                if (draft != null) writeDraft(out, draft);
                writeNullable(out, cleanHashes.get(tab.id()));
            }
        }
        final byte[] body = bytes.toByteArray();
        bytes.write(digest(body, body.length));
        return bytes.toByteArray();
    }

    static DocumentCheckpoint decode(byte[] bytes, String projectIdentity) throws IOException {
        if (bytes.length <= CHECKSUM_BYTES || bytes.length > MAX_BYTES) throw bad();
        final int size = bytes.length - CHECKSUM_BYTES;
        final var checksum = Arrays.copyOfRange(bytes, size, bytes.length);
        if (!MessageDigest.isEqual(checksum, digest(bytes, size))) throw bad();
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, size))) {
            if (in.readInt() != MAGIC) throw bad();
            final int version = in.readInt();
            if (version < 1 || version > VERSION) throw bad();
            final long generation = in.readLong();
            if (generation <= 0
                    || generation == Long.MAX_VALUE
                    || !projectIdentity.equals(readString(in, MAX_FIELD))) throw bad();
            final var active = readNullable(in);
            final int count = in.readInt();
            if (count < 0 || count > MAX_TABS) throw bad();
            final var tabs = new ArrayList<Tab>();
            final var drafts = new LinkedHashMap<String, Draft>();
            final var cleanHashes = new LinkedHashMap<String, String>();
            for (int i = 0; i < count; i++) {
                final var id = readString(in, MAX_FIELD);
                final var kind = readNullable(in);
                final var source =
                        kind == null
                                ? null
                                : new CodeDocumentRef(
                                        CodeDocumentRef.Kind.valueOf(kind),
                                        readString(in, MAX_FIELD));
                final var tab =
                        new Tab(
                                id,
                                source,
                                in.readInt(),
                                in.readBoolean(),
                                in.readInt(),
                                in.readInt(),
                                in.readDouble(),
                                in.readDouble());
                tabs.add(tab);
                if (in.readBoolean()) drafts.put(id, readDraft(in, version));
                final var hash = readNullable(in);
                if (hash != null) cleanHashes.put(id, hash);
            }
            final var layout = new Layout(tabs, active);
            if (in.available() != 0) throw bad();
            validate(layout, drafts, cleanHashes);
            return new DocumentCheckpoint(generation, layout, drafts, cleanHashes);
        } catch (IllegalArgumentException invalid) {
            throw bad();
        }
    }

    private static void writeDraft(DataOutputStream out, Draft draft) throws IOException {
        writeString(out, draft.text(), MAX_TEXT);
        out.writeInt(draft.revision());
        out.writeBoolean(draft.detached());
        out.writeBoolean(draft.origin() != null);
        if (draft.origin() != null) {
            final var origin = draft.origin();
            writeString(out, origin.path(), MAX_FIELD);
            writeString(out, origin.sourceId(), MAX_FIELD);
            writeString(out, origin.language(), MAX_FIELD);
            out.writeBoolean(origin.format().utf8Bom());
            writeString(out, origin.format().lineEndings().name(), MAX_FIELD);
            out.writeBoolean(origin.format().finalTerminator());
            out.writeInt(origin.format().byteCount());
            writeIdentity(out, origin.identity());
            writeString(out, origin.baseText(), MAX_TEXT);
        }
        out.writeBoolean(draft.publication() != null);
        if (draft.publication() != null) {
            final var pending = draft.publication();
            writeString(out, pending.path(), MAX_FIELD);
            writeString(out, pending.sourceId(), MAX_FIELD);
            writeIdentity(out, pending.identity());
            writeString(out, pending.text(), MAX_TEXT);
            out.writeInt(pending.revision());
            writeString(out, pending.kind().name(), MAX_FIELD);
            out.writeBoolean(pending.published());
        }
    }

    private static Draft readDraft(DataInputStream in, int version) throws IOException {
        final var text = readString(in, MAX_TEXT);
        final var revision = in.readInt();
        final var detached = in.readBoolean();
        Origin origin = null;
        if (in.readBoolean()) {
            final var path = readString(in, MAX_FIELD);
            final var sourceId = readString(in, MAX_FIELD);
            final var language = readString(in, MAX_FIELD);
            final var bom = in.readBoolean();
            final var endings = LineEndings.valueOf(readString(in, MAX_FIELD));
            final var terminated = in.readBoolean();
            final var length = in.readInt();
            final var identity = readIdentity(in);
            if (length < 0) throw bad();
            origin =
                    new Origin(
                            path,
                            sourceId,
                            language,
                            new Format(bom, endings, terminated, identity.sha256(), length),
                            identity,
                            readString(in, MAX_TEXT));
        }
        Pending pending = null;
        if (in.readBoolean()) {
            final var path = readString(in, MAX_FIELD);
            final var sourceId = readString(in, MAX_FIELD);
            final var identity = readIdentity(in);
            final var saved = readString(in, MAX_TEXT);
            final var savedRevision = in.readInt();
            pending =
                    version == 1
                            ? new Pending(path, sourceId, identity, saved, savedRevision)
                            : new Pending(
                                    path,
                                    sourceId,
                                    identity,
                                    saved,
                                    savedRevision,
                                    PendingKind.valueOf(readString(in, MAX_FIELD)),
                                    in.readBoolean());
        }
        return new Draft(text, revision, origin, pending, detached);
    }

    private static void writeIdentity(DataOutputStream out, Identity identity) throws IOException {
        writeString(out, identity.fileKey(), MAX_FIELD);
        writeString(out, identity.sha256(), MAX_FIELD);
        if (identity.directories().size() > MAX_DIRECTORIES) throw bad();
        out.writeInt(identity.directories().size());
        for (final var directory : identity.directories()) writeString(out, directory, MAX_FIELD);
    }

    private static Identity readIdentity(DataInputStream in) throws IOException {
        final var key = readString(in, MAX_FIELD);
        final var digest = readString(in, MAX_FIELD);
        final var count = in.readInt();
        if (count < 0 || count > MAX_DIRECTORIES || !digest.matches("[a-f0-9]{64}")) throw bad();
        final var directories = new ArrayList<String>();
        for (int i = 0; i < count; i++) directories.add(readString(in, MAX_FIELD));
        return new Identity(key, List.copyOf(directories), digest);
    }

    private static void writeNullable(DataOutputStream out, String value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) writeString(out, value, MAX_FIELD);
    }

    private static String readNullable(DataInputStream in) throws IOException {
        return in.readBoolean() ? readString(in, MAX_FIELD) : null;
    }

    // Preserve Java editor coordinates and even a draft with an unpaired UTF-16 surrogate.
    private static void writeString(DataOutputStream out, String value, int limit)
            throws IOException {
        if (value.length() > limit) throw bad();
        out.writeInt(value.length());
        out.writeChars(value);
    }

    private static String readString(DataInputStream in, int limit) throws IOException {
        final var length = in.readInt();
        if (length < 0 || length > limit || length > in.available() / Character.BYTES) throw bad();
        final var value = new char[length];
        for (int i = 0; i < length; i++) value[i] = in.readChar();
        return new String(value);
    }

    private static byte[] digest(byte[] bytes, int size) {
        try {
            final var digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, size);
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static IOException bad() {
        return new IOException("Invalid document recovery checkpoint");
    }

    private static final class BoundedOutput extends OutputStream {
        private final ByteArrayOutputStream bytes;

        BoundedOutput(ByteArrayOutputStream bytes) {
            this.bytes = bytes;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            bytes.write(value);
        }

        @Override
        public void write(byte[] values, int start, int count) throws IOException {
            Objects.checkFromIndexSize(start, count, values.length);
            reserve(count);
            bytes.write(values, start, count);
        }

        private void reserve(int count) throws IOException {
            if (count > MAX_BYTES - CHECKSUM_BYTES - bytes.size()) throw bad();
        }
    }
}
