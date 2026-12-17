package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectLanguageService;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectFileTree;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.appearance.Theme;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguagePresentationSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

@Tag("integration")
class StudioSourceConsultationDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    @Test void codeShowsProgressWhileReadOnlyHighlightingWaits() throws Exception {
        var reader = new ControlledSourceReader();
        reader.languageId = "fixture-language";
        var requested = new CountDownLatch(1);
        var response = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request);
            }

            @Override public CompletionStage<Optional<ReadOnlyView>> openView(ProjectSourceReader.Request request,
                    ProjectSourceReader.Snapshot snapshot, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                requested.countDown();
                return response;
            }
        };
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan, language)) {
            var h = fixture.harness();
            try {
                openCode(h, fixture.first());
                foreground(h.stage);
                var files = showFilesForOpening(h);
                openDocumentLeaf(files, "queue-00.txt");
                assertTrue(requested.await(10, TimeUnit.SECONDS));
                await(() -> fx(() -> activeDocumentIs(h.stage, "queue-00.txt", "Consultation")
                        && visibleInWindow(h.stage.getScene().lookup("#code-document-preparation"))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                fx(() -> {
                    var scene = h.stage.getScene();
                    var preparation = scene.lookup("#code-document-preparation");
                    assertSame(preparation, scene.getFocusOwner());
                    assertFalse(visibleInWindow(editor));
                    assertTrue(editor.isDisabled());
                    var progress = (ProgressIndicator) preparation.lookup("#code-document-preparation-progress");
                    assertTrue(visibleInWindow(progress) && progress.isIndeterminate());
                    return null;
                });
                captureNaturalScene(h.stage, "highlight-spinner-consultation-pending");
                captureNaturalScene(h.stage, "highlight-spinner-consultation-pending-next");
                response.complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                    @Override public ProjectLanguageService.ViewPresentation presentation() {
                        return new ProjectLanguageService.ViewPresentation(List.of(new ProjectLanguageService.StyledSpan(
                                new ProjectLanguageService.Position(0, 0), new ProjectLanguageService.Position(0, 5),
                                new ProjectLanguageService.TokenStyle("#7ee787", false, false, false))), List.of(), true);
                    }
                    @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                        return CompletableFuture.completedFuture(Optional.empty());
                    }
                    @Override public void close() {}
                }));
                await(() -> fx(() -> visibleInWindow(editor) && semanticCurrent(editor)
                        && hasTokenPaint(editor, "first", "#7ee787")));
                fx(() -> {
                    var scene = h.stage.getScene();
                    assertSame(editor, scene.getFocusOwner());
                    assertFalse(visibleInWindow(scene.lookup("#code-document-preparation-progress")));
                    assertFalse(editor.isDisabled());
                    assertFalse((Boolean) editorCall(editor, "isEditable"));
                    assertEquals("first version\n", editorText(editor));
                    assertEquals(0, editorCall(editor, "getCaretPosition"));
                    assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                    assertFalse(((Label) scene.lookup("#code-document-access")).getText().contains("Basic highlighting"));
                    return null;
                });
                capture(h.stage, "highlight-spinner-consultation-ready");
            } finally {
                response.complete(Optional.empty());
            }
        }
    }

    @Test void codeConsultationShowsOfficialInputWithoutReservedDeclarationProblems() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = copyPongForConsultation(catalog);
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
            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            filterDocumentTree(deps, "SDK/input");
            selectDocumentLeafInFilteredTree(deps, "main.pbs");
            fx(() -> { enterSource(deps); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("SDK / input/main.pbs")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            fire(h.stage, "code-show-problems");
            await(() -> fx(() -> h.stage.getScene().lookup("#code-problems-list") instanceof ListView<?>));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("No problems reported.")));
            assertEquals("Problems: 0", fx(() -> h.stage.getScene().lookup("#code-show-problems").getAccessibleText()));
            capture(h.stage, "code-sdk-input-problems");
        }
    }

    @Test void codeConsultationColorsImportedInstalledSourcesInPong() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var ref = copyPongForConsultation(catalog);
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
            filterDocumentTree(files, "src/game/court.pbs");
            selectDocumentLeafInFilteredTree(files, "court.pbs");
            fx(() -> { enterSource(files); return null; });
            await(() -> fx(() -> documentLocation(h.stage).equals("Project / src/game/court.pbs")
                    && hasSemanticText(activeDocumentEditor(h.stage))));
            fx(() -> {
                var stage = h.stage;
                assertEquals("Problems: 0", stage.getScene().lookup("#code-show-problems").getAccessibleText());
                var list = (ListView<?>) stage.getScene().lookup("#code-problems-list");
                assertTrue(list.getItems().isEmpty(), () -> list.getItems().toString());
                return null;
            });
            assertEquals("No problems reported.", fx(() -> diagnosticsLabel(h.stage).getText()));
            capture(h.stage, "code-pbs-theme-pong-dark");
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            var flow = fx(() -> activeDocumentEditor(h.stage));
            preparePaletteSelection(flow, 0, 6);
            fx(() -> {
                var editor = activeDocumentEditor(h.stage);
                assertSame(flow, editor);
                assertEditorPalette(editor, "#302a3b", "#e6dbed", "#5f536a");
                assertTokenPaint(editor, "import", "#155c9e");
                assertTokenPaint(editor, "gfx", "#226081");
                assertTrue(semanticPaints(editor).contains(javafx.scene.paint.Color.web("#543b7e")),
                        "An attribute argument has its authored light role");
                assertEquals(PresentationSettings.defaults(Locale.ENGLISH).editorTypeface().family(), renderedCodeFamily(h.stage, editor));
                return null;
            });
            capture(h.stage, "code-pbs-theme-pong-light");
            changeFilesAppearance(h, Theme.DARK, 1);
            fire(h.stage, "code-show-problems");

            var deps = awaitDocumentTree(h, "code-bundled-sources-tree", "dependencies");
            for (var member : List.of("SDK/gfx", "Core/color")) {
                if (member.startsWith("Core")) {
                    changeFilesAppearance(h, Theme.LIGHT, 1.25);
                }
                for (String file : List.of("main.pbs", "mod.barrel")) {
                    filterDocumentTree(deps, member);
                    selectDocumentLeafInFilteredTree(deps, file);
                    var initial = firstTabStyles(h.stage, file, 0);
                    fx(() -> { enterSource(deps); return null; });
                    assertTrue(initial.get(10, TimeUnit.SECONDS).stream().anyMatch(style -> style.startsWith("code-token-")));
                    var path = member.replace("/", " / ") + "/" + file;
                    await(() -> fx(() -> documentLocation(h.stage).equals(path)
                            && semanticPaints(activeDocumentEditor(h.stage)).size() > 1));
                    fx(() -> {
                        var editor = activeDocumentEditor(h.stage);
                        assertFalse((Boolean) editorCall(editor, "isEditable"));
                        assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
                        assertNull(h.stage.getScene().lookup("#code-language-diagnostics"));
                        return null;
                    });
                    if (file.equals("main.pbs")) {
                        capture(h.stage, member.startsWith("SDK")
                                ? "code-pbs-theme-sdk-dark" : "code-pbs-theme-core-light");
                    }
                }
            }
        }
    }

    @Test void codeConsultationReleasesSupersededViewAndSuppressesLateHover() throws Exception {
        var reader = new ControlledSourceReader();
        reader.languageId = "fixture-language";
        var firstResponse = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
        var hoverResponse = new CompletableFuture<Optional<String>>();
        var admissions = new LinkedBlockingQueue<BooleanSupplier>();
        var hoverRequests = new LinkedBlockingQueue<ProjectLanguageService.Position>();
        var retired = new CountDownLatch(1);
        var activeClosed = new CountDownLatch(1);
        var language = new ProjectLanguageService() {
            @Override public CompletionStage<Result> query(Request request) {
                throw new AssertionError(request);
            }

            @Override public CompletionStage<Optional<ReadOnlyView>> openView(ProjectSourceReader.Request request,
                    ProjectSourceReader.Snapshot source, BooleanSupplier cancelled) {
                assertFalse(Platform.isFxApplicationThread());
                admissions.add(cancelled);
                return switch (source.path()) {
                    case "queue-00.txt" -> firstResponse;
                    case "queue-01.txt" -> CompletableFuture.completedFuture(Optional.of(new ReadOnlyView() {
                        @Override public ViewPresentation presentation() {
                            var same = new TokenStyle("#8b949e", false, false, false);
                            return new ViewPresentation(List.of(
                                    new StyledSpan(new Position(0, 0), new Position(0, 2), same, "first"),
                                    new StyledSpan(new Position(0, 2), new Position(0, 4), same, "second")),
                                    List.of(), true, List.of(
                                            new ViewTheme("dark", ThemeTone.DARK,
                                                    new EditorPalette("#d9e2ec", "#2f3f5b", "#6b7f99"),
                                                    Map.of("first", same, "second", same)),
                                            new ViewTheme("light", ThemeTone.LIGHT,
                                                    new EditorPalette("#302a3b", "#e6dbed", "#5f536a"),
                                                    Map.of("first", new TokenStyle("#155c9e", false, false, false),
                                                            "second", new TokenStyle("#754a21", false, false, false)))),
                                    "dark");
                        }
                        @Override public CompletionStage<Optional<String>> hover(Position position) {
                            assertFalse(Platform.isFxApplicationThread());
                            hoverRequests.add(position);
                            return hoverResponse;
                        }
                        @Override public void close() { activeClosed.countDown(); }
                    }));
                    default -> CompletableFuture.completedFuture(Optional.empty());
                };
            }
        };
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan, language)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            fire(h.stage, "code-show-problems");
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            var old = admissions.poll(10, TimeUnit.SECONDS);
            assertNotNull(old);
            assertTrue(fx(() -> diagnosticsLabel(h.stage).getText().contains("Analyzing")));
            openDocumentLeaf(files, "queue-01.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage, "queue-01.txt", "Consultation")));
            assertTrue(old.getAsBoolean());
            assertTrue(admissions.isEmpty(), "Only one language open can be outstanding");
            firstResponse.complete(Optional.of(new ProjectLanguageService.ReadOnlyView() {
                @Override public ProjectLanguageService.ViewPresentation presentation() {
                    throw new AssertionError("A retired view must not paint");
                }
                @Override public CompletionStage<Optional<String>> hover(ProjectLanguageService.Position position) {
                    throw new AssertionError(position);
                }
                @Override public void close() { retired.countDown(); }
            }));
            assertTrue(retired.await(10, TimeUnit.SECONDS));
            assertNotNull(admissions.poll(10, TimeUnit.SECONDS));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("No problems reported.")));
            var editor = fx(() -> activeDocumentEditor(h.stage));
            fx(() -> {
                selectEditorRange(editor, 0, 2);
                assertEditorPalette(editor, "#d9e2ec", "#2f3f5b", "#6b7f99");
                assertTokenPaint(editor, "qu", "#8b949e");
                assertTokenPaint(editor, "eu", "#8b949e");
                return null;
            });
            changeFilesAppearance(h, Theme.LIGHT, 1.25);
            awaitPaletteCaret(editor);
            fx(() -> {
                assertSame(editor, activeDocumentEditor(h.stage));
                assertEditorPalette(editor, "#302a3b", "#e6dbed", "#5f536a");
                assertTokenPaint(editor, "qu", "#155c9e");
                assertTokenPaint(editor, "eu", "#754a21");
                assertEquals(2, editorCall(editor, "getCaretPosition"));
                assertEquals("No problems reported.", diagnosticsLabel(h.stage).getText());
                sendLanguageHover(editor, 2);
                return null;
            });
            assertTrue(admissions.isEmpty(), "Changing skin must not open another language view");
            assertEquals(1, activeClosed.getCount(), "Changing skin must keep the active hover lease");
            assertEquals(new ProjectLanguageService.Position(0, 2), hoverRequests.poll(10, TimeUnit.SECONDS));
            openDocumentLeaf(files, "queue-02.txt");
            assertTrue(activeClosed.await(10, TimeUnit.SECONDS));
            await(() -> fx(() -> diagnosticsLabel(h.stage).getText().equals("Diagnostics unavailable")));
            hoverResponse.complete(Optional.of("old hover must not appear"));
            fx(() -> {
                assertFalse(hasLanguageHover(h.stage, "old hover must not appear"));
                assertTrue(activeDocumentIs(h.stage, "queue-02.txt", "Consultation"));
                return null;
            });
        }
    }

    private static void preparePaletteSelection(Node editor, int anchor, int caret) throws Exception {
        fx(() -> {
            selectEditorRange(editor, anchor, caret);
            return null;
        });
        awaitPaletteCaret(editor);
    }

    private static void awaitPaletteCaret(Node editor) throws Exception {
        fx(() -> {
            showPaletteCaret(editor);
            editor.getClass().getMethod("requestFollowCaret").invoke(editor);
            return null;
        });
        await(() -> fx(() -> {
            editor.getScene().getRoot().applyCss();
            editor.getScene().getRoot().layout();
            return editor.lookup(".caret") != null;
        }));
    }
}
