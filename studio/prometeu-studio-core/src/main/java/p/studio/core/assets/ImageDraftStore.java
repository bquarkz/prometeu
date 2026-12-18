package p.studio.core.assets;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageDrafts;
import p.studio.api.assets.ImageLibrary;

/** Project-local draft state. UI and automation must use the same instance. */
public final class ImageDraftStore implements ImageDrafts {
    private final ImageLibrary library;
    private final Map<String, Draft> drafts = new HashMap<>();

    public ImageDraftStore(ImageLibrary library) {
        this.library = Objects.requireNonNull(library);
    }

    /** Fingerprint pixels and palette, excluding crops and file location. */
    public static String bitmapRevision(ImageLibrary.Bitmap bitmap) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var data = new DataOutputStream(bytes)) {
                data.writeInt(bitmap.schemaVersion());
                data.writeInt(bitmap.width());
                data.writeInt(bitmap.height());
                data.writeInt(bitmap.rgba8888().size());
                for (String color : bitmap.rgba8888()) data.writeUTF(color);
                data.writeInt(bitmap.rows().size());
                for (var row : bitmap.rows()) {
                    data.writeInt(row.size());
                    for (int index : row) data.writeInt(index);
                }
            }
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public synchronized Draft create(
            String name, ImageLibrary.Provenance provenance, ImageComposition composition) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("Image name required");
        Objects.requireNonNull(provenance);
        synchronized (library) {
            verifySources(composition, provenance);
            var draft =
                    new Draft(
                            UUID.randomUUID().toString(),
                            1,
                            name,
                            provenance,
                            composition,
                            ImageCompositionRenderer.render(composition));
            drafts.put(draft.id(), draft);
            return draft;
        }
    }

    public synchronized Draft get(String id) {
        var draft = drafts.get(id);
        if (draft == null) throw new NoSuchElementException("Image draft not found: " + id);
        return draft;
    }

    @Override
    public synchronized List<Draft> list() {
        return drafts.values().stream()
                .sorted(java.util.Comparator.comparing(Draft::name).thenComparing(Draft::id))
                .toList();
    }

    public synchronized Draft update(
            String id, long expectedRevision, ImageComposition composition) {
        var current = expected(id, expectedRevision);
        synchronized (library) {
            verifySources(composition, current.provenance());
            var next =
                    new Draft(
                            id,
                            Math.addExact(current.revision(), 1),
                            current.name(),
                            current.provenance(),
                            composition,
                            ImageCompositionRenderer.render(composition));
            drafts.put(id, next);
            return next;
        }
    }

    public synchronized void discard(String id, long expectedRevision) {
        expected(id, expectedRevision);
        drafts.remove(id);
    }

    public synchronized ImageLibrary.Source confirm(String id, long expectedRevision) {
        var current = expected(id, expectedRevision);
        synchronized (library) {
            verifySources(current.composition(), current.provenance());
            var composition = current.composition();
            try {
                library.get(id);
                throw new IllegalStateException("Image identity already exists: " + id);
            } catch (NoSuchElementException missing) {
                /* A draft uses its own reserved image UUID. */
            }
            var source =
                    new ImageLibrary.Source(
                            id,
                            null,
                            composition.width(),
                            composition.height(),
                            8,
                            List.of(),
                            null,
                            current.frames().getFirst(),
                            current.name(),
                            current.provenance(),
                            new ImageLibrary.Sequence(composition, current.frames()));
            var saved = library.confirm(source);
            drafts.remove(id);
            return saved;
        }
    }

    private Draft expected(String id, long revision) {
        var draft = get(id);
        if (draft.revision() != revision)
            throw new IllegalStateException("Image draft revision conflict");
        return draft;
    }

    private void verifySources(ImageComposition composition, ImageLibrary.Provenance provenance) {
        if ((provenance.sourceId() == null) != (provenance.sourceRevision() == null))
            throw new IllegalArgumentException(
                    "Source identity and revision must be supplied together");
        if (provenance.sourceId() != null)
            verifySource(provenance.sourceId(), provenance.sourceRevision(), null);
        for (var frame : composition.frames())
            for (var layer : frame.layers()) {
                if ((layer.sourceId() == null) != (layer.sourceRevision() == null))
                    throw new IllegalArgumentException(
                            "Layer identity and revision must be supplied together");
                if (layer.sourceId() != null)
                    verifySource(layer.sourceId(), layer.sourceRevision(), layer.bitmap());
            }
    }

    private void verifySource(
            String id, String expectedRevision, ImageLibrary.Bitmap expectedBitmap) {
        var bitmap = library.get(id).bitmap();
        if (!bitmapRevision(bitmap).equals(expectedRevision)
                || (expectedBitmap != null && !bitmap.equals(expectedBitmap)))
            throw new IllegalStateException("Image source revision conflict: " + id);
    }
}
