package p.studio.api.automation;

import java.nio.file.Path;
import java.util.List;

/** Concrete filesystem publication and codec work belongs to the application adapter. */
public interface EvidenceStore {
    List<Evidence.Publication> list(Path root);

    Evidence.Publication publish(
            Path root, Evidence.Publication publication, List<Evidence.Blob> objects);

    Evidence.Read read(Path root, String artifactId, long offset, int length);

    byte[] image(Path root, String artifactId);

    Evidence.ImportedReference importReference(Path root, Path source, String humanGrant);

    String authorizeReference(Path root, Path source);

    void delete(Path root, String publicationId);

    interface Codec {
        Evidence.Pixels decode(byte[] png);

        byte[] encode(Evidence.Pixels pixels);
    }
}
