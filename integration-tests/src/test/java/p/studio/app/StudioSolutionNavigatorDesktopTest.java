package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectTarget;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectFileTree;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.i18n.StudioLanguage;

@Tag("integration")
class StudioSolutionNavigatorDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    @Test
    void codeSolutionShowsLocalLanguageGroupsAndDiscardsAnOlderRefresh() throws Exception {
        final var mapper = new ObjectMapper();
        final var setups = new ProjectLocalStudioSetupStore(mapper);
        final var catalog =
                new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        final var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        final var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Solution first",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        final var second =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Solution second",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        final var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        final RuntimeSettingsStore runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String path) {}
                };
        Files.writeString(first.rootPath().resolve("src/main.pbs"), "// root source");
        Files.writeString(first.rootPath().resolve("src/mod.barrel"), "// root surface");
        Files.writeString(first.rootPath().resolve("src/root-extra.pbs"), "// other root source");
        final var support = Files.createDirectories(first.rootPath().resolve("support"));
        Files.writeString(support.resolve("main.pbs"), "// support homonym");
        final var module = Files.createDirectories(first.rootPath().resolve("src/combat"));
        Files.writeString(module.resolve("hit.pbs"), "// source kept");
        Files.writeString(module.resolve("mod.barrel"), "// surface kept");
        Files.writeString(
                Files.createDirectories(first.rootPath().resolve("tests/combat"))
                        .resolve("check.pbs"),
                "// entry");
        Files.writeString(
                Files.createDirectories(first.rootPath().resolve("support/combat"))
                        .resolve("helper.pbs"),
                "// support");
        final var optionalRoot =
                Files.createDirectories(first.rootPath().resolve("tests/optional"));
        Files.writeString(second.rootPath().resolve("src/second-only.pbs"), "// other project");
        final var manifest = first.rootPath().resolve("prometeu.json");
        final var document =
                (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifest.toFile());
        document.set(
                "testTargets",
                mapper.readTree(
                        """
                        {"schemaVersion":1,"targets":[{"id":"checks","entrypoint":"tests/combat/check.pbs",
                         "sourceRoots":["src","tests","tests/optional"],"supportRoots":["support"],"exclusions":[],"cases":[],"logTag":1}]}
                        """));
        Files.writeString(manifest, document.toString());
        final var originalManifest = Files.readAllBytes(manifest);

        record HeldScan(
                CountDownLatch started,
                CountDownLatch release,
                CountDownLatch returned,
                AtomicReference<BooleanSupplier> cancellation) {
            HeldScan() {
                this(
                        new CountDownLatch(1),
                        new CountDownLatch(1),
                        new CountDownLatch(1),
                        new AtomicReference<>());
            }
        }
        final var nextHold = new AtomicReference<HeldScan>();
        final var older = new HeldScan();
        final var closing = new HeldScan();
        try (var h =
                harness(
                        catalog,
                        known,
                        setups,
                        windows,
                        runtimes,
                        null,
                        ref -> Optional.of(new ProjectFileTree(ref.rootPath())::scan),
                        ref ->
                                Optional.of(cancelled -> {
                                    assertFalse(Platform.isFxApplicationThread());
                                    final var hold = nextHold.getAndSet(null);
                                    final var snapshot =
                                            new CompilerProjectSolution(ref).scan(cancelled);
                                    if (ref.rootPath().equals(second.rootPath())) {
                                        return new ProjectSolution.Snapshot(
                                                snapshot.observationId(),
                                                snapshot.projectName(),
                                                snapshot.state(),
                                                snapshot.targets(),
                                                List.of(),
                                                snapshot.occurrences().stream()
                                                        .map(occurrence ->
                                                                new ProjectSolution.Occurrence(
                                                                        Optional.empty(),
                                                                        occurrence.source(),
                                                                        occurrence
                                                                                .participations()))
                                                        .toList(),
                                                snapshot.diagnostics(),
                                                Optional.empty());
                                    }
                                    if (hold != null) {
                                        hold.cancellation().set(cancelled);
                                        hold.started().countDown();
                                        try {
                                            assertTrue(hold.release().await(10, TimeUnit.SECONDS));
                                        } catch (InterruptedException interrupted) {
                                            throw new AssertionError(interrupted);
                                        } finally {
                                            hold.returned().countDown();
                                        }
                                    }
                                    return snapshot;
                                }))) {
            try {
                open(h, first);
                showCodeDividers(h.stage);
                await(() ->
                        fx(() ->
                                h.stage.getScene().lookup("#code-sources-tree")
                                        instanceof TreeView<?>));
                final var scene = fx(h.stage::getScene);
                final var tree = fx(() -> (TreeView<?>) scene.lookup("#code-sources-tree"));
                final var filter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                final var canvas = fx(() -> scene.lookup("#code-canvas"));
                fx(() -> {
                    assertTrue(((ToggleButton) scene.lookup("#code-show-solution")).isSelected());
                    assertNull(scene.lookup("#code-file-selection"));
                    assertEquals("Solution · Solution first", codeFooter(scene).getText());
                    final var roots = tree.getRoot().getChildren();
                    assertEquals(5, roots.size());
                    final var expected =
                            List.of(
                                    "combat",
                                    "src/main.pbs",
                                    "src/mod.barrel",
                                    "src/root-extra.pbs",
                                    "support/main.pbs");
                    for (int i = 0; i < roots.size(); i++) {
                        selectSourceRoot(tree, i);
                        final var footer = codeFooter(scene);
                        assertTrue(footer.getText().startsWith(expected.get(i)), footer.getText());
                        if (i > 0) {
                            assertTrue(
                                    footer.getAccessibleText().contains("Group Solution first"),
                                    footer.getAccessibleText());
                        }
                    }
                    assertTrue(codeFooter(scene).getAccessibleText().contains("Support"));
                    assertTrue(hasSourceRow(tree, "src/main.pbs"));
                    assertFalse(hasSourceRow(tree, "Solution first"));
                    selectSourceRoot(tree, 2);
                    assertTrue(codeFooter(scene).getAccessibleText().contains("Module surface"));
                    return null;
                });
                capture(h.stage, "code-solution-root-sources-dark");
                fx(() -> {
                    filter.setText("combat");
                    return null;
                });
                await(() ->
                        fx(() ->
                                hasSourceRow(tree, "helper.pbs")
                                        && hasSourceRow(tree, "mod.barrel")));
                fx(() -> {
                    assertTrue(fileRow(tree, "hit.pbs").getAccessibleText().contains("Production"));
                    assertTrue(
                            fileRow(tree, "hit.pbs")
                                    .getAccessibleText()
                                    .contains("Test target checks"));
                    assertTrue(fileRow(tree, "helper.pbs").getAccessibleText().contains("Support"));
                    assertTrue(
                            fileRow(tree, "check.pbs").getAccessibleText().contains("Entry point"));
                    assertEquals(1, fileRowGlyphs(tree, "mod.barrel").size());
                    assertNotNull(
                            fileRow(tree, "mod.barrel").lookup(".code-tree-icon-surface-file"));
                    assertNotNull(
                            fileRow(tree, "helper.pbs").lookup(".code-tree-icon-support-file"));
                    assertNotNull(
                            fileRow(tree, "check.pbs").lookup(".code-tree-icon-entrypoint-file"));
                    assertEquals(1, tree.getRoot().getChildren().size());
                    assertTrue(fileRow(tree, "combat").isVisible());
                    assertFalse(hasSourceRow(tree, "Solution first"));
                    assertFalse(hasSourceRow(tree, "Local project"));
                    tree.getSelectionModel().select(fileRow(tree, "combat").getIndex());
                    assertTrue(codeFooter(scene).getText().contains("combat"));
                    assertTrue(codeFooter(scene).getText().contains("Language unit"));
                    tree.getSelectionModel().clearSelection();
                    assertEquals("Solution · Solution first", codeFooter(scene).getText());
                    tree.getSelectionModel().select(fileRow(tree, "mod.barrel").getIndex());
                    final var footer = codeFooter(scene);
                    assertTrue(footer.getText().startsWith("src/combat/mod.barrel"));
                    assertTrue(footer.getAccessibleText().contains("Group combat"));
                    assertTrue(footer.getAccessibleText().contains("Production"));
                    assertTrue(footer.getAccessibleText().contains("Test target checks"));
                    assertTrue(footer.getAccessibleText().contains("Module surface"));
                    assertEquals(footer.getAccessibleText(), footer.getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertFalse(footer.isWrapText());
                    tree.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.ENTER,
                                    false,
                                    false,
                                    false,
                                    false));
                    assertSame(canvas, scene.lookup("#code-canvas"));
                    assertNotNull(scene.lookup("#code-documents-notice"));
                    return null;
                });
                capture(h.stage, "code-footer-solution-dark");

                fx(() -> {
                    final var tabs = (TabPane) scene.lookup("#project-tabs");
                    final var code = tabs.getSelectionModel().getSelectedItem();
                    final var footer = (p.studio.ui.javafx.shell.TabStatusFooter) codeFooter(scene);
                    final var unknown = new Tab("Unknown");
                    tabs.getTabs().add(unknown);
                    tabs.getSelectionModel().select(unknown);
                    assertEquals("", footer.getText());
                    assertEquals("", footer.getAccessibleText());
                    assertNull(footer.getGraphic());
                    final var status = new javafx.beans.property.SimpleStringProperty("Fixture");
                    footer.information(unknown, status);
                    status.set("Updated fixture");
                    assertEquals("Updated fixture", footer.getText());
                    assertEquals("Updated fixture", footer.getTooltip().getText());
                    tabs.getSelectionModel().selectFirst();
                    assertTrue(footer.getText().startsWith("Gameplay"));
                    assertNull(footer.getGraphic());
                    tabs.getSelectionModel().select(tabWithId(tabs, "ai-tab"));
                    assertTrue(footer.getText().startsWith("AI"));
                    assertNull(footer.getGraphic());
                    tabs.getTabs().remove(unknown);
                    tabs.getSelectionModel().select(code);
                    assertTrue(footer.getText().startsWith("src/combat/mod.barrel"));
                    assertEquals(2, footerGlyphs(scene).size());
                    return null;
                });

                fire(h.stage, "code-show-sources");
                await(() ->
                        fx(() ->
                                scene.lookup("#code-sources-tree") instanceof TreeView<?> files
                                        && files != tree));
                final var filesFilter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                fx(() -> {
                    filesFilter.setText("src/combat/hit.pbs");
                    final var files = (TreeView<?>) scene.lookup("#code-sources-tree");
                    files.getSelectionModel().select(2);
                    assertEquals("src/combat/hit.pbs · File", codeFooter(scene).getText());
                    return null;
                });
                fire(h.stage, "code-show-solution");
                assertEquals("combat", fx(filter::getText));
                assertTrue(
                        fx(() -> codeFooter(scene).getText().startsWith("src/combat/mod.barrel")));

                nextHold.set(older);
                fx(() -> {
                    filter.requestFocus();
                    refreshCodeFrom(filter);
                    return null;
                });
                assertTrue(older.started().await(5, TimeUnit.SECONDS));
                fx(() -> {
                    assertSame(tree, scene.lookup("#code-sources-tree"));
                    assertSame(filter, scene.getFocusOwner());
                    final var status = (Label) scene.lookup("#code-sources-status");
                    assertTrue(status.getAccessibleText().contains("previous result"));
                    assertTrue(status.getTooltip().getText().contains("previous result"));
                    assertTrue(
                            codeFooter(scene).getTooltip().getText().contains("previous result"));
                    assertTrue(codeFooter(scene).getText().startsWith("src/combat/mod.barrel"));
                    return null;
                });
                Files.delete(optionalRoot);
                Files.writeString(module.resolve("new-on-refresh.pbs"), "// added by fixture");
                fx(() -> {
                    refreshCodeFrom(filter);
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(tree, "new-on-refresh.pbs")));
                assertTrue(older.cancellation().get().getAsBoolean());
                older.release().countDown();
                assertTrue(older.returned().await(5, TimeUnit.SECONDS));

                changeFilesAppearance(h, Theme.LIGHT, 1.5);
                changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
                fire(h.stage, "code-show-dependencies");
                fx(() -> {
                    filter.setText("new-on-refresh");
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(tree, "new-on-refresh.pbs")));
                fx(() -> {
                    filter.setText("combat");
                    return null;
                });
                await(() -> fx(() -> hasSourceRow(tree, "helper.pbs")));
                fx(() -> {
                    final var status = (Label) scene.lookup("#code-sources-status");
                    assertEquals("Fontes parciais", status.getText());
                    assertFalse(status.isWrapText());
                    assertTrue(
                            status.getAccessibleText()
                                    .contains("Algumas fontes do projeto estão indisponíveis."));
                    assertTrue(status.getAccessibleText().contains("optional"));
                    assertEquals(status.getAccessibleText(), status.getTooltip().getText());
                    tree.getSelectionModel().select(fileRow(tree, "helper.pbs").getIndex());
                    final var footer = codeFooter(scene);
                    assertTrue(footer.getText().startsWith("support/combat/helper.pbs"));
                    assertTrue(footer.getAccessibleText().contains("Grupo combat"));
                    assertTrue(
                            footer.getAccessibleText().contains("Alvo de teste checks · Suporte"));
                    assertEquals(footer.getAccessibleText(), footer.getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertNull(scene.lookup("#code-file-selection"));
                    return null;
                });
                capture(h.stage, "code-footer-solution-partial-light-150-pt");
                final var columns = fx(() -> (SplitPane) scene.lookup("#code-split"));
                final var proportions = fx(columns::getDividerPositions);
                try {
                    fx(() -> {
                        columns.setDividerPosition(0, .48);
                        return null;
                    });
                    capture(h.stage, "code-footer-solution-partial-wide-light-150-pt");
                } finally {
                    fx(() -> {
                        columns.setDividerPositions(proportions);
                        return null;
                    });
                }

                fire(h.stage, "code-show-sources");
                assertSame(filesFilter, fx(() -> scene.lookup("#code-sources-filter")));
                assertEquals("src/combat/hit.pbs", fx(filesFilter::getText));
                assertEquals("src/combat/hit.pbs · Arquivo", fx(() -> codeFooter(scene).getText()));
                fire(h.stage, "code-show-solution");
                assertSame(filter, fx(() -> scene.lookup("#code-sources-filter")));
                assertTrue(
                        fx(() ->
                                codeFooter(scene)
                                        .getText()
                                        .startsWith("support/combat/helper.pbs")));
                assertArrayEquals(originalManifest, Files.readAllBytes(manifest));
                assertEquals("// source kept", Files.readString(module.resolve("hit.pbs")));
                try (var outputs = Files.list(first.rootPath().resolve("build"))) {
                    assertTrue(outputs.findAny().isEmpty());
                }

                nextHold.set(closing);
                fire(h.stage, "code-solution-refresh");
                assertTrue(closing.started().await(5, TimeUnit.SECONDS));
                closeProject(h);
                assertTrue(closing.cancellation().get().getAsBoolean());
                open(h, second);
                showCodeDividers(h.stage);
                closing.release().countDown();
                assertTrue(closing.returned().await(5, TimeUnit.SECONDS));
                await(() ->
                        fx(() ->
                                h.stage.getScene().lookup("#code-sources-filter")
                                        instanceof TextField));
                fx(() -> {
                    final var otherScene = h.stage.getScene();
                    final var otherFilter = (TextField) otherScene.lookup("#code-sources-filter");
                    assertNotSame(filter, otherFilter);
                    otherFilter.setText("second-only");
                    return null;
                });
                await(() ->
                        fx(() ->
                                hasSourceRow(
                                        (TreeView<?>)
                                                h.stage.getScene().lookup("#code-sources-tree"),
                                        "src/second-only.pbs")));
                fx(() -> {
                    final var otherScene = h.stage.getScene();
                    final var otherTree = (TreeView<?>) otherScene.lookup("#code-sources-tree");
                    assertFalse(hasSourceRow(otherTree, "Solution second"));
                    assertTrue(codeFooter(otherScene).getText().contains("Solution second"));
                    otherTree
                            .getSelectionModel()
                            .select(fileRow(otherTree, "src/second-only.pbs").getIndex());
                    assertTrue(codeFooter(otherScene).getText().startsWith("src/second-only.pbs"));
                    assertTrue(
                            codeFooter(otherScene)
                                    .getAccessibleText()
                                    .contains("Fontes sem grupo"));
                    assertFalse(
                            codeFooter(otherScene).getAccessibleText().contains("Solution first"));
                    return null;
                });
            } finally {
                older.release().countDown();
                closing.release().countDown();
            }
        }
    }

    private static <T> void selectSourceRoot(TreeView<T> tree, int index) {
        tree.getSelectionModel().select(tree.getRoot().getChildren().get(index));
    }
}
