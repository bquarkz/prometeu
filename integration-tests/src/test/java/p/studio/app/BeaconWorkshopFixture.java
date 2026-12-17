package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/** The game distributed with Studio, copied into an isolated project for Play tests. */
public final class BeaconWorkshopFixture {
    private BeaconWorkshopFixture() {}

    public static void declareShield(Path root) throws java.io.IOException {
        Files.writeString(root.resolve("src/shield.pbs"), """
                [Behaviour(name="Shield")]
                rom ShieldDef { [Field(initial=12)] capacity: int }
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "\nmod rom ShieldDef;\n",
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }

    public static void extract(Path root, ObjectMapper mapper) throws Exception {
        var loader = p.studio.compiler.FrontendRegistryService.require("pbs").getClass().getClassLoader();
        try (var input = loader.getResourceAsStream("pbs-knowledge/examples/game/1/beacon-workshop/distribution.json")) {
            assertNotNull(input, "Missing canonical game projection");
            var inventory = mapper.readTree(input);
            for (var file : inventory.path("files")) {
                Path target = root.resolve(file.path("path").asText());
                assertTrue(target.normalize().startsWith(root));
                try (var resource = loader.getResourceAsStream(file.path("resource").asText())) {
                    assertNotNull(resource, file.toString());
                    byte[] bytes = resource.readAllBytes();
                    assertEquals(file.path("sha256").asText(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
                    Files.createDirectories(target.getParent()); Files.write(target, bytes);
                }
            }
        }
    }
}
