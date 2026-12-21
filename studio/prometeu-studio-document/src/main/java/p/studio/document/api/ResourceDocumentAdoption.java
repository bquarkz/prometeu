package p.studio.document.api;

import java.util.Optional;
import p.vfs.api.VfsEntry;

/** Verified post-publication baseline and corresponding in-memory editor text. */
public record ResourceDocumentAdoption(
        DocumentKey key,
        long revision,
        String editorText,
        String baselineText,
        VfsEntry entry,
        byte[] bytes) {
    public ResourceDocumentAdoption {
        bytes = bytes.clone();
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    public Optional<Draft> draft() {
        return editorText.equals(baselineText)
                ? Optional.empty()
                : Optional.of(new Draft(editorText, bytes, null, null, entry.fileKey()));
    }
}
