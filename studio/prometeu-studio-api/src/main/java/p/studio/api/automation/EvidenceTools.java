package p.studio.api.automation;

import java.nio.file.Path;
import java.util.List;

/** Task-scoped evidence operations; null task is reserved for local read-only human inspection. */
public interface EvidenceTools {
    Evidence.Publication persist(
            Path root, String taskId, String requestId, OperationLookup operation);

    Evidence.Publication importReference(
            Path root, String taskId, String requestId, Path source, String humanGrant);

    Evidence.Publication compare(
            Path root,
            String taskId,
            String requestId,
            String expectedId,
            String actualId,
            Evidence.Parameters parameters);

    List<Evidence.Publication> list(Path root, String taskId);

    Evidence.View metadata(Path root, String taskId, String artifactId);

    Evidence.Read read(Path root, String taskId, String artifactId, long offset, int length);

    byte[] image(Path root, String taskId, String artifactId);

    Evidence.Pixels pixels(Path root, String taskId, String artifactId);

    void delete(Path root, String taskId, String publicationId);

    String authorizeReference(Path root, Path source);

    Evidence.Publication approveBaseline(Path root, String artifactId, String previousRevision);
}
