package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.Region;
import javafx.scene.shape.Polygon;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectLanguageService;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.LspLifecyclePort;
import p.studio.ui.javafx.appearance.EditorTypeface;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.i18n.StudioLanguage;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

@Tag("integration")
class StudioDocumentAccessDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeOpensEditableProjectAndProtectedInstalledDocuments() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Source consultation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var other = catalog.createProject(new ProjectCreationRequest("Other consultation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var projectSource = ref.rootPath().resolve("src/main.pbs");
        var projectText = "// project consultation\n// preserve the caret and this line\n";
        Files.writeString(projectSource, projectText);
        var managed = ref.rootPath().resolve("prometeu.json");
        var manifestBytes = Files.readAllBytes(managed);
        var binary = ref.rootPath().resolve("raw.bin");
        var invalid = ref.rootPath().resolve("invalid.txt");
        var missing = ref.rootPath().resolve("missing.txt");
        var longName = "a-deliberately-long-document-name-that-must-not-change-project-tab-widths.txt";
        Files.writeString(ref.rootPath().resolve(longName), "Long-name geometry fixture");
        Files.write(binary, new byte[] {0, 1, 2});
        Files.write(invalid, new byte[] {(byte) 0xc3, 0x28});
        Files.writeString(missing, "removed after Files lists this path");
        var lspOperations = new AtomicInteger();
        var lsp = new LspLifecyclePort() {
            public void boot(ProjectReference project) {}
            public void shutdown(ProjectReference project) {}
            @Override public ProjectLanguageService language(ProjectReference project) {
                return new ProjectLanguageService() {
                    @Override public CompletionStage<Result> query(Request request) {
                        lspOperations.incrementAndGet();
                        return CompletableFuture.completedFuture(new Result(Map.of()));
                    }
                    @Override public void closeDocument(String uri) { lspOperations.incrementAndGet(); }
                };
            }
        };

        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     states, setups, lsp, new ProjectAccessRegistry(),
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            var solutionLeaf = selectDocumentLeaf(solution, "main.pbs");
            var workspaceTabs = fx(() -> projectTabGeometry(h.stage));
            assertNull(fx(() -> openDocumentTabs(h.stage)), "Selection alone must not open the editor");
            assertTrue(fx(() -> h.stage.getScene().lookup("#code-command-bar")
                    .lookup("#code-reveal-source").isDisabled()));
            fx(() -> { enterSource(solution); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
            var editor = fx(() -> {
                var active = activeDocumentEditor(h.stage);
                assertEquals(projectText, editorText(active));
                assertTrue((Boolean) editorCall(active, "isEditable"));
                selectEditorRange(active, 2, 12);
                assertEquals("Project / src/main.pbs", documentLocation(h.stage));
                assertTrue(codeFooter(h.stage.getScene()).getText().startsWith("Project / src/main.pbs"));
                assertFalse(codeFooter(h.stage.getScene()).getText().contains("Read only"));
                assertCentralToolbar(h.stage.getScene(), true);
                assertTrue(solutionLeaf.getAccessibleText().contains("src/main.pbs"));
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                return active;
            });
            capture(h.stage, "code-open-project-editable-dark");
            fx(() -> {
                var base = renderedCodeFont(h.stage, editor);
                scrollCodeFont(editor, 80);
                assertEquals(1.21, h.window.projectSession().projectLocalStudioState().codeEditorState().fontScale(), .001);
                assertEquals(base * 1.21, renderedCodeFont(h.stage, editor), .1);
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertEquals(12, editorCall(editor, "getCaretPosition"));
                assertEquals(2, editorCall(editor, "getAnchor"));
                return null;
            });

            fx(() -> { h.window.openPreferences(); return null; });
            var fonts = settings();
            fx(() -> {
                editorTypefaceControl(fonts).getSelectionModel().select(EditorTypeface.JETBRAINS);
                return null;
            });
            fire(fonts, "settings-apply");
            await(() -> fx(() -> !fonts.isShowing()
                    && renderedCodeFamily(h.stage, editor).equals(EditorTypeface.JETBRAINS.family())));

            filterDocumentTree(solution, "source excluded by the current filter");
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, solution, "src/main.pbs", editor, 12, 2, 1, true);
            capture(h.stage, "code-reveal-solution-dark");

            fire(h.stage, "code-show-sources");
            var files = awaitDocumentTree(h, "code-sources-tree", "files");
            var fileLeaf = selectDocumentLeaf(files, "main.pbs");
            fx(() -> { doubleClickSource(fileLeaf); return null; });
            await(() -> fx(() -> h.stage.getScene().getFocusOwner() == editor));
            fx(() -> {
                assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                assertEquals(12, editorCall(editor, "getCaretPosition"));
                assertEquals(2, editorCall(editor, "getAnchor"));
                assertTrue((Boolean) editorCall(editor, "isEditable"));
                return null;
            });

            selectDocumentLeaf(files, longName);
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> activeDocumentIs(h.stage, longName, "Project /")));
            fx(() -> {
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                closeActiveDocument(h.stage);
                return null;
            });
            assertEquals(workspaceTabs, fx(() -> projectTabGeometry(h.stage)));

            var failureViewport = fx(() -> editor.getParent().localToScene(editor.getParent().getLayoutBounds()));
            for (var failure : Map.of("raw.bin", "unsupported characters",
                    "invalid.txt", "valid UTF-8", "missing.txt", "no longer available").entrySet()) {
                selectDocumentLeaf(files, failure.getKey());
                if (failure.getKey().equals("missing.txt")) {
                    Files.delete(missing);
                }
                fx(() -> { enterSource(files); return null; });
                await(() -> fx(() -> documentNoticeContains(h.stage, failure.getValue())));
                fx(() -> {
                    h.stage.getScene().getRoot().layout();
                    assertEquals(1, openDocumentTabs(h.stage).getTabs().size());
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertEquals(failureViewport, editor.getParent().localToScene(editor.getParent().getLayoutBounds()));
                    assertNull(h.stage.getScene().lookup("#code-documents-notice"));
                    assertEquals(projectText, editorText(editor));
                    assertEquals(12, editorCall(editor, "getCaretPosition"));
                    return null;
                });
            }

            selectDocumentLeaf(files, "prometeu.json");
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> activeDocumentIs(h.stage, "prometeu.json", "Read only")));
            fx(() -> {
                assertTrue(documentLocation(h.stage).startsWith("Studio-managed / "));
                assertEditorResistsPaste(activeDocumentEditor(h.stage), new String(manifestBytes,
                        java.nio.charset.StandardCharsets.UTF_8));
                return null;
            });

            var managedEditor = fx(() -> activeDocumentEditor(h.stage));
            fire(h.stage, "code-show-solution");
            awaitDocumentTree(h, "code-sources-tree", "solution");
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, files, "prometeu.json", managedEditor, 0, 0, 2, false);
            assertTrue(fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-sources")).isSelected()));
            capture(h.stage, "code-reveal-files-dark");

            var installed = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            filterDocumentTree(installed, "SDK/gfx");
            var sdkLeaf = selectDocumentLeafInFilteredTree(installed, "main.pbs");
            fx(() -> { doubleClickSource(sdkLeaf); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                    && visibleInWindow(activeDocumentEditor(h.stage))));
            var sdkText = installedResource("sdk/gfx/main.pbs");
            assertTrue(sdkText.contains("declare host LowGfx"));
            fx(() -> {
                assertTrue(activeDocumentIs(h.stage, "main.pbs", "Read only"));
                var tabs = openDocumentTabs(h.stage);
                assertEquals(3, tabs.getTabs().size());
                var homonyms = tabs.getTabs().stream().filter(tab -> tab.getText().equals("main.pbs")).toList();
                assertEquals(2, homonyms.size());
                assertEquals(List.of("Project / src/main.pbs", "SDK / gfx/main.pbs · Read only"),
                        homonyms.stream().map(tab -> tab.getTooltip().getText()).toList());
                assertEquals(workspaceTabs, projectTabGeometry(h.stage));
                assertDocumentHeaderOwnership(tabs);
                assertEditorResistsPaste(activeDocumentEditor(h.stage), sdkText);
                assertEquals(16.5 * .93 * 1.21, renderedCodeFont(h.stage, activeDocumentEditor(h.stage)), .15);
                return null;
            });
            capture(h.stage, "code-open-sdk-dark");
            var sdkEditor = fx(() -> {
                var active = activeDocumentEditor(h.stage);
                selectEditorRange(active, 3, 10);
                return active;
            });
            filterDocumentTree(installed, "Core/color");
            fire(h.stage, "code-show-dependencies");
            assertNull(fx(() -> h.stage.getScene().lookup("#code-bundled-sources-tree")));
            fire(h.stage, "code-reveal-source");
            assertSourceRevealed(h, installed, "SDK/gfx/main.pbs", sdkEditor, 10, 3, 3, false);
            capture(h.stage, "code-reveal-dependencies-sdk-dark");

            changeFilesAppearance(h, Theme.LIGHT, 1.5);
            changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
            var columns = fx(() -> (SplitPane) h.stage.getScene().lookup("#code-split"));
            var sidebar = fx(() -> (SplitPane) h.stage.getScene().lookup("#code-sidebar"));
            var originalColumns = fx(columns::getDividerPositions);
            var originalSidebar = fx(sidebar::getDividerPositions);
            try {
                fx(() -> {
                    columns.setDividerPosition(0, .35);
                    sidebar.setDividerPosition(0, .35);
                    return null;
                });
                var enlargedWorkspaceTabs = fx(() -> projectTabGeometry(h.stage));
                filterDocumentTree(installed, "Core/color");
                await(() -> fx(() -> {
                    if (!hasSourceRow(installed, "mod.barrel")) {
                        return false;
                    }
                    var cell = fileRow(installed, "mod.barrel");
                    var clip = installed.lookup(".clipped-container");
                    return cell.isVisible() && clip != null && clip.getClip() != null
                            && cell.localToScene(cell.getBoundsInLocal())
                                    .intersects(clip.localToScene(clip.getClip().getBoundsInParent()));
                }));
                selectDocumentLeafInFilteredTree(installed, "mod.barrel");
                fx(() -> { enterSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("Core / color/mod.barrel")
                        && visibleInWindow(activeDocumentEditor(h.stage))));
                var coreText = installedResource("core/color/mod.barrel");
                assertTrue(coreText.contains("pub struct Color;"));
                fx(() -> {
                    assertEquals(4, openDocumentTabs(h.stage).getTabs().size());
                    var coreEditor = activeDocumentEditor(h.stage);
                    assertSame(coreEditor, h.stage.getScene().getFocusOwner());
                    assertEditorResistsPaste(coreEditor, coreText);
                    assertTrue(activeDocumentIs(h.stage, "mod.barrel", "Somente leitura"));
                    assertEquals(enlargedWorkspaceTabs, projectTabGeometry(h.stage));
                    assertDocumentHeaderOwnership(openDocumentTabs(h.stage));
                    closeActiveDocument(h.stage);
                    assertEquals(3, openDocumentTabs(h.stage).getTabs().size());
                    return null;
                });
                assertEquals(enlargedWorkspaceTabs, fx(() -> projectTabGeometry(h.stage)));
                // Reopen explicitly after exercising the close path for the LSP spy.
                fx(() -> { enterSource(installed); return null; });
                await(() -> fx(() -> documentLocation(h.stage).equals("Core / color/mod.barrel")
                        && visibleInWindow(activeDocumentEditor(h.stage))));
                capture(h.stage, "code-open-core-light-150-pt-adjusted-dependencies");
                var coreEditor = fx(() -> activeDocumentEditor(h.stage));
                filterDocumentTree(installed, "SDK/gfx");
                fire(h.stage, "code-reveal-source");
                assertSourceRevealed(h, installed, "Core/color/mod.barrel", coreEditor, 0, 0, 4, false);
                capture(h.stage, "code-reveal-dependencies-core-light-150-pt");
            } finally {
                fx(() -> {
                    columns.setDividerPositions(originalColumns);
                    sidebar.setDividerPositions(originalSidebar);
                    return null;
                });
            }
            closeProject(h);
            assertRestoredConsultationTabs(h, states, ref, other);
        }
        assertEquals(0, lspOperations.get());
        assertEquals(projectText, Files.readString(projectSource));
        assertArrayEquals(manifestBytes, Files.readAllBytes(managed));
        assertArrayEquals(new byte[] {0, 1, 2}, Files.readAllBytes(binary));
        assertArrayEquals(new byte[] {(byte) 0xc3, 0x28}, Files.readAllBytes(invalid));
        assertFalse(Files.exists(missing));
    }

    private static void assertRestoredConsultationTabs(Harness h, ProjectLocalStudioStateStore states,
                                                       ProjectReference first, ProjectReference other) throws Exception {
        var previous = states.load(first);
        var saved = previous.codeDocumentsState();
        assertEquals(1.21, previous.codeEditorState().fontScale(), .001);
        assertEquals(List.of(CodeDocumentRef.Kind.SOLUTION, CodeDocumentRef.Kind.FILE,
                CodeDocumentRef.Kind.INSTALLED, CodeDocumentRef.Kind.INSTALLED),
                saved.ordered().stream().map(CodeDocumentRef::kind).toList());
        assertEquals(saved.ordered().getLast(), saved.active());
        var augmented = new ArrayList<>(saved.ordered());
        var missing = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "missing.txt");
        augmented.add(2, missing);
        for (int index = 0; index < 8; index++) {
            var name = "saved-" + index + ".txt";
            Files.writeString(first.rootPath().resolve(name), "Current " + name);
            augmented.add(new CodeDocumentRef(CodeDocumentRef.Kind.FILE, name));
        }
        var state = new CodeDocumentsState(augmented, saved.active());
        states.save(first, previous.withCodeDocumentsState(state));

        openCode(h, other);
        fx(() -> {
            assertNull(openDocumentTabs(h.stage));
            assertEquals(CodeDocumentsState.DEFAULT, h.window.projectSession().projectLocalStudioState().codeDocumentsState());
            assertEquals(CodeEditorState.DEFAULT, h.window.projectSession().projectLocalStudioState().codeEditorState());
            return null;
        });
        closeProject(h);

        openCode(h, first);
        var source = "Core / color/mod.barrel";
        await(() -> fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            return tabs != null && tabs.getTabs().size() == 12 && documentLocation(h.stage).equals(source)
                    && visibleInWindow(activeDocumentEditor(h.stage));
        }));
        fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            var expected = new ArrayList<>(List.of("main.pbs", "prometeu.json", "main.pbs", "mod.barrel"));
            for (int index = 0; index < 8; index++) {
                expected.add("saved-" + index + ".txt");
            }
            assertEquals(expected, tabs.getTabs().stream().map(Tab::getText).toList());
            assertEquals(installedResource("core/color/mod.barrel"), editorText(activeDocumentEditor(h.stage)));
            assertEquals(previous.codeEditorState(), h.window.projectSession().projectLocalStudioState().codeEditorState());
            assertEquals(16.5 * 1.5 * .93 * 1.21, renderedCodeFont(h.stage, activeDocumentEditor(h.stage)), .15);
            assertEquals(EditorTypeface.JETBRAINS.family(), renderedCodeFamily(h.stage, activeDocumentEditor(h.stage)));
            assertNotSame(activeDocumentEditor(h.stage), h.stage.getScene().getFocusOwner());
            assertTrue(documentNoticeContains(h.stage, "reopen")
                    || documentNoticeContains(h.stage, "reabertas"));
            assertEquals(state, h.window.projectSession().projectLocalStudioState().codeDocumentsState());
            return null;
        });
        capture(h.stage, "code-zoom-restored-core-light-150-pt");
        fx(() -> {
            var tabs = openDocumentTabs(h.stage);
            tabs.getSelectionModel().select(2);
            assertEquals("SDK / gfx/main.pbs", documentLocation(h.stage));
            assertEquals(installedResource("sdk/gfx/main.pbs"), editorText(activeDocumentEditor(h.stage)));
            assertFalse((Boolean) editorCall(activeDocumentEditor(h.stage), "isEditable"));
            tabs.getSelectionModel().select(3);
            assertFalse((Boolean) editorCall(activeDocumentEditor(h.stage), "isEditable"));
            return null;
        });
        var closed = fx(() -> {
            scrollCodeFont(activeDocumentEditor(h.stage), -40);
            assertEquals(1.1, h.window.projectSession().projectLocalStudioState().codeEditorState().fontScale(), .001);
            assertEquals(previous.codeEditorState(), states.load(first).codeEditorState());
            chooseDocumentMenuItem(h.stage, "code-move-tab-left");
            var moved = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
            assertEquals(saved.active(), moved.ordered().get(3));
            assertEquals(missing, moved.ordered().get(2));
            assertEquals(saved.active(), moved.active());
            closeActiveDocument(h.stage);
            var latest = h.window.projectSession().projectLocalStudioState().codeDocumentsState();
            assertFalse(latest.ordered().contains(saved.active()));
            assertTrue(latest.ordered().contains(missing));
            assertEquals(state, states.load(first).codeDocumentsState());
            h.window.requestCloseProject();
            return latest;
        });
        await(() -> fx(() -> h.window.projectSession() == null));
        assertEquals(closed, states.load(first).codeDocumentsState());
        assertEquals(1.1, states.load(first).codeEditorState().fontScale(), .001);
        assertEquals(CodeDocumentsState.DEFAULT, states.load(other).codeDocumentsState());
        assertEquals(CodeEditorState.DEFAULT, states.load(other).codeEditorState());
    }

    private static double renderedCodeFont(Stage stage, Node editor) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        return editor.lookupAll(".paragraph-text .text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast).findFirst().orElseThrow().getFont().getSize();
    }

    private record ProjectTabGeometry(double minWidth, double maxWidth, List<Bounds> headers) {}

    private static ProjectTabGeometry projectTabGeometry(Stage stage) {
        var scene = stage.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var tabs = (TabPane) scene.lookup("#project-tabs");
        var headers = nativeTabHeaders(tabs);
        assertEquals(5, headers.size());
        assertTrue(headers.stream().allMatch(header -> header.getShape() instanceof Polygon));
        var bounds = headers.stream().map(header -> header.localToScene(header.getLayoutBounds())).toList();
        return new ProjectTabGeometry(tabs.getTabMinWidth(), tabs.getTabMaxWidth(), bounds);
    }

    private static void assertDocumentHeaderOwnership(TabPane tabs) {
        tabs.getScene().getRoot().applyCss();
        tabs.getScene().getRoot().layout();
        var headers = nativeTabHeaders(tabs);
        assertEquals(tabs.getTabs().size(), headers.size());
        assertTrue(headers.stream().noneMatch(header -> header.getShape() instanceof Polygon),
                "Workspace tab geometry must not be applied to document headers");
        double width = headers.getFirst().getWidth();
        assertTrue(width > 0);
        for (var header : headers) {
            assertEquals(width, header.getWidth(), .01, header.getId());
        }
    }

    private static List<Region> nativeTabHeaders(TabPane tabs) {
        var area = (Parent) tabs.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("tab-header-area")).findFirst().orElseThrow();
        var region = (Parent) area.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("headers-region")).findFirst().orElseThrow();
        return region.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("tab")).map(Region.class::cast).toList();
    }
}
