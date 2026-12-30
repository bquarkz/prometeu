package p.studio.compiler.pbs.documentation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.AppMode;
import p.studio.compiler.services.FrontendReferenceProvider;

class PbsDocumentationTest {
    @Test
    void beaconDistributionPreservesCanonicalAssetsAndExcludesTransientState() throws Exception {
        String prefix = "pbs-knowledge/examples/game/1/beacon-workshop/";
        var loader = getClass().getClassLoader();
        var paths = new HashSet<String>();
        var references =
                new PbsDocumentation()
                        .references(1, AppMode.Game).stream()
                                .map(FrontendReferenceProvider.Reference::id)
                                .collect(Collectors.toSet());
        try (var stream = loader.getResourceAsStream(prefix + "distribution.json")) {
            assertNotNull(stream);
            for (var file : new ObjectMapper().readTree(stream).path("files")) {
                String path = file.path("path").asText();
                assertTrue(paths.add(path), path);
                assertFalse(
                        path.equals("assets/.prometeu/cache.json")
                                || path.contains("__pycache__/")
                                || path.matches(
                                        "(?:.*/)?\\.(?:asset-publish|record|animation)-.*\\.tmp"),
                        path);
                assertEquals(prefix + path, file.path("resource").asText());
                try (var content = loader.getResourceAsStream(prefix + path)) {
                    assertNotNull(content, path);
                    assertEquals(
                            file.path("sha256").asText(),
                            HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(content.readAllBytes())),
                            path);
                }
                assertEquals(
                        !path.endsWith(".png"),
                        references.contains("pbs:example:game:1:beacon-workshop/" + path),
                        path);
            }
        }
        assertTrue(
                paths.containsAll(
                        List.of(
                                "prometeu.json",
                                "src/game/main.pbs",
                                "assets/.prometeu/index.json",
                                "assets/workshop/asset.json",
                                "assets/workshop/animations.studio.json",
                                "assets/workshop/beacon_on.png",
                                "assets/terrain/asset.json",
                                "scenes/Beacon Workshop.json")));
        assertNull(loader.getResource(prefix + "assets/.prometeu/cache.json"));
        assertFalse(
                references.contains(
                        "pbs:example:game:1:beacon-workshop/assets/.prometeu/cache.json"));
    }

    @Test
    void publishedFeatureIdsResolveToTheSameCanonicalChapterResourceAndHash() throws Exception {
        // These IDs were published before the chapters were numbered.
        var legacyIds =
                List.of(
                        "typed-arrays-and-optional-execution.md",
                        "first-class-functions-and-captures.md",
                        "generic-contracts.md",
                        "generic-structs-and-free-functions.md",
                        "input-and-existing-type-runtime-alignment.md",
                        "service-constants-and-runtime-math.md",
                        "runtime-random-integration.md",
                        "sdk-list-and-cursor.md",
                        "sdk-linked-and-cursor.md",
                        "sdk-set-and-identity.md",
                        "sdk-map-and-keyval.md",
                        "sdk-stack-and-queue.md");
        var references =
                new PbsDocumentation()
                        .references(1, AppMode.Game).stream()
                                .collect(
                                        Collectors.toMap(
                                                FrontendReferenceProvider.Reference::id,
                                                ref -> ref));
        var entries = installedIndex();
        for (int i = 0; i < legacyIds.size(); i++) {
            String oldId = "pbs:spec:" + legacyIds.get(i);
            String chapterId = "pbs:spec:" + (14 + i);
            assertNotNull(references.get(oldId), oldId);
            assertNotNull(references.get(chapterId), chapterId);
            assertEquals(references.get(chapterId).text(), references.get(oldId).text(), oldId);
            assertEquals(references.get(chapterId).kind(), references.get(oldId).kind(), oldId);
            assertEquals(
                    entries.get(chapterId).get("resource"),
                    entries.get(oldId).get("resource"),
                    oldId);
            assertEquals(
                    entries.get(chapterId).get("sha256"), entries.get(oldId).get("sha256"), oldId);
            assertTrue(
                    entries.get(oldId)
                            .get("resource")
                            .asText()
                            .startsWith("pbs-knowledge/specs/" + (14 + i) + ". "));
        }
    }

    @Test
    void installedIndexHasAllKindsUniqueIdsAndExactExampleAndSdkSources() throws Exception {
        var references = new PbsDocumentation().references(1, AppMode.Game);
        assertEquals(
                references.size(),
                references.stream()
                        .map(FrontendReferenceProvider.Reference::id)
                        .distinct()
                        .count());
        for (var kind :
                List.of(
                        FrontendReferenceProvider.Kind.QUICKSTART,
                        FrontendReferenceProvider.Kind.SYNTAX,
                        FrontendReferenceProvider.Kind.SEMANTICS,
                        FrontendReferenceProvider.Kind.EXAMPLE,
                        FrontendReferenceProvider.Kind.SDK))
            assertTrue(references.stream().anyMatch(ref -> ref.kind() == kind));
        var entries = installedIndex();
        var loader = getClass().getClassLoader();
        var sha256 = MessageDigest.getInstance("SHA-256");
        for (var reference : references) {
            if (reference.kind() == FrontendReferenceProvider.Kind.EXAMPLE) {
                var entry = entries.get(reference.id());
                assertNotNull(entry, reference.id());
                try (var stream = loader.getResourceAsStream(entry.path("resource").asText())) {
                    assertNotNull(stream, reference.id());
                    byte[] content = stream.readAllBytes();
                    assertEquals(
                            entry.path("sha256").asText(),
                            HexFormat.of().formatHex(sha256.digest(content)),
                            reference.id());
                    assertArrayEquals(
                            content,
                            reference.text().getBytes(StandardCharsets.UTF_8),
                            reference.id());
                }
                continue;
            }
            assertFalse(reference.text().isBlank(), reference.id());
            if (reference.kind() != FrontendReferenceProvider.Kind.SDK) continue;
            try (var stream =
                    getClass()
                            .getClassLoader()
                            .getResourceAsStream(
                                    "game/stdlib/1/"
                                            + reference
                                                    .id()
                                                    .substring("pbs:sdk:game:1:".length()))) {
                assertNotNull(stream);
                assertEquals(
                        new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                        reference.text());
                assertEquals("1", reference.version());
            }
        }
    }

    @Test
    void unsupportedSdkOrTargetDoesNotBorrowAnotherSdkOrExample() {
        var docs = new PbsDocumentation();
        for (var selection :
                List.of(docs.references(999, AppMode.Game), docs.references(1, AppMode.Shell))) {
            assertFalse(selection.isEmpty());
            assertTrue(
                    selection.stream()
                            .noneMatch(ref ->
                                    ref.kind() == FrontendReferenceProvider.Kind.SDK
                                            || ref.kind()
                                                    == FrontendReferenceProvider.Kind.EXAMPLE));
            assertTrue(
                    selection.stream()
                            .allMatch(ref ->
                                    ref.version() == null
                                            && ref.versionSource().equals("unknown")));
        }
    }

    @Test
    void missingIndexAndCorruptedContentFailExplicitly() {
        assertThrows(
                IllegalStateException.class,
                () -> new PbsDocumentation(path -> null).references(1, AppMode.Game));
        var corrupt =
                new PbsDocumentation(path ->
                        path.equals("pbs-knowledge/index.json")
                                ? getClass().getClassLoader().getResourceAsStream(path)
                                : new ByteArrayInputStream(
                                        "corrupted resource".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalStateException.class, () -> corrupt.references(1, AppMode.Game));
    }

    @Test
    void invalidIndexResourceCannotReachTheResourceLoader() {
        var opened = new ArrayList<String>();
        String invalidIndex =
                """
                {"schemaVersion":1,"owner":"pbs","references":[
                  {"id":"pbs:bad","title":"Bad","kind":"SYNTAX","resource":"../private.txt","sha256":"invalid"}
                ]}
                """;
        var docs =
                new PbsDocumentation(path -> {
                    opened.add(path);
                    return new ByteArrayInputStream(invalidIndex.getBytes(StandardCharsets.UTF_8));
                });
        assertThrows(IllegalStateException.class, () -> docs.references(1, AppMode.Game));
        assertEquals(List.of("pbs-knowledge/index.json"), opened);
    }

    private Map<String, JsonNode> installedIndex() throws Exception {
        var entries = new HashMap<String, JsonNode>();
        try (var stream =
                getClass().getClassLoader().getResourceAsStream("pbs-knowledge/index.json")) {
            assertNotNull(stream);
            new ObjectMapper()
                    .readTree(stream)
                    .get("references")
                    .forEach(entry -> entries.put(entry.get("id").asText(), entry));
        }
        return entries;
    }
}
