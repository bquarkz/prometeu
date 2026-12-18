package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;
import p.studio.core.project.ProjectCartridgeConfiguration;

class HeadlessMemcardSelectionTest {
    @TempDir Path root;

    @Test
    void headlessUsesLocalSelectionAndNeverCreatesMediaImplicitly() throws Exception {
        var project =
                new ProjectReference(
                        "game",
                        "1",
                        "pbs",
                        1,
                        ProjectTarget.Game,
                        root,
                        "12345678-1234-4234-8234-1234deadbeef",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        1);
        for (String selected : new String[] {null, "../shared/saves.pmc"}) {
            var setup = new ProjectLocalStudioSetup("/runtime", null, null, selected);
            Path image = ProjectCartridgeConfiguration.selectedImage(project, setup);
            var mapper = new ObjectMapper();
            var mount =
                    HeadlessMemcard.mount(
                            mapper,
                            root,
                            mapper.createObjectNode()
                                    .put("action", "open")
                                    .put("access", "read_write"),
                            image);
            assertEquals(image.toString(), mount.path("path").asText());
            assertFalse(Files.exists(image));
        }
    }
}
