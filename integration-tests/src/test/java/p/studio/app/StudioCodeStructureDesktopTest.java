package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.stage.Stage;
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

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

@Tag("integration")
class StudioCodeStructureDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeUsesProviderFoldsSelectionsLinksAndCallHierarchy() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var project = catalog.createProject(new ProjectCreationRequest("app", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        var origin = project.rootPath().resolve("src/main.pbs");
        var library = Files.createDirectories(origin.getParent().resolve("library"));
        String source = """
                import { helper } from @app:library;

                fn leaf() -> int { return 1; }

                fn caller() -> int {
                    let external = helper(); return leaf();
                }

                [Frame]
                fn frame() -> void {}
                """;
        Files.writeString(origin, source);
        Files.writeString(origin.resolveSibling("mod.barrel"), """
                pub fn frame() -> void;
                pub fn caller() -> int;
                pub fn leaf() -> int;
                """);
        Files.writeString(library.resolve("main.pbs"), "fn helper() -> int { return 3; }\n");
        Files.writeString(library.resolve("mod.barrel"), "pub fn helper() -> int;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            try {
                openCode(h, project);
                var sourcePicker = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(sourcePicker, "caller");
                awaitSymbolResults(sourcePicker);
                fire(sourcePicker, "code-symbol-open");
                await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/main.pbs")
                        && activeDocumentReady(h.stage, "main.pbs", "Project /")
                        && h.stage.getScene().lookup("#code-fold-line-5") instanceof Button));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    var number = authoringLineNumber(editor, 5);
                    var refresh = editor.getClass().getDeclaredMethod("refreshFoldGraphics");
                    refresh.setAccessible(true);
                    refresh.invoke(editor);
                    assertSame(number, authoringLineNumber(editor, 5), "Refreshing folds should preserve line number graphics");
                    assertNotNull(h.stage.getScene().lookup("#code-fold-line-5"));
                    return null;
                });
                var existingNumber = fx(() -> authoringLineNumber(editor, 5));
                fx(() -> {
                    int digit = source.indexOf("return 1") + "return ".length();
                    replaceEditorText(editor, digit, digit + 1, "2");
                    return null;
                });
                await(() -> fx(() -> h.stage.getScene().lookup("#code-fold-line-5") instanceof Button));
                fx(() -> {
                    assertSame(existingNumber, authoringLineNumber(editor, 5), "Typing should keep the gutter visible");
                    editorCall(editor, "undo");
                    return null;
                });
                await(() -> fx(() -> h.stage.getScene().lookup("#code-fold-line-5") instanceof Button
                        && source.equals(editorText(editor))));
                fire(h.stage, "code-fold-line-5");
                fx(() -> {
                    assertTrue((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    assertEquals(source, editorText(editor));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    return null;
                });
                capture(h.stage, "qualification-code-folding");
                fireStructure(h.stage, "unfoldAll");
                fx(() -> {
                    assertFalse((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    int leaf = source.indexOf("leaf();");
                    selectEditorRange(editor, leaf + 4, leaf);
                    return null;
                });

                fireStructure(h.stage, "expandSelection");
                await(() -> fx(() -> ((String) editorCall(editor, "getSelectedText")).length() > 4));
                fireStructure(h.stage, "shrinkSelection");
                fx(() -> {
                    int leaf = source.indexOf("leaf();");
                    assertEquals(leaf + 4, editorCall(editor, "getAnchor"));
                    assertEquals(leaf, editorCall(editor, "getCaretPosition"));
                    assertEquals(source, editorText(editor));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    int call = source.indexOf("caller()");
                    selectEditorRange(editor, call, call);
                    return null;
                });

                fireStructure(h.stage, "calls");
                var calls = chatDialog("code-call-hierarchy-dialog");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=caller,")));
                fire(calls, "code-structure-outgoing");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=leaf,")));
                capture(calls, "qualification-code-call-hierarchy");
                fire(calls, "code-structure-incoming");
                await(() -> fx(() -> structureRows(calls).contains("Row[name=caller,")));
                fireStructure(h.stage, "foldAll");
                fire(calls, "code-structure-sites");
                await(() -> fx(() -> structureRows(calls).contains("call=null")));
                fire(calls, "code-structure-open");
                await(() -> fx(() -> editorCall(editor, "getCaretPosition").equals(source.indexOf("leaf();"))));
                fx(() -> {
                    assertFalse((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 5));
                    return null;
                });

                fireStructure(h.stage, "links");
                var links = chatDialog("code-document-links-dialog");
                fx(() -> {
                    assertTrue(structureRows(links).contains("src/library/main.pbs"), structureRows(links));
                    return null;
                });
                fire(links, "code-structure-open");
                await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/library/main.pbs")));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editor == activeDocumentEditor(h.stage)));

                fireStructure(h.stage, "foldAll");
                fx(() -> {
                    replaceEditorText(editor, 0, 0, "// change after folding\n");
                    return null;
                });
                await(() -> fx(() -> !((Boolean) editor.getClass().getMethod("isFolded", int.class).invoke(editor, 6))));
                assertEquals(source, Files.readString(origin));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }

    private static String structureRows(Stage dialog) {
        return ((ListView<?>) dialog.getScene().lookup("#code-structure-results")).getItems().toString();
    }
}
