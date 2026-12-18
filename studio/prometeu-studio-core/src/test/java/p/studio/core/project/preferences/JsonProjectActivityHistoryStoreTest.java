package p.studio.core.project.preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.preferences.ProjectActivityRecord;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

final class JsonProjectActivityHistoryStoreTest {
    @TempDir Path tempDir;

    @Test
    void persistsProjectScopedHistoryAndToleratesMalformedStorage() throws Exception {
        final var store = new JsonProjectActivityHistoryStore(new ObjectMapper());
        final var project =
                new ProjectReference(
                        "main", "1", "pbs", 1, ProjectTarget.Game, tempDir.resolve("project"));
        final var history =
                List.of(new ProjectActivityRecord("Studio", "Opened", "SUCCESS", false));

        store.save(project, history);
        assertEquals(history, store.load(project));

        Files.writeString(project.rootPath().resolve(".studio/activities.json"), "{ invalid");
        assertEquals(List.of(), store.load(project));
    }
}
