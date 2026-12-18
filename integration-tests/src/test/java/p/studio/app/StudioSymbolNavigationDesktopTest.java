package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.window.*;

@Tag("integration")
final class StudioSymbolNavigationDesktopTest extends StudioDesktopWindowSupport {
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
    void codeNavigatesFileAndProjectSymbolsWithExactHistoryAndDirtyOverlays() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Symbol navigation",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var origin = project.rootPath().resolve("src/main.pbs");
        var helper = origin.resolveSibling("helper.pbs");
        String original =
                """
                declare struct Pilot(speed: int) {
                    fn steer() -> void { return; }
                }

                fn pilot_entry() -> int { return 1; }

                [Frame]
                fn frame() -> void {}
                """;
        String dirty = "// unsaved 😀\n" + original.replace("steer", "navigate");
        String helperText = "fn unique_helper() -> int { return 1; }\n";
        Files.writeString(origin, original);
        Files.writeString(helper, helperText);
        Files.writeString(
                origin.resolveSibling("mod.barrel"),
                """
                pub struct Pilot;
                pub fn pilot_entry() -> int;
                pub fn frame() -> void;
                pub fn unique_helper() -> int;
                """);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
                var backend =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper);
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
                                        setups,
                                        backend,
                                        access,
                                        new ExecutorOperationExecutor(operations),
                                        p.studio.api.automation.AutomationConnectionLifecycle
                                                .none(),
                                        p.studio.api.automation.AgentIntegrationPreparation
                                                .unavailable(),
                                        null,
                                        null,
                                        null);
                var h =
                        launch(
                                catalog,
                                known,
                                setups,
                                windows,
                                noRuntimeSettings(),
                                null,
                                sessions)) {
            try {
                openCode(h, project);
                var fromEmpty = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(fromEmpty, "pilot_entry");
                awaitSymbolResults(fromEmpty);
                fire(fromEmpty, "code-symbol-open");
                await(() -> fx(() -> activeDocumentReady(h.stage, "main.pbs", "Project /")));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    assertEquals(
                            original.indexOf("pilot_entry"),
                            editorCall(editor, "getCaretPosition"));
                    replaceEditorText(editor, 0, original.length(), dirty);
                    selectEditorRange(editor, 1, 3);
                    return null;
                });

                fx(() -> {
                    boolean mac = System.getProperty("os.name").startsWith("Mac");
                    editor.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.O,
                                    true,
                                    !mac,
                                    false,
                                    mac));
                    return null;
                });
                var file = chatDialog("code-symbol-picker");
                enterSymbolQuery(file, "navigate");
                awaitSymbolResults(file);
                fx(() -> {
                    file.getScene().getRoot().applyCss();
                    file.getScene().getRoot().layout();
                    var picked =
                            file
                                    .getScene()
                                    .lookup("#code-symbol-results")
                                    .lookupAll(".list-cell")
                                    .stream()
                                    .filter(ListCell.class::isInstance)
                                    .map(ListCell.class::cast)
                                    .filter(row -> !row.isEmpty())
                                    .findFirst()
                                    .orElseThrow()
                                    .getAccessibleText();
                    assertTrue(
                            picked.contains("navigate")
                                    && picked.contains("Method")
                                    && picked.contains("Pilot"),
                            picked);
                    return null;
                });
                fire(file, "code-symbol-open");
                await(() ->
                        fx(() ->
                                editorCall(editor, "getCaretPosition")
                                        .equals(dirty.indexOf("navigate"))));
                fire(h.stage, "code-command-back");
                await(() ->
                        fx(() ->
                                editorCall(editor, "getAnchor").equals(1)
                                        && editorCall(editor, "getCaretPosition").equals(3)));
                fire(h.stage, "code-command-forward");
                await(() ->
                        fx(() ->
                                editorCall(editor, "getCaretPosition")
                                        .equals(dirty.indexOf("navigate"))));

                var invalidated = openSymbolPicker(h.stage, "fileSymbols");
                awaitSymbolResults(invalidated);
                fx(() -> {
                    replaceEditorText(
                            editor, dirty.length(), dirty.length(), "// changed after lookup\n");
                    return null;
                });
                await(() ->
                        fx(() ->
                                ((Label) invalidated.getScene().lookup("#code-symbol-status"))
                                        .getText()
                                        .contains("source changed")));
                assertTrue(
                        fx(() -> invalidated.getScene().lookup("#code-symbol-open").isDisabled()));
                fire(invalidated, "code-symbol-cancel");
                fx(() -> {
                    assertEquals(dirty + "// changed after lookup\n", editorText(editor));
                    replaceEditorText(editor, dirty.length(), editorText(editor).length(), "");
                    return null;
                });

                var outdated = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(outdated, "unique_helper");
                awaitSymbolResults(outdated);
                Files.writeString(helper, "// disk changed\n" + helperText);
                fire(outdated, "code-symbol-open");
                await(() ->
                        fx(() ->
                                ((Label) h.stage.getScene().lookup("#code-document-access"))
                                        .getText()
                                        .contains("changed")));
                fx(() -> {
                    assertSame(editor, activeDocumentEditor(h.stage));
                    assertFalse(documentTabNames(h.stage).contains("helper.pbs"));
                    assertEquals(dirty, editorText(editor));
                    return null;
                });
                Files.writeString(helper, helperText);

                var projectSymbols = openSymbolPicker(h.stage, "projectSymbols");
                enterSymbolQuery(projectSymbols, "not_a_real_symbol");
                await(() ->
                        fx(() ->
                                ((Label) projectSymbols.getScene().lookup("#code-symbol-status"))
                                        .getText()
                                        .contains("No matching symbols")));
                enterSymbolQuery(projectSymbols, "still_no_symbol");
                enterSymbolQuery(projectSymbols, "unique_helper");
                awaitSymbolResults(projectSymbols);
                fire(projectSymbols, "code-symbol-open");
                await(() -> fx(() -> activeDocumentReady(h.stage, "helper.pbs", "Project /")));
                fx(() -> {
                    assertEquals(
                            helperText.indexOf("unique_helper"),
                            editorCall(activeDocumentEditor(h.stage), "getCaretPosition"));
                    return null;
                });
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> editor == activeDocumentEditor(h.stage)));
                assertEquals(dirty, fx(() -> editorText(editor)));

                var dependencies =
                        awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
                filterDocumentTree(dependencies, "SDK/gfx");
                var installed = selectDocumentLeafInFilteredTree(dependencies, "main.pbs");
                fx(() -> {
                    doubleClickSource(installed);
                    return null;
                });
                await(() ->
                        fx(() ->
                                documentLocation(h.stage).equals("SDK / gfx/main.pbs")
                                        && visibleInWindow(activeDocumentEditor(h.stage))));
                var sdk = fx(() -> activeDocumentEditor(h.stage));
                var readOnly = openSymbolPicker(h.stage, "fileSymbols");
                enterSymbolQuery(readOnly, "Gfx");
                awaitSymbolResults(readOnly);
                fire(readOnly, "code-symbol-open");
                fx(() -> {
                    assertFalse((Boolean) editorCall(sdk, "isEditable"));
                    assertSame(sdk, activeDocumentEditor(h.stage));
                    return null;
                });

                assertEquals(original, Files.readString(origin));
                assertEquals(helperText, Files.readString(helper));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }
}
