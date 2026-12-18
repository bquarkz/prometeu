package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.packer.PackerWorkspaceService;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.compiler.*;
import p.studio.app.lsp.InProcessLanguageWorkspace;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.*;
import p.studio.core.project.*;
import p.studio.core.session.*;

@Tag("integration")
class GlyphBankRelocationIntegrationTest {
    @TempDir Path temp;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void moveUpdatesResolvedUsesPreservesCommentsLiteralAndDirtyEditorThenReopens(
            boolean locallyRemovedUse) throws Exception {
        try (var fixture = new SmallAssetProject(temp.resolve("game"));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var reference = fixture.glyph("forest", false, "sprite");
            assertTrue(
                    fixture.commands
                            .updateContract(
                                    fixture.project,
                                    reference,
                                    false,
                                    "NONE",
                                    Map.of(),
                                    Map.of("tile_size", "16x16", "specialization", "sprite"))
                            .success());
            var bankRoot = fixture.root.resolve("assets/forest");
            var tile =
                    fixture.json
                            .readTree(bankRoot.resolve("asset.json").toFile())
                            .path("artifacts")
                            .get(0);
            fixture.json.writeValue(
                    bankRoot.resolve("glyph-material.json").toFile(),
                    Map.of(
                            "schema_version",
                            1,
                            "palettes",
                            List.of(),
                            "schemas",
                            List.of(
                                    Map.of(
                                            "schema_id",
                                            "forest",
                                            "version",
                                            1,
                                            "status",
                                            "ok",
                                            "material_indices",
                                            Map.of("0", "#FF0000FF"),
                                            "artifact_bindings",
                                            List.of(
                                                    Map.of(
                                                            "artifact_id",
                                                            tile.path("artifact_id").asText(),
                                                            "fingerprint",
                                                            tile.path("fingerprint").asText()))))));

            var source = fixture.root.resolve("src/main.pbs");
            String code =
                    "// assets.forest remains a comment\n[Frame] fn frame() -> void { let bank = assets.forest; let note = \"assets.forest\"; }\n";
            Files.writeString(source, code);
            var permissions = PosixFilePermissions.fromString("rw-r-----");
            Files.setPosixFilePermissions(source, permissions);
            var access = new ProjectAccessRegistry();
            var operations = new ExecutorOperationExecutor(workers);
            var catalog =
                    new ProjectCatalogService(
                            temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
            var failPublication = new AtomicBoolean();
            var loseResponse = new AtomicBoolean();
            var publishing =
                    (PackerWorkspaceService)
                            Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {PackerWorkspaceService.class},
                                    (proxy, method, args) -> {
                                        if (method.getName().equals("publishWorkspaceFiles")
                                                && failPublication.getAndSet(false))
                                            throw new IllegalStateException(
                                                    "Injected publication failure");
                                        try {
                                            var value =
                                                    method.invoke(
                                                            fixture.packer.workspaceService(),
                                                            args);
                                            if (method.getName().equals("publishWorkspaceFiles")
                                                    && loseResponse.getAndSet(false))
                                                throw new IllegalStateException(
                                                        "Injected response loss after publication");
                                            return value;
                                        } catch (InvocationTargetException failure) {
                                            throw failure.getCause();
                                        }
                                    });
            var disk =
                    new FileAssetBatchWorkspace(
                            fixture.json,
                            publishing,
                            new AssetBudgetInspection(
                                            fixture.json,
                                            fixture.packer.workspaceService(),
                                            ignored -> ProjectLocalStudioSetup.defaults())
                                    ::inspect);
            var authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
            try (var language =
                            new InProcessLanguageWorkspace(
                                    null,
                                    null,
                                    catalog,
                                    new CompilerProjectKnowledge(access, catalog, fixture.json),
                                    fixture.json);
                    var factory =
                            new DefaultProjectSessionFactory(
                                    new ProjectLocalStudioStateStore(fixture.json),
                                    new ProjectLocalStudioSetupStore(fixture.json),
                                    language,
                                    access,
                                    operations,
                                    AutomationConnectionLifecycle.none(),
                                    AgentIntegrationPreparation.unavailable(),
                                    ignored -> Optional.empty(),
                                    ignored -> Optional.empty(),
                                    p -> Optional.of(new CompilerProjectSourceReader(p)),
                                    ignored -> Optional.empty())) {
                factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
                var session = factory.open(fixture.project);
                var documents = session.documents().orElseThrow();
                var request = new ProjectSourceReader.FileEntry("src/main.pbs");
                var observed =
                        (ProjectSourceReader.Snapshot)
                                session.sourceReader().orElseThrow().read(request, () -> false);
                var prepared = documents.prepare(request, observed, () -> false);
                var editor = documents.open((ProjectDocuments.Prepared) prepared);
                var initial = editor.snapshot();
                if (locallyRemovedUse) {
                    int start =
                            initial.text()
                                    .indexOf("assets.forest;", initial.text().indexOf("let bank"));
                    initial =
                            editor.replace(
                                    initial.revision(),
                                    start,
                                    start + "assets.forest".length(),
                                    "0");
                }
                var dirty =
                        editor.replace(
                                initial.revision(),
                                initial.text().length(),
                                initial.text().length(),
                                "// local unsaved change\n");
                var before =
                        authoring.catalog(fixture.root, null).stream()
                                .filter(a -> a.reference().equals(reference))
                                .findFirst()
                                .orElseThrow();
                var banks = session.glyphBanks().orElseThrow();
                var blocked = fixture.root.resolve("assets/maps/forest");
                Files.createDirectories(blocked);
                assertThrows(
                        IllegalStateException.class, () -> banks.move(reference, "maps/forest"));
                assertEquals(code, Files.readString(source));
                assertEquals(dirty, editor.snapshot());
                Files.delete(blocked);
                failPublication.set(true);
                assertThrows(RuntimeException.class, () -> banks.move(reference, "maps/forest"));
                assertEquals(code, Files.readString(source));
                assertEquals(dirty, editor.snapshot());
                assertTrue(Files.exists(fixture.root.resolve("assets/forest/asset.json")));
                loseResponse.set(true);
                banks.move(reference, "maps/forest");
                assertFalse(Files.exists(fixture.root.resolve("assets/forest/asset.json")));
                assertTrue(Files.exists(fixture.root.resolve("assets/maps/forest/asset.json")));
                assertEquals(permissions, Files.getPosixFilePermissions(source));
                String saved = Files.readString(source);
                assertTrue(saved.contains("let bank = assets.glyph.maps.forest"), saved);
                assertTrue(saved.contains("// assets.forest remains a comment"));
                assertTrue(saved.contains("\"assets.forest\""));
                assertFalse(saved.contains("local unsaved"));
                assertTrue(editor.snapshot().text().contains("local unsaved change"));
                assertEquals(
                        !locallyRemovedUse,
                        editor.snapshot().text().contains("assets.glyph.maps.forest"));
                assertTrue(editor.snapshot().dirty());
                var details = banks.details(reference);
                var occupied = fixture.root.resolve("assets/maps/taken");
                Files.createDirectories(occupied);
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                banks.saveDetails(
                                        reference,
                                        details,
                                        new GlyphBanks.Details("taken", "Blocked")));
                assertTrue(Files.exists(fixture.root.resolve("assets/maps/forest/asset.json")));
                assertEquals(details, banks.details(reference));
                Files.delete(occupied);
                var previousBank =
                        banks.list().stream()
                                .filter(b -> b.reference().equals(reference))
                                .findFirst()
                                .orElseThrow();
                var previousSettings = GlyphBanks.Settings.from(previousBank);
                var updatedSettings =
                        new GlyphBanks.Settings(
                                AssetStudioGlyphSpecialization.SPRITES,
                                true,
                                true,
                                previousSettings.registered());
                var updated = new GlyphBanks.Details("woods", "Forest description");
                var newRoot = fixture.root.resolve("assets/maps/woods");
                var beforeSheet = editor.snapshot();
                Files.createDirectory(newRoot);
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                banks.saveProperties(
                                        reference,
                                        details,
                                        updated,
                                        previousSettings,
                                        updatedSettings));
                Files.delete(newRoot);
                assertEquals(saved, Files.readString(source));
                assertEquals(beforeSheet, editor.snapshot());
                failPublication.set(true);
                assertThrows(
                        RuntimeException.class,
                        () ->
                                banks.saveProperties(
                                        reference,
                                        details,
                                        updated,
                                        previousSettings,
                                        updatedSettings));
                assertTrue(Files.exists(fixture.root.resolve("assets/maps/forest/asset.json")));
                assertEquals(details, banks.details(reference));
                assertEquals(
                        previousSettings,
                        GlyphBanks.Settings.from(
                                banks.list().stream()
                                        .filter(b -> b.reference().equals(reference))
                                        .findFirst()
                                        .orElseThrow()));
                assertEquals(dirty.dirty(), editor.snapshot().dirty());
                loseResponse.set(true);
                banks.saveProperties(
                        reference, details, updated, previousSettings, updatedSettings);
                assertEquals(
                        updatedSettings,
                        GlyphBanks.Settings.from(
                                banks.list().stream()
                                        .filter(b -> b.reference().equals(reference))
                                        .findFirst()
                                        .orElseThrow()));
                assertEquals(updated, banks.details(reference));
                assertTrue(Files.exists(fixture.root.resolve("assets/maps/woods/asset.json")));
                assertTrue(Files.readString(source).contains("let bank = assets.glyph.maps.woods"));
                assertEquals(
                        !locallyRemovedUse,
                        editor.snapshot().text().contains("assets.glyph.maps.woods"));
                assertTrue(editor.snapshot().text().contains("local unsaved change"));
                var woods = fixture.root.resolve("assets/maps/woods/asset.json");
                var originalKey = Files.readAttributes(woods, BasicFileAttributes.class).fileKey();
                var renamed = new GlyphBanks.Details("trees", updated.description());
                var beforeRename = editor.snapshot();
                failPublication.set(true);
                assertThrows(
                        RuntimeException.class,
                        () -> banks.saveDetails(reference, updated, renamed));
                assertEquals(beforeRename, editor.snapshot());
                assertEquals(updated, banks.details(reference));
                loseResponse.set(true);
                banks.saveDetails(reference, updated, renamed);
                var trees = woods.getParent().resolveSibling("trees").resolve("asset.json");
                assertTrue(Files.isRegularFile(trees));
                assertEquals(
                        originalKey,
                        Files.readAttributes(trees, BasicFileAttributes.class).fileKey());
                assertFalse(Files.exists(woods));
                assertTrue(
                        Files.readString(source).contains("let bank = assets.glyph.maps.trees;"));
                assertEquals(
                        !locallyRemovedUse,
                        editor.snapshot().text().contains("assets.glyph.maps.trees"));
                assertTrue(editor.snapshot().text().contains("local unsaved change"));
                assertEquals(permissions, Files.getPosixFilePermissions(source));
                banks.saveDetails(reference, renamed, updated);
                var after =
                        authoring.catalog(fixture.root, null).stream()
                                .filter(a -> a.reference().equals(reference))
                                .findFirst()
                                .orElseThrow();
                assertEquals(before.assetUuid(), after.assetUuid());
                assertEquals(before.assetId(), after.assetId());
                var build = fixture.build();
                assertTrue(build.success(), build.diagnostics().toString());
                assertFalse(banks.dependencies(reference).isEmpty());
                assertThrows(IllegalStateException.class, () -> banks.deleteBank(reference));
                var empty = banks.createEmpty("assets.glyphs.empty", 8);
                assertEquals(8, empty.tileSize());
                assertTrue(banks.dependencies(empty.reference()).isEmpty());
                banks.deleteBank(empty.reference());
                assertFalse(Files.exists(empty.root().resolve("asset.json")));
                assertTrue(Files.exists(fixture.root.resolve("assets/maps/woods/asset.json")));
                session.close();
                Files.writeString(source, "[Frame] fn frame() -> void {}\n");
                var reopened = factory.open(fixture.project);
                assertEquals(
                        after.assetId(),
                        authoring.catalog(fixture.root, null).stream()
                                .filter(a -> a.reference().equals(reference))
                                .findFirst()
                                .orElseThrow()
                                .assetId());
                // Bindings in the bank's own palette disappear along with the bank.
                var reopenedBanks = reopened.glyphBanks().orElseThrow();
                assertTrue(reopenedBanks.dependencies(reference).isEmpty());
                reopenedBanks.deleteBank(reference);
                assertFalse(Files.exists(woods));
                reopened.close();
            }
        }
    }
}
