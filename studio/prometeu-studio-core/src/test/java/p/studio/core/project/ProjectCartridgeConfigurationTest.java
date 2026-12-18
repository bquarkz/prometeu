package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;

class ProjectCartridgeConfigurationTest {
    @TempDir Path root;
    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void validatesWithoutWritingAndRejectsLegacyAndMalformedIdentity() throws Exception {
        var valid =
                mapper.createObjectNode()
                        .put("manifest_version", 2)
                        .put("app_id", "12345678-1234-4234-8234-1234deadbeef")
                        .put(
                                "identity_sha256",
                                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                        .put("memcard_slots", 64);
        var project = new ProjectReference("a", "1", "pbs", 1, ProjectTarget.Game, root);
        var path = root.resolve("prometeu.json");
        Files.writeString(path, valid.toString());
        assertEquals(
                "12345678-1234-4234-8234-1234deadbeef",
                ProjectCartridgeConfiguration.load(project, mapper).appId());
        assertEquals(64, ProjectCartridgeConfiguration.load(project, mapper).memcardSlots());
        for (var field :
                List.of("manifest_version", "app_id", "identity_sha256", "memcard_slots")) {
            for (var value : List.of("null", "true", "1", "1.5", "\"bad\"", "4294967296")) {
                if (field.equals("memcard_slots") && value.equals("1")) continue;
                var bad = valid.deepCopy();
                bad.set(field, mapper.readTree(value));
                Files.writeString(path, bad.toString());
                var bytes = Files.readAllBytes(path);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ProjectCartridgeConfiguration.load(project, mapper));
                assertArrayEquals(bytes, Files.readAllBytes(path));
            }
        }
        for (var field : List.of("manifest_version", "app_id", "identity_sha256")) {
            var bad = valid.deepCopy();
            bad.remove(field);
            Files.writeString(path, bad.toString());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ProjectCartridgeConfiguration.load(project, mapper));
            assertEquals(bad.toString(), Files.readString(path));
        }
    }
}
