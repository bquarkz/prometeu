package p.studio.core.session;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocumentRecovery.Tab;
import p.studio.document.api.DocumentKey;

final class RecoveryLayoutCodec {
    private static final int MAGIC = 0x4c524d31;

    private RecoveryLayoutCodec() {}

    static DocumentKey recoveryKey(Tab tab) throws IOException {
        if (tab.source() == null) return detachedKey(tab.id());
        if (tab.source().kind() != CodeDocumentRef.Kind.FILE)
            throw new IOException("Unsupported recovery source");
        return new DocumentKey("project", Path.of(tab.source().value()));
    }

    /** Stable key for source-less legacy tabs. The tab id is presentation data, not authority. */
    static DocumentKey detachedKey(String tabId) {
        try {
            var uuid = UUID.fromString(tabId);
            if (uuid.toString().equals(tabId)) return new DocumentKey("draft", Path.of(tabId));
        } catch (IllegalArgumentException ignored) {
            // Legacy ids need a stable synthetic key.
        }
        return new DocumentKey(
                "draft",
                Path.of(
                        UUID.nameUUIDFromBytes(tabId.getBytes(StandardCharsets.UTF_16BE))
                                .toString()));
    }

    static byte[] encodeLayout(Layout layout) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeBoolean(layout.activeId() != null);
            if (layout.activeId() != null) out.writeUTF(layout.activeId());
            out.writeInt(layout.tabs().size());
            for (var tab : layout.tabs()) {
                out.writeUTF(tab.id());
                out.writeBoolean(tab.source() != null);
                if (tab.source() != null) {
                    out.writeUTF(tab.source().kind().name());
                    out.writeUTF(tab.source().value());
                }
                out.writeInt(tab.revision());
                out.writeBoolean(tab.pinned());
                out.writeInt(tab.caret());
                out.writeInt(tab.anchor());
                out.writeDouble(tab.scrollX());
                out.writeDouble(tab.scrollY());
            }
        }
        return bytes.toByteArray();
    }

    static Layout decodeLayout(byte[] bytes) throws IOException {
        if (bytes.length > 64 * 1024 * 1024) throw new IOException("Invalid recovery layout");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid recovery layout");
            var active = in.readBoolean() ? in.readUTF() : null;
            int count = in.readInt();
            if (count < 0 || count > 1024) throw new IOException("Invalid recovery layout");
            var tabs = new ArrayList<Tab>();
            for (int i = 0; i < count; i++) {
                var id = in.readUTF();
                CodeDocumentRef source = null;
                if (in.readBoolean())
                    source =
                            new CodeDocumentRef(
                                    CodeDocumentRef.Kind.valueOf(in.readUTF()), in.readUTF());
                tabs.add(
                        new Tab(
                                id,
                                source,
                                in.readInt(),
                                in.readBoolean(),
                                in.readInt(),
                                in.readInt(),
                                in.readDouble(),
                                in.readDouble()));
            }
            if (in.read() != -1) throw new IOException("Invalid recovery layout");
            var ids = new HashSet<String>();
            var sources = new HashSet<CodeDocumentRef>();
            for (var tab : tabs) {
                if (!ids.add(tab.id()) || (tab.source() != null && !sources.add(tab.source())))
                    throw new IOException("Duplicate recovery tab");
            }
            if (active != null && !ids.contains(active))
                throw new IOException("Invalid active recovery tab");
            return new Layout(tabs, active);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid recovery layout", ex);
        }
    }
}
