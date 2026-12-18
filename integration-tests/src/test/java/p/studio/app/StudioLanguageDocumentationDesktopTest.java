package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Executors;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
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
import p.studio.ui.javafx.i18n.StudioLanguage;

@Tag("integration")
class StudioLanguageDocumentationDesktopTest extends StudioDesktopWindowSupport {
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
    void builtinDocumentationHoverFollowsStudioLanguage() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var ref =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Localized hover",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        String text =
                "import { Color } from @core:color;\nfn bad() -> int { return true; }\nfn localExample() -> int { let local: int = 1; return local; }\n"
                        + "[Doc(markdown = \"\"\""
                        + "long ".repeat(900)
                        + "end-marker-visible\"\"\")] fn lengthy() -> int { return 1; }\n"
                        + "[Frame] fn frame() -> void { Color.rgb(1, 2, 3); }\n";
        Files.writeString(ref.rootPath().resolve("src/main.pbs"), text);
        Files.writeString(ref.rootPath().resolve("src/mod.barrel"), "pub fn frame() -> void;\n");
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
                var language =
                        new p.studio.app.lsp.InProcessLanguageWorkspace(
                                null, null, catalog, knowledge, mapper);
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
                                        setups,
                                        language,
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
            openCode(h, ref);
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "main.pbs");
            await(() ->
                    fx(() ->
                            activeDocumentIs(h.stage, "main.pbs", "Project /")
                                    && hasSemanticText(activeDocumentEditor(h.stage))));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fire(h.stage, "code-show-problems");
            await(() ->
                    fx(() ->
                            problemRowContains(
                                    h.stage, "The return value of 'Color.rgb' is unused")));
            await(() ->
                    fx(() ->
                            problemRowContains(
                                    h.stage,
                                    "Returned value does not match the declared result type")));
            fx(() -> {
                sendLanguageHover(editor, text.indexOf("rgb("));
                return null;
            });
            await(() -> fx(() -> markdownHoverContains("opaque color")));
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() ->
                    fx(() ->
                            problemRowContains(
                                    h.stage, "O valor de retorno de 'Color.rgb' não é utilizado")));
            await(() ->
                    fx(() ->
                            problemRowContains(
                                    h.stage,
                                    "O valor retornado não corresponde ao tipo de retorno declarado")));
            assertTrue(fx(() -> problemRowContains(h.stage, "W_SEM_IGNORED_VALUE")));
            fx(() -> {
                sendLanguageHover(editor, text.indexOf("rgb("));
                return null;
            });
            await(() ->
                    fx(() -> markdownHoverContains("cor opaca") && markdownHoverContains("rgb(")));
            fx(() -> {
                int declaration = text.indexOf("bad()");
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(declaration, declaration);
                javafx.event.Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.F1,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                ((Button) h.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                int usage = text.indexOf("return local;") + "return ".length();
                ((org.fxmisc.richtext.CodeArea) editor).selectRange(usage, usage);
                javafx.event.Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.F1,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            await(() ->
                    fx(() ->
                            helperContains("Este símbolo não possui documentação")
                                    && !helperContains("Documentação indisponível:")));
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var englishLocal = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) englishLocal.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.ENGLISH);
                return null;
            });
            fire(englishLocal, "settings-apply");
            await(() -> fx(() -> helperContains("This symbol has no documentation.")));
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var portugueseLocal = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) portugueseLocal.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(portugueseLocal, "settings-apply");
            await(() -> fx(() -> helperContains("Este símbolo não possui documentação")));
            fx(() -> {
                var area = (org.fxmisc.richtext.CodeArea) editor;
                int rgb = text.indexOf("rgb(");
                area.selectRange(rgb, rgb);
                javafx.event.Event.fireEvent(
                        area,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.F1,
                                false,
                                false,
                                false,
                                false));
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
                javafx.event.Event.fireEvent(
                        area,
                        new MouseEvent(
                                MouseEvent.MOUSE_PRESSED,
                                local.getX(),
                                local.getY(),
                                screenX,
                                screenY,
                                MouseButton.PRIMARY,
                                1,
                                false,
                                false,
                                true,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false,
                                null));
                return null;
            });
            await(() -> fx(() -> helperContains("cor opaca")));
            assertEquals(
                    text.indexOf("bad()"),
                    fx(() -> ((org.fxmisc.richtext.CodeArea) editor).getCaretPosition()));
            fx(() -> {
                sendLanguageHover(editor, text.indexOf("lengthy()"));
                return null;
            });
            await(() -> fx(() -> helperContains("end-marker-visible")));
        }
    }

    private static boolean problemRowContains(Stage stage, String text) {
        var list = stage.getScene().lookup("#code-problems-list");
        return list != null
                && list.lookupAll(".list-cell").stream()
                        .filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast)
                        .filter(cell -> !cell.isEmpty())
                        .map(ListCell::getAccessibleText)
                        .filter(Objects::nonNull)
                        .anyMatch(value -> value.contains(text));
    }

    private static boolean markdownHoverContains(String text) {
        return Window.getWindows().stream()
                .filter(Window::isShowing)
                .map(Window::getScene)
                .filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-language-hover"))
                .filter(Objects::nonNull)
                .anyMatch(node ->
                        node.lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .map(Text::getText)
                                .collect(java.util.stream.Collectors.joining())
                                .contains(text));
    }

    private static boolean helperContains(String text) {
        return Window.getWindows().stream()
                .filter(Window::isShowing)
                .map(Window::getScene)
                .filter(Objects::nonNull)
                .map(scene -> scene.lookup("#code-right-top"))
                .filter(Objects::nonNull)
                .anyMatch(node ->
                        node.lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .map(Text::getText)
                                .collect(java.util.stream.Collectors.joining())
                                .contains(text));
    }
}
