package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import p.packer.messages.PackerProjectContext;
import p.studio.api.automation.*;
import p.studio.app.assets.SmallAssetProject;

/**
 * Provider qualification precedes publication of a consumer capacity profile. No managed-guard
 * bypass in production.
 */
@Tag("integration")
class AssetCapacityInstalledRuntimeTest {
    @TempDir Path root;

    @Test
    void actualInstalledPoolsAcceptSixteenAndRejectSeventeenGlyphSceneAndSoundPreloads()
            throws Exception {
        Path installation =
                Path.of(System.getProperty("studio.test.runtimeInstall", "")).toRealPath();
        assertTrue(Files.isExecutable(installation.resolve("prometeu-headless")));
        var json = new ObjectMapper();
        var observations = new ArrayList<Map<String, Object>>();
        for (String type : List.of("glyph", "scene", "sound"))
            for (int count : List.of(16, 17)) {
                try (var fixture = new SmallAssetProject(root.resolve(type + count))) {
                    var source = type.equals("scene") ? fixture.glyph("source", false) : null;
                    for (int i = 0; i < 16; i++) {
                        String name = "bank" + i;
                        switch (type) {
                            case "glyph" -> fixture.glyph(name, true);
                            case "sound" -> fixture.sound(name);
                            case "scene" -> fixture.scene(name, source, true);
                        }
                    }
                    var build = fixture.build();
                    assertTrue(build.success(), build.diagnostics().toString());
                    var plan =
                            fixture.packer
                                    .workspaceService()
                                    .planPackWorkspace(
                                            new PackerProjectContext(
                                                    fixture.project.name(), fixture.root));
                    String runtimeType =
                            switch (type) {
                                case "scene" -> "TILEMAP";
                                case "sound" -> "SOUNDS";
                                default -> "GLYPH";
                            };
                    assertEquals(
                            16,
                            plan.preload().stream()
                                    .filter(p -> p.bankType().equals(runtimeType))
                                    .count());
                    if (count == 17)
                        appendOutOfRangePreload(
                                json,
                                build.manifestPath().getParent().resolve("assets.pa"),
                                runtimeType);
                    var process =
                            new ProcessBuilder(
                                            installation.resolve("prometeu").toString(),
                                            "headless",
                                            "--stdio")
                                    .directory(fixture.root.toFile())
                                    .start();
                    var session =
                            new HeadlessProcessSession(
                                    process,
                                    json,
                                    HeadlessLimits.defaults(),
                                    "qualify-" + type + count);
                    var record = new LinkedHashMap<String, Object>();
                    record.put("bankType", type);
                    record.put("preloads", count);
                    record.put("plan", plan);
                    try {
                        session.initializeAndBoot(
                                build.manifestPath().getParent(), fixture.root, false, Map.of());
                        var result = session.advance(1, progress -> {});
                        record.put("observation", result.observation());
                        record.put("outcome", result.kind().name());
                        if (count == 16) {
                            assertEquals(
                                    AutomationOutcome.Kind.SUCCEEDED,
                                    result.kind(),
                                    result.toString());
                            assertEquals(1, result.completedFrames());
                        } else
                            assertNotEquals(
                                    AutomationOutcome.Kind.SUCCEEDED,
                                    result.kind(),
                                    "Seventeenth preload must be rejected by the native pool");
                    } catch (AutomationException failure) {
                        record.put("failure", failure.failure());
                        assertEquals(
                                17,
                                count,
                                () ->
                                        "Sixteen native preloads must boot and execute. Observed: "
                                                + failure.failure());
                        var nativeFacts = json.valueToTree(failure.failure().runtimeError());
                        assertEquals(
                                "boot_failed",
                                nativeFacts.path("code").asText(),
                                nativeFacts.toString());
                        assertEquals(
                                "vm_panic",
                                nativeFacts.path("details").path("fault").path("kind").asText(),
                                nativeFacts.toString());
                        assertEquals(
                                "Cartridge preload failed: BackendError",
                                nativeFacts.path("details").path("fault").path("message").asText(),
                                nativeFacts.toString());
                    } finally {
                        record.put("nativeObservation", session.observation());
                        try {
                            session.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
                        } finally {
                            if (session.alive()) session.abort("Capacity qualification cleanup");
                        }
                    }
                    record.put("expected", count == 16 ? "accepted" : "rejected");
                    observations.add(record);
                }
            }
        Path output = Path.of("build/asset-authoring-qualification");
        Files.createDirectories(output);
        var executables = new TreeMap<String, String>();
        for (String file : List.of("prometeu", "prometeu-headless", "prometeu-runtime"))
            executables.put(
                    file,
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    Files.readAllBytes(
                                                            installation.resolve(file)))));
        var nativeObservation =
                (RuntimeObservation) observations.getFirst().get("nativeObservation");
        json.writerWithDefaultPrettyPrinter()
                .writeValue(
                        output.resolve("native-capacity-boundaries.json").toFile(),
                        Map.of(
                                "installation",
                                installation.toString(),
                                "runtimeVersion",
                                nativeObservation.nativeDetails().get("runtimeVersion"),
                                "executables",
                                executables,
                                "observations",
                                observations,
                                "scope",
                                "Actual packaged native 16/17 qualification, glyph/scene/sound; no runtime writes/builds or larger guest budgets. Native rejection reports the existing aggregate preload BackendError, not a fabricated slot detail."));
    }

    /**
     * Construct an intentionally out-of-range cartridge without weakening the production packer.
     */
    private static void appendOutOfRangePreload(ObjectMapper json, Path path, String type)
            throws Exception {
        byte[] file = Files.readAllBytes(path);
        var prelude = ByteBuffer.wrap(file, 0, 32).order(ByteOrder.LITTLE_ENDIAN);
        int headerLength = prelude.getInt(8);
        int payloadOffset = Math.toIntExact(prelude.getLong(12));
        var header = (ObjectNode) json.readTree(Arrays.copyOfRange(file, 32, 32 + headerLength));
        var table = (ArrayNode) header.get("asset_table");
        var preload = (ArrayNode) header.get("preload");
        int nextId = 0;
        ObjectNode source = null;
        for (var entry : table) {
            nextId = Math.max(nextId, entry.path("asset_id").intValue() + 1);
            if (source == null && type.equals(entry.path("bank_type").asText()))
                source = (ObjectNode) entry;
        }
        assertNotNull(source);
        var duplicate = source.deepCopy();
        duplicate.put("asset_id", nextId);
        duplicate.put("asset_name", "boundary-fixture");
        table.add(duplicate);
        var extra = preload.addObject();
        extra.put("asset_id", nextId);
        extra.put("slot", 16);
        byte[] encoded = json.writeValueAsBytes(header);
        byte[] result = new byte[32 + encoded.length + file.length - payloadOffset];
        System.arraycopy(file, 0, result, 0, 32);
        System.arraycopy(encoded, 0, result, 32, encoded.length);
        System.arraycopy(
                file, payloadOffset, result, 32 + encoded.length, file.length - payloadOffset);
        var revised = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        revised.putInt(8, encoded.length);
        revised.putLong(12, 32L + encoded.length);
        Files.write(path, result);
    }
}
