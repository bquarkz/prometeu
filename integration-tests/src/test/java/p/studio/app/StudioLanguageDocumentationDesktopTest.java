package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectTarget;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.ui.javafx.appearance.EditorTypeface;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.i18n.StudioLanguage;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

@Tag("integration")
class StudioLanguageDocumentationDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void builtinDocumentationHoverFollowsStudioLanguage() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Localized hover", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        String text = "import { Color } from @core:color;\nfn bad() -> int { return true; }\nfn localExample() -> int { let local: int = 1; return local; }\n"
                + "[Doc(markdown = \"\"\"" + "long ".repeat(900) + "end-marker-visible\"\"\")] fn lengthy() -> int { return 1; }\n"
                + "[Frame] fn frame() -> void { Color.rgb(1, 2, 3); }\n";
        Files.writeString(ref.rootPath().resolve("src/main.pbs"), text);
        Files.writeString(ref.rootPath().resolve("src/mod.barrel"), "pub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "main.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /") && hasSemanticText(activeDocumentEditor(h.stage))));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fire(h.stage, "code-show-problems");
            await(() -> fx(() -> problemRowContains(h.stage, "The return value of 'Color.rgb' is unused")));
            await(() -> fx(() -> problemRowContains(h.stage, "Returned value does not match the declared result type")));
            fx(() -> { sendLanguageHover(editor, text.indexOf("rgb(")); return null; });
            await(() -> fx(() -> markdownHoverContains("opaque color")));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> problemRowContains(h.stage, "O valor de retorno de 'Color.rgb' não é utilizado")));
            await(() -> fx(() -> problemRowContains(h.stage, "O valor retornado não corresponde ao tipo de retorno declarado")));
            assertTrue(fx(() -> problemRowContains(h.stage, "W_SEM_IGNORED_VALUE")));
            fx(() -> { sendLanguageHover(editor, text.indexOf("rgb(")); return null; });
            await(() -> fx(() -> markdownHoverContains("cor opaca") && markdownHoverContains("rgb(")));
            fx(() -> {
                int declaration = text.indexOf("bad()");
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(declaration, declaration);
                javafx.event.Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                ((Button) h.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                int usage = text.indexOf("return local;") + "return ".length();
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(usage, usage);
                javafx.event.Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")
                    && !helperContains("Documentação indisponível:")));
            fx(() -> { h.window.openPreferences(); return null; });
            var englishLocal = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) englishLocal.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(englishLocal, "settings-apply");
            await(() -> fx(() -> helperContains("This symbol has no documentation.")));
            fx(() -> { h.window.openPreferences(); return null; });
            var portugueseLocal = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) portugueseLocal.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(portugueseLocal, "settings-apply");
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                var area = (org.fxmisc.richtext.CodeArea) editor;
                int rgb = text.indexOf("rgb(");
                area.selectRange(rgb, rgb);
                javafx.event.Event.fireEvent(area, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1,
                        false, false, false, false));
                return null;
            });
            await(() -> fx(() -> helperContains("cor opaca")));
            fx(() -> {
                var area = (org.fxmisc.richtext.CodeArea) editor;
                int caret = text.indexOf("bad()");
                area.selectRange(caret, caret);
                ((Button) h.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                int rgb = text.indexOf("rgb(");
                var bounds = area.getCharacterBoundsOnScreen(rgb, rgb + 1).orElseThrow();
                double screenX = bounds.getMinX() + bounds.getWidth() / 2;
                double screenY = bounds.getMinY() + bounds.getHeight() / 2;
                var local = area.screenToLocal(screenX, screenY);
                javafx.event.Event.fireEvent(area, new MouseEvent(MouseEvent.MOUSE_PRESSED,
                        local.getX(), local.getY(), screenX, screenY, MouseButton.PRIMARY, 1,
                        false, false, true, false, true, false, false, false, false, false, null));
                return null;
            });
            await(() -> fx(() -> helperContains("cor opaca")));
            assertEquals(text.indexOf("bad()"), fx(() -> ((org.fxmisc.richtext.CodeArea) editor).getCaretPosition()));
            fx(() -> { sendLanguageHover(editor, text.indexOf("lengthy()")); return null; });
            await(() -> fx(() -> helperContains("end-marker-visible")));
        }
    }

    private static boolean problemRowContains(Stage stage, String text) {
        var list = stage.getScene().lookup("#code-problems-list");
        return list != null && list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                .map(ListCell.class::cast).filter(cell -> !cell.isEmpty())
                .map(ListCell::getAccessibleText).filter(Objects::nonNull).anyMatch(value -> value.contains(text));
    }

    private static boolean markdownHoverContains(String text) {
        return Window.getWindows().stream().filter(Window::isShowing).map(Window::getScene).filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-language-hover")).filter(Objects::nonNull)
                .anyMatch(node -> node.lookupAll(".markdown-text").stream().filter(Text.class::isInstance)
                        .map(Text.class::cast).map(Text::getText).collect(java.util.stream.Collectors.joining()).contains(text));
    }

    @Test void standaloneLibraryHelpFollowsStudioLanguage() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Library help", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            fire(h.stage, "code-show-right-top");
            await(() -> fx(() -> {
                var sdk = (ToggleButton) h.stage.getScene().lookup("#code-documentation-group-sdk");
                if (sdk == null) return false;
                sdk.fire();
                return true;
            }));
            await(() -> fx(() -> {
                var scene = h.stage.getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var groups = (javafx.scene.layout.VBox) scene.lookup("#code-documentation-groups");
                var list = (ListView<?>) groups.lookup("#code-documentation-learn");
                var project = (ToggleButton) groups.lookup("#code-documentation-group-project");
                assertTrue(list.getItems().stream().anyMatch(item -> item.toString().startsWith("Assets.load ")));
                assertTrue(list.getItems().stream().anyMatch(item -> item.toString().strip().matches("Assets\\s+— sdk")));
                var projectBounds = project.localToScene(project.getLayoutBounds());
                var panelBounds = groups.localToScene(groups.getLayoutBounds());
                assertEquals(panelBounds.getMaxY(), projectBounds.getMaxY(), 5,
                        "A long SDK list should fill the panel above the Core and Project folders");
                project.fire();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var projectList = (ListView<?>) scene.lookup("#code-documentation-learn");
                assertTrue(projectList.getItems().isEmpty());
                return true;
            }));
            await(() -> fx(() -> {
                var core = (ToggleButton) h.stage.getScene().lookup("#code-documentation-group-core");
                if (core == null) return false;
                core.fire();
                return true;
            }));
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-learn");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("Color"));
            }));
            fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-learn");
                assertTrue(list.getItems().stream().noneMatch(item -> item.toString().contains("Mixing colors")));
                var tabs = (TabPane) h.stage.getScene().lookup("#code-documentation-tabs");
                tabs.getSelectionModel().select(tabs.getTabs().stream()
                        .filter(tab -> tab.getId().equals("code-documentation-trails-tab")).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-trails");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("Mixing colors"));
            }));
            fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-documentation-trails");
                for (int i = 0; i < list.getItems().size(); i++) {
                    if (list.getItems().get(i).toString().contains("Mixing colors")) {
                        list.getSelectionModel().select(i);
                        javafx.event.Event.fireEvent(list, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                                false, false, false, false));
                        break;
                    }
                }
                return null;
            });
            await(() -> fx(() -> helperContains("Mixing colors")));
            fx(() -> { h.window.openPreferences(); return null; });
            var preferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE); return null; });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> helperContains("Misturando cores")));
            fx(() -> { h.window.openPreferences(); return null; });
            var english = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) english.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(english, "settings-apply");
            await(() -> fx(() -> helperContains("Mixing colors")));
        }
    }

    private static boolean helperContains(String text) {
        return Window.getWindows().stream().filter(Window::isShowing).map(Window::getScene).filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-right-top")).filter(Objects::nonNull)
                .anyMatch(node -> node.lookupAll(".markdown-text").stream().filter(Text.class::isInstance)
                        .map(Text.class::cast).map(Text::getText).collect(java.util.stream.Collectors.joining()).contains(text));
    }

    @Test void codePresentsStaticAndProjectLanguageAssistanceForEditAndConsultation() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = catalog.createProject(new ProjectCreationRequest("Language presentation", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var contents = new LinkedHashMap<String, String>();
        contents.put("settings.JSON", "{\"color\": \"green\", \"size\": 4, \"enabled\": true}\n");
        contents.put("events.ndjson", "{\"name\": \"first\"}\r\n{\"name\": \"second\"}\r");
        contents.put("README.md", "# Read-only sources\n\nUse **colors**, `fields` and [links](https://example.test).\n");
        for (var entry : contents.entrySet()) {
            Files.writeString(ref.rootPath().resolve(entry.getKey()), entry.getValue());
        }
        Files.writeString(ref.rootPath().resolve("plain.txt"), "plain fallback");
        var code = "fn helper() -> int { let _note = \"theme\"; return 1; }\n"
                + "fn main() -> int { return helper() + missing; }\n"
                + "[Frame] fn frame() -> void {}\n// canonical theme\n";
        Files.writeString(ref.rootPath().resolve("src/main.pbs"), code);
        Files.writeString(ref.rootPath().resolve("src/mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\npub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var language = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, language, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            openCode(h, ref);
            fire(h.stage, "code-show-problems");
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "plain.txt");
            await(() -> fx(() -> activeDocumentReady(h.stage, "plain.txt", "Project /")));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                assertEquals("plain fallback", editorText(editor));
                assertTrue(codeStylesAt(editor, 0).isEmpty());
                assertNull(h.stage.getScene().lookup("#code-document-preparation"));
                return null;
            });
            for (var entry : contents.entrySet()) {
                var name = entry.getKey();
                boolean markdown = name.endsWith(".md");
                boolean mixed = name.endsWith(".ndjson");
                var palette = markdown ? "code-token-heading" : "code-token-property";
                var initial = firstTabStyles(h.stage, name, markdown ? 0 : 1);
                openDocumentLeaf(files, name);
                assertTrue(initial.get(10, TimeUnit.SECONDS).contains(palette));
                await(() -> fx(() -> activeDocumentReady(h.stage, name, mixed ? "mixed line endings" : "Project /")
                        && activeDocumentEditor(h.stage).lookup("." + palette) != null));
                fx(() -> {
                    var editor = activeDocumentEditor(h.stage);
                    assertEquals(entry.getValue().replace("\r\n", "\n").replace('\r', '\n'), editorText(editor));
                    assertEquals(!mixed, editorCall(editor, "isEditable"));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    assertNull(h.stage.getScene().lookup("#code-language-diagnostics"));
                    assertEquals("Diagnostics unavailable", diagnosticsLabel(h.stage).getText());
                    var accessLabel = (Label) h.stage.getScene().lookup("#code-document-access");
                    assertTrue(accessLabel.getText().startsWith(markdown ? "Markdown" : "JSON"));
                    assertDistinctTokenPaint(editor, palette);
                    return null;
                });
                if (!name.endsWith(".ndjson")) {
                    capture(h.stage, markdown ? "code-language-markdown-dark" : "code-language-json-dark");
                }
                if (markdown) {
                    var editor = fx(() -> activeDocumentEditor(h.stage));
                    fx(() -> {
                        replaceEditorText(editor, 0, 2, "");
                        return null;
                    });
                    await(() -> fx(() -> !codeStylesAt(editor, 0).contains("code-token-heading")));
                    fx(() -> {
                        editorCall(editor, "undo");
                        return null;
                    });
                    await(() -> fx(() -> codeStylesAt(editor, 0).contains("code-token-heading")));
                }
            }

            openDocumentLeaf(files, "main.pbs");
            await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "Project /")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            var editor = fx(() -> {
                var current = activeDocumentEditor(h.stage);
                assertEquals(code, editorText(current));
                assertFalse((Boolean) editorCall(current, "isUndoAvailable"));
                var scene = h.stage.getScene();
                assertNull(scene.lookup("#code-language-diagnostics"));
                assertTrue(((ToggleButton) scene.lookup("#code-show-problems")).getAccessibleText().contains("1"));
                var list = (ListView<?>) scene.lookup("#code-problems-list");
                assertEquals(1, list.getItems().size());
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var row = list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast).filter(cell -> !cell.isEmpty())
                        .findFirst().orElseThrow();
                assertTrue(row.getAccessibleText().contains("src/main.pbs:2:27"), row.getAccessibleText());
                assertTrue(row.getAccessibleText().contains("Error · Returned value does not match the declared result type"),
                        row.getAccessibleText());
                assertTrue(row.getAccessibleText().lines().findFirst().orElseThrow().contains(" · "), "Diagnostic code is shown");
                row.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                        false, false, false, false, false, false, false, false, false, true, null));
                assertEquals("helper() + missing", editorCall(current, "getSelectedText"));
                selectEditorRange(current, 2, 8);
                list.getSelectionModel().clearAndSelect(0);
                list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                        false, false, false, false));
                assertEquals("helper() + missing", editorCall(current, "getSelectedText"));
                assertTrue((Boolean) editorCall(current, "isEditable"));
                selectEditorRange(current, 2, 8);
                assertNotNull(current.lookup(".code-diagnostic-error"));
                assertTrue(semanticPaints(current).size() > 1, semanticPaints(current).toString());
                selectEditorRange(current, 0, 2);
                assertEditorPalette(current, "#d9e2ec", "#2f3f5b", "#6b7f99");
                assertTokenPaint(current, "// canonical theme", "#8b949e");
                assertTokenPaint(current, "fn", "#7fb8ff");
                assertTokenPaint(current, "\"theme\"", "#d8b86a");
                assertTrue(semanticPaints(current).contains(javafx.scene.paint.Color.web("#8fd9ac")));
                assertEquals(EditorTypeface.DEPARTURE.family(), renderedCodeFamily(h.stage, current));
                selectEditorRange(current, 2, 8);
                return current;
            });
            assertLanguageHover(h.stage, editor, code.indexOf("helper"), "helper");
            fx(() -> {
                var paragraph = editor.lookupAll(".paragraph-text").stream()
                        .filter(javafx.scene.text.TextFlow.class::isInstance)
                        .map(javafx.scene.text.TextFlow.class::cast)
                        .filter(flow -> flow.prefWidth(-1) > 80).findFirst().orElseThrow();
                paragraph.resize(20, paragraph.getHeight());
                ((javafx.scene.Parent) editor).requestLayout();
                return null;
            });
            await(() -> fx(() -> {
                try { assertEditorParagraphLayout(editor); return true; }
                catch (AssertionError notLaidOutYet) { return false; }
            }));
            capture(h.stage, "code-pbs-theme-diagnostic-dark");
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));
            fx(() -> {
                var folder = fileRow(files, "src");
                assertTrue(visibleStatuses(folder).contains("error"));
                assertTrue(folder.getAccessibleText().contains("Descendant errors in last analysis: 1"));
                return null;
            });
            fire(h.stage, "code-show-solution");
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            filterDocumentTree(solution, "main.pbs");
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", true)));
            fx(() -> {
                assertEquals(2, editorCall(editor, "getAnchor"));
                assertEquals(8, editorCall(editor, "getCaretPosition"));
                replaceEditorText(editor, 0, code.length(), "// shifted draft\n" + code.replace(" + missing", ""));
                assertFalse(hasLanguageHover(h.stage, "helper"));
                return null;
            });
            await(() -> fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-problems"))
                    .getAccessibleText().equals("Problems: 0")));
            var cleanDraft = fx(() -> editorText(editor));
            var malformedFor = cleanDraft + "\nfn loop() {\n    for i: int from 0 : 4 { }\n}\n";
            fx(() -> { replaceEditorText(editor, 0, cleanDraft.length(), malformedFor); return null; });
            await(() -> fx(() -> {
                var list = (ListView<?>) h.stage.getScene().lookup("#code-problems-list");
                return list != null && list.getItems().stream().anyMatch(item -> item.toString().contains("E_PARSE_INVALID_FOR_FORM"));
            }));
            fx(() -> { replaceEditorText(editor, 0, malformedFor.length(), cleanDraft); return null; });
            await(() -> fx(() -> codeProblemsCount(h.stage, 0)));
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", false)));
            assertSame(files, showFilesForOpening(h));
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));
            assertLanguageHover(h.stage, editor, fx(() -> editorText(editor).indexOf("helper")), "helper");
            assertEquals(code, Files.readString(ref.rootPath().resolve("src/main.pbs")));
            fx(() -> {
                clearLanguageHover(editor);
                editorCall(editor, "undo");
                return null;
            });
            await(() -> fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-problems"))
                    .getAccessibleText().equals("Problems: 1")));
            openDocumentLeaf(files, "plain.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "plain.txt", "Project /")));
            filterDocumentTree(files, "main.pbs");
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", true)));

            fire(h.stage, "code-show-solution");
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", true)));
            var priorSolutionRoot = fx(solution::getRoot);
            fx(() -> { refreshCodeFrom(solution); return null; });
            await(() -> fx(() -> solution.getRoot() != priorSolutionRoot
                    && sourceAnalysisError(solution, "main.pbs", true)));
            openDocumentLeaf(solution, "main.pbs");
            await(() -> fx(() -> activeDocumentEditor(h.stage) == editor));
            fx(() -> { closeActiveDocument(h.stage); return null; });
            await(() -> fx(() -> sourceAnalysisError(solution, "main.pbs", false)));
            assertSame(files, showFilesForOpening(h));
            await(() -> fx(() -> sourceAnalysisError(files, "main.pbs", false)));

            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            for (var member : List.of("SDK/gfx", "Core/color")) {
                filterDocumentTree(deps, member);
                selectDocumentLeafInFilteredTree(deps, "mod.barrel");
                fx(() -> { enterSource(deps); return null; });
                var path = member.replace("/", " / ") + "/mod.barrel";
                await(() -> fx(() -> documentLocation(h.stage).equals(path)
                        && hasSemanticText(activeDocumentEditor(h.stage))));
                var installed = fx(() -> activeDocumentEditor(h.stage));
                String symbol = member.startsWith("SDK") ? "LowGfx" : "Color";
                assertLanguageHover(h.stage, installed, fx(() -> editorText(installed).indexOf(symbol)), symbol);
                fx(() -> {
                    assertFalse((Boolean) editorCall(installed, "isEditable"));
                    assertFalse((Boolean) editorCall(installed, "isUndoAvailable"));
                    clearLanguageHover(installed);
                    return null;
                });
            }
            var darkPaints = fx(() -> semanticPaints(activeDocumentEditor(h.stage)));
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            await(() -> fx(() -> {
                var painted = semanticPaints(activeDocumentEditor(h.stage));
                return !painted.isEmpty() && !painted.equals(darkPaints);
            }));
            capture(h.stage, "code-language-core-barrel-light-125");
        }
    }

    private static void assertEditorParagraphLayout(Node editor) {
        var paragraphs = editor.lookupAll(".paragraph-text").stream()
                .filter(javafx.scene.text.TextFlow.class::isInstance)
                .map(javafx.scene.text.TextFlow.class::cast)
                .filter(StudioDesktopUiSupport::visibleInWindow).toList();
        assertFalse(paragraphs.isEmpty());
        for (var paragraph : paragraphs) {
            assertTrue(paragraph.getWidth() + 1 >= paragraph.prefWidth(-1),
                    () -> "Paragraph unexpectedly wrapped: width=" + paragraph.getWidth()
                            + ", preferred=" + paragraph.prefWidth(-1));
            assertTrue(paragraph.getBoundsInParent().getMaxY() <= paragraph.getParent().getLayoutBounds().getMaxY() + 2,
                    () -> "Paragraph overflows its line: " + paragraph.getBoundsInParent());
        }
    }

    private static void assertDistinctTokenPaint(Node editor, String palette) {
        var role = (Text) editor.lookup("." + palette);
        var defaultText = (Text) editor.lookupAll(".paragraph-text .text").stream()
                .filter(node -> node.getStyleClass().stream().noneMatch(style -> style.startsWith("code-token-")))
                .findFirst().orElseThrow();
        assertNotEquals(defaultText.getFill(), role.getFill());
    }

    private static void assertLanguageHover(Stage stage, Node editor, int offset, String expected) throws Exception {
        assertTrue(offset >= 0);
        fx(() -> { sendLanguageHover(editor, offset); return null; });
        await(() -> fx(() -> hasLanguageHover(stage, expected)));
    }

    private static void clearLanguageHover(Node editor) throws Exception {
        var type = Class.forName("org.fxmisc.richtext.event.MouseOverTextEvent");
        editor.fireEvent((javafx.event.Event) type.getMethod("end").invoke(null));
    }
}
