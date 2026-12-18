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
import javafx.application.Platform;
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
import p.studio.core.session.LspLifecyclePort;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.window.*;

@Tag("integration")
final class StudioDefinitionNavigationDesktopTest extends StudioDesktopWindowSupport {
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
    void codeKeepsTabsAndCaretWhenDefinitionsAreStaleOrInvalid() throws Exception {
        record Admission(
                ProjectDocuments.Document document,
                ProjectLanguageService.Position position,
                BooleanSupplier cancelled,
                CompletableFuture<ProjectLanguageService.DefinitionResult> reply) {}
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
                                "Stale definition",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var originPath = project.rootPath().resolve("src/main.pbs");
        var targetPath = project.rootPath().resolve("src/target.pbs");
        var originText = "fn main() -> int { let caption = \"😀\"; return target(); }\n";
        var targetText = "// 😀\nfn target() -> int { return 1; }\n";
        Files.writeString(originPath, originText);
        Files.writeString(targetPath, targetText);
        var requests = new LinkedBlockingQueue<Admission>();
        var language =
                new ProjectLanguageService() {
                    @Override
                    public CompletionStage<Result> query(Request request) {
                        throw new AssertionError(request.operation());
                    }

                    @Override
                    public CompletionStage<DefinitionResult> definitionEditor(
                            ProjectDocuments.Document document,
                            Position position,
                            BooleanSupplier cancelled) {
                        assertFalse(Platform.isFxApplicationThread());
                        var reply =
                                new CompletableFuture<DefinitionResult>() {
                                    @Override
                                    public boolean cancel(boolean interrupt) {
                                        return false;
                                    }
                                };
                        requests.add(new Admission(document, position, cancelled, reply));
                        return reply;
                    }
                };
        var lsp =
                new LspLifecyclePort() {
                    @Override
                    public void boot(ProjectReference reference) {}

                    @Override
                    public void shutdown(ProjectReference reference) {}

                    @Override
                    public ProjectLanguageService language(ProjectReference reference) {
                        return language;
                    }
                };
        var valid = projectDefinition(targetPath, targetText, 1, 0, 1, 9);
        try (var operations = Executors.newSingleThreadExecutor();
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
                                        setups,
                                        lsp,
                                        new ProjectAccessRegistry(),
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
                var files = showFilesForOpening(h);
                var origin = openAuthoringDocument(h.stage, files, "main.pbs");
                foreground(h.stage);
                var robot = fx(javafx.scene.robot.Robot::new);
                int call = originText.indexOf("target()");
                var contextShows = new AtomicInteger();
                var secondaryPress = new AtomicReference<MouseEvent>();
                var ordinaryContext =
                        fx(() -> {
                            var menu = new ContextMenu(new MenuItem("Editor context"));
                            menu.setOnShowing(event -> contextShows.incrementAndGet());
                            origin.getClass()
                                    .getMethod("setContextMenu", ContextMenu.class)
                                    .invoke(origin, menu);
                            origin.addEventFilter(
                                    MouseEvent.MOUSE_PRESSED,
                                    event -> {
                                        if (event.getButton() == MouseButton.SECONDARY)
                                            secondaryPress.set(event);
                                    });
                            origin.requestFocus();
                            selectEditorRange(origin, 6, 3);
                            return menu;
                        });
                await(() ->
                        fx(() ->
                                visibleInWindow(origin)
                                        && !origin.isDisabled()
                                        && definitionClickBounds(origin, call + 2).isPresent()));
                fx(() -> {
                    var token = definitionClickBounds(origin, call + 2).orElseThrow();
                    robot.mouseMove(token.getCenterX(), token.getCenterY());
                    return null;
                });
                fx(() -> {
                    robot.mouseClick(MouseButton.SECONDARY);
                    return null;
                });
                await(() -> secondaryPress.get() != null);
                assertFalse(
                        secondaryPress.get().isControlDown(),
                        () -> "Expected unmodified native press: " + secondaryPress.get());
                assertTrue(requests.isEmpty());
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                int ordinaryContextShows =
                        fx(() -> {
                            ordinaryContext.hide();
                            assertSame(ordinaryContext, openContextMenu(origin));
                            ordinaryContext.hide();
                            return contextShows.get();
                        });
                fx(() -> {
                    var gutter = authoringLineNumber(origin, 1);
                    movePointerTo(robot, gutter);
                    nativeControlClick(robot);
                    return null;
                });
                assertNull(requests.poll(350, TimeUnit.MILLISECONDS));
                fx(() -> {
                    var firstGlyph = definitionClickBounds(origin, 0).orElseThrow();
                    var emptyLine = authoringLineNumber(origin, 2);
                    var emptyLineBounds = emptyLine.localToScreen(emptyLine.getBoundsInLocal());
                    robot.mouseMove(firstGlyph.getCenterX() + 40, emptyLineBounds.getCenterY());
                    nativeControlClick(robot);
                    return null;
                });
                assertNull(requests.poll(350, TimeUnit.MILLISECONDS));
                fx(() -> {
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                controlClickCharacter(robot, origin, call + 2);
                var edited = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(edited);
                assertEquals(originText, edited.document().text());
                assertEquals(0, edited.position().line());
                assertTrue(
                        edited.position().character() >= call
                                && edited.position().character() < call + "target".length());
                fx(() -> {
                    replaceEditorText(origin, 0, 0, "// draft\n");
                    replaceEditorText(origin, 0, "// draft\n".length(), "");
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                assertTrue(edited.cancelled().getAsBoolean());
                assertTrue(edited.reply().complete(valid));
                assertUnchangedDefinitionAttempt(h.stage, origin, 1);

                for (var rejection :
                        List.of(
                                new ProjectLanguageService.DefinitionResult(
                                        ProjectLanguageService.DefinitionStatus.NO_RESULT),
                                new ProjectLanguageService.DefinitionResult(
                                        ProjectLanguageService.DefinitionStatus.UNSUPPORTED),
                                projectDefinition(targetPath, targetText, 0, 4, 1, 9),
                                projectDefinition(targetPath, targetText, 1, 40, 1, 42),
                                projectDefinition(targetPath, "\ufeff" + targetText, 1, 0, 1, 9),
                                projectDefinition(
                                        targetPath, targetText.replace("\n", "\r\n"), 1, 0, 1, 9),
                                projectDefinition(
                                        targetPath, "// outdated\n" + targetText, 2, 0, 2, 9))) {
                    controlClickCharacter(robot, origin, call + 2);
                    var pending = requests.poll(10, TimeUnit.SECONDS);
                    assertNotNull(pending);
                    assertTrue(pending.reply().complete(rejection));
                    awaitDefinitionNotice(h.stage);
                    assertUnchangedDefinitionAttempt(h.stage, origin, 1);
                }

                var target = openAuthoringDocument(h.stage, files, "target.pbs");
                fx(() -> {
                    replaceEditorText(target, 0, 0, "// target draft\n");
                    openDocumentTabs(h.stage)
                            .getSelectionModel()
                            .select(documentTab(h.stage, "main.pbs"));
                    origin.requestFocus();
                    selectEditorRange(origin, 6, 3);
                    return null;
                });
                controlClickCharacter(robot, origin, call + 2);
                var changedTarget = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(changedTarget);
                assertTrue(changedTarget.reply().complete(valid));
                awaitDefinitionNotice(h.stage);
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                assertEquals("// target draft\n" + targetText, fx(() -> editorText(target)));

                controlClickCharacter(robot, origin, call + 2);
                var switched = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(switched);
                fx(() -> {
                    openDocumentTabs(h.stage)
                            .getSelectionModel()
                            .select(documentTab(h.stage, "target.pbs"));
                    return null;
                });
                assertTrue(switched.cancelled().getAsBoolean());
                assertTrue(switched.reply().complete(valid));
                assertSame(target, fx(() -> activeDocumentEditor(h.stage)));
                fx(() -> {
                    replaceEditorText(target, 0, "// target draft\n".length(), "");
                    openDocumentTabs(h.stage)
                            .getSelectionModel()
                            .select(documentTab(h.stage, "main.pbs"));
                    origin.requestFocus();
                    return null;
                });

                controlClickCharacter(robot, origin, call + 2);
                var navigatorFocus = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(navigatorFocus);
                var filter =
                        fx(() -> {
                            var field = (TextField) files.getParent().lookup(".text-field");
                            field.requestFocus();
                            return field;
                        });
                await(() -> fx(() -> h.stage.getScene().getFocusOwner() == filter));
                assertTrue(navigatorFocus.cancelled().getAsBoolean());
                assertTrue(navigatorFocus.reply().complete(valid));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                assertSame(filter, fx(() -> h.stage.getScene().getFocusOwner()));
                fx(() -> {
                    origin.requestFocus();
                    return null;
                });

                var alternate = projectDefinition(targetPath, targetText, 1, 3, 1, 9);
                var choices =
                        new ProjectLanguageService.DefinitionResult(
                                ProjectLanguageService.DefinitionStatus.FOUND,
                                List.of(
                                        valid.targets().getFirst(),
                                        alternate.targets().getFirst()));
                controlClickCharacter(robot, origin, call + 2);
                var cancelledChoice = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(cancelledChoice);
                assertTrue(cancelledChoice.reply().complete(choices));
                await(() -> fx(() -> definitionChooser() != null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);
                capture(
                        fx(StudioLanguageNavigationSupport::definitionChooser),
                        "code-navigation-definition-chooser");
                fx(() -> {
                    definitionChooser().hide();
                    return null;
                });
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                fx(() -> {
                    h.window.openPreferences();
                    return null;
                });
                var preferences = settings();
                fx(() -> {
                    ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                            .setValue(Theme.LIGHT);
                    ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                            .setValue(StudioLanguage.PORTUGUESE);
                    selectLayoutFixtureScale(preferences, 1.25);
                    return null;
                });
                fire(preferences, "settings-apply");
                await(() -> fx(() -> !preferences.isShowing()));
                foreground(h.stage);

                var usage =
                        new ProjectLanguageService.DefinitionResult(
                                ProjectLanguageService.DefinitionStatus.FOUND,
                                alternate.targets(),
                                ProjectLanguageService.NavigationIntent.USAGES);
                controlClickCharacter(robot, origin, call + 2);
                var staleUsage = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(staleUsage);
                assertTrue(staleUsage.reply().complete(usage));
                await(() -> fx(() -> usageChooser() != null));
                capture(
                        fx(StudioLanguageNavigationSupport::usageChooser),
                        "code-usages-light-125-pt");
                fx(() -> {
                    var chooser = usageChooser();
                    var staleRow = usageRows(chooser).getFirst();
                    replaceEditorText(origin, 0, 0, "// revised\n");
                    replaceEditorText(origin, 0, "// revised\n".length(), "");
                    selectEditorRange(origin, 6, 3);
                    staleRow.fire();
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                controlClickCharacter(robot, origin, call + 2);
                var dismissedUsage = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(dismissedUsage);
                assertTrue(dismissedUsage.reply().complete(usage));
                await(() -> fx(() -> usageChooser() != null));
                fx(() -> {
                    movePointerTo(robot, h.stage.getScene().lookup("#code-command-bar"));
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() -> fx(() -> usageChooser() == null));
                assertUnchangedDefinitionAttempt(h.stage, origin, 2);

                controlClickCharacter(robot, origin, call + 2);
                var selectedChoice = requests.poll(10, TimeUnit.SECONDS);
                assertNotNull(selectedChoice);
                assertTrue(selectedChoice.reply().complete(choices));
                await(() -> fx(() -> definitionChooser() != null));
                capture(
                        fx(StudioLanguageNavigationSupport::definitionChooser),
                        "code-navigation-definition-chooser-light-125-pt");
                fx(() -> {
                    var chooser = definitionChooser();
                    assertEquals(2, chooser.getItems().size());
                    chooser.getItems().get(1).fire();
                    chooser.hide();
                    return null;
                });
                int selectedStart = targetText.indexOf("target()");
                await(() ->
                        fx(() ->
                                activeDocumentEditor(h.stage) == target
                                        && hasCollapsedCaretAt(target, selectedStart)));
                fire(h.stage, "code-command-back");
                await(() -> fx(() -> activeDocumentEditor(h.stage) == origin));
                fx(() -> {
                    chooseDocumentMenuItem(
                            h.stage, documentTab(h.stage, "target.pbs"), "code-close-tab");
                    return null;
                });
                await(() -> fx(() -> openDocumentTabs(h.stage).getTabs().size() == 1));
                fire(h.stage, "code-command-forward");
                await(() ->
                        fx(() ->
                                openDocumentTabs(h.stage)
                                                .getSelectionModel()
                                                .getSelectedItem()
                                                .getText()
                                                .equals("target.pbs")
                                        && hasCollapsedCaretAt(
                                                activeDocumentEditor(h.stage), selectedStart)));
                assertNotSame(target, fx(() -> activeDocumentEditor(h.stage)));
                assertEquals(
                        ordinaryContextShows,
                        contextShows.get(),
                        "Control-click must leave the editor context menu hidden");
                assertEquals(originText, Files.readString(originPath));
                assertEquals(targetText, Files.readString(targetPath));
            } finally {
                discardDocumentsForTeardown(h);
            }
        }
    }
}
