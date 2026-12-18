package p.studio.api.assets;

import java.util.List;

/** Reviewable in-memory drafts for one open project. */
public interface ImageDrafts {
    record Draft(
            String id,
            long revision,
            String name,
            ImageLibrary.Provenance provenance,
            ImageComposition composition,
            List<ImageLibrary.Bitmap> frames) {
        public Draft {
            frames = List.copyOf(frames);
        }
    }

    Draft create(String name, ImageLibrary.Provenance provenance, ImageComposition composition);

    List<Draft> list();

    Draft get(String id);

    Draft update(String id, long expectedRevision, ImageComposition composition);

    void discard(String id, long expectedRevision);

    ImageLibrary.Source confirm(String id, long expectedRevision);
}
