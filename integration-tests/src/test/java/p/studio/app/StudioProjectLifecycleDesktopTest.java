package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

/** Project window lifecycle and persisted settings desktop scenarios. */
@Tag("integration")
final class StudioProjectLifecycleDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    static Stage wizard() throws Exception {
        return fx(() ->
                (Stage)
                        Window.getWindows().stream()
                                .filter(w ->
                                        w.isShowing()
                                                && w.getScene().lookup("#wizard-name") != null)
                                .findFirst()
                                .orElseThrow());
    }

    static Stage shield() throws Exception {
        return fx(() ->
                (Stage)
                        Window.getWindows().stream()
                                .filter(w ->
                                        w.isShowing()
                                                && w.getScene().lookup("#loading-phase") != null)
                                .findFirst()
                                .orElseThrow());
    }

    @Test
    void geometryAndSettingsSurviveCoordinatorRestartAndKeepScopesSeparate() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var a =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "A",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var b =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "B",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        known.remember(a);
        known.remember(b);
        var manifest =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        mapper.readTree(a.rootPath().resolve("prometeu.json").toFile());
        manifest.put("memcard_slots", 1);
        mapper.writeValue(a.rootPath().resolve("prometeu.json").toFile(), manifest);
        Path file = temporary.resolve("windows.json");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(file, mapper);
        var runtimes =
                new p.studio.core.project.preferences.JsonRuntimeSettingsStore(
                        temporary.resolve("runtime.json"), mapper);
        Path installation = Files.createDirectories(temporary.resolve("runtime"));
        assertTrue(
                Files.writeString(
                                installation.resolve(
                                        System.getProperty("os.name").startsWith("Windows")
                                                ? "prometeu-runtime.exe"
                                                : "prometeu-runtime"),
                                "fixture")
                        .toFile()
                        .setExecutable(true));
        try (var first = harness(catalog, known, setups, windows, runtimes)) {
            fx(() -> {
                first.window.launcherStage().setWidth(880);
                first.window.launcherStage().setHeight(610);
                first.window.openPreferences();
                return null;
            });
            Stage draft = settings();
            fx(() -> {
                ((TextField) draft.getScene().lookup("#global-runtime-path"))
                        .setText(installation.toString());
                return null;
            });
            fire(draft, "settings-cancel");
            assertNull(runtimes.load(), "Cancel must not publish the runtime");
            fx(() -> {
                first.window.openPreferences();
                return null;
            });
            Stage applied = settings();
            fx(() -> {
                ((TextField) applied.getScene().lookup("#global-runtime-path"))
                        .setText(installation.toString());
                return null;
            });
            fire(applied, "settings-apply");
            await(() -> fx(() -> !applied.isShowing()));
            assertEquals(installation.toString(), runtimes.load());
            open(first, a);
            fx(() -> {
                first.stage.setWidth(1040);
                first.stage.setHeight(730);
                first.window.openProjectSettings(false);
                return null;
            });
            Stage config = settings();
            fx(() -> {
                assertTrue(((CheckBox) config.getScene().lookup("#runtime-inherit")).isSelected());
                assertTrue(
                        ((Label) config.getScene().lookup("#effective-runtime"))
                                .getText()
                                .contains(installation.toString()));
                return null;
            });
            fire(config, "settings-apply");
            await(() -> fx(() -> !config.isShowing()));
            assertNull(setups.load(a).prometeuRuntimePath());
            fire(first.stage, "play");
            assertTrue(
                    fx(() -> first.stage.getScene().lookup("#configure-action").isVisible()),
                    "Missing save must lead to settings before starting execution");
            fire(first.stage, "configure-action");
            Stage saving = settings();
            fx(() -> {
                var discard = (CheckBox) saving.getScene().lookup("#disposable-save");
                assertFalse(discard.isSelected());
                discard.setSelected(true);
                return null;
            });
            fire(saving, "settings-apply");
            await(() -> fx(() -> !saving.isShowing()));
            assertNull(setups.load(a).memcardPath());
            closeProject(first);
            open(first, b);
            fx(() -> {
                first.stage.setWidth(820);
                first.stage.setHeight(620);
                return null;
            });
            closeProject(first);
            capture(first.window.launcherStage(), "settings-launcher");
        }
        var reopened = new p.studio.core.project.preferences.JsonWindowStateStore(file, mapper);
        try (var second = harness(catalog, known, setups, reopened, runtimes)) {
            assertEquals(880, fx(() -> second.window.launcherStage().getWidth()), 3);
            assertEquals(610, fx(() -> second.window.launcherStage().getHeight()), 3);
            open(second, a);
            assertEquals(1040, fx(second.stage::getWidth), 3);
            assertEquals(730, fx(second.stage::getHeight), 3);
            fire(second.stage, "play");
            assertTrue(
                    fx(() -> second.stage.getScene().lookup("#configure-action").isVisible()),
                    "Disposable choice must reset on project reopening");
            Thread.sleep(350);
            fx(() -> {
                second.stage.toFront();
                second.stage.setMaximized(true);
                return null;
            });
            try {
                await(() -> reopened.load(a).map(WindowGeometry::maximized).orElse(false));
            } catch (AssertionError failure) {
                fail(
                        "maximized="
                                + fx(second.stage::isMaximized)
                                + " geometry="
                                + reopened.load(a),
                        failure);
            }
        }
        try (var third =
                harness(
                        catalog,
                        known,
                        setups,
                        new p.studio.core.project.preferences.JsonWindowStateStore(file, mapper),
                        runtimes)) {
            open(third, a);
            await(() -> fx(third.stage::isMaximized));
            Thread.sleep(350);
            fx(() -> {
                third.stage.setMaximized(false);
                return null;
            });
            try {
                await(() ->
                        fx(() ->
                                Math.abs(third.stage.getWidth() - 1040) < 3
                                        && Math.abs(third.stage.getHeight() - 730) < 3));
            } catch (AssertionError failure) {
                fail(
                        "restored="
                                + fx(() ->
                                        third.stage.getWidth()
                                                + "x"
                                                + third.stage.getHeight()
                                                + " maximized="
                                                + third.stage.isMaximized())
                                + " saved="
                                + reopened.load(a),
                        failure);
            }
            closeProject(third);
            open(third, b);
            assertEquals(820, fx(third.stage::getWidth), 3);
            assertEquals(620, fx(third.stage::getHeight), 3);
            fx(() -> {
                third.window.openProjectSettings(false);
                return null;
            });
            Stage config = settings();
            fx(() -> {
                ((CheckBox) config.getScene().lookup("#runtime-inherit")).setSelected(false);
                ((TextField) config.getScene().lookup("#runtime-path"))
                        .setText(temporary.resolve("invalid").toString());
                return null;
            });
            fire(config, "settings-apply");
            await(() ->
                    fx(() ->
                            !((Label) config.getScene().lookup("#settings-feedback"))
                                    .getText()
                                    .isBlank()));
            assertNull(setups.load(b).prometeuRuntimePath(), "Invalid override must not be saved");
            fire(config, "settings-cancel");
            capture(third.stage, "iteration-project");
        }
    }

    @Test
    void completeProjectFlowWindowsAppearanceWizardAndRecovery() throws Exception {
        var mapper = new ObjectMapper();
        Path projects = Files.createDirectories(temporary.resolve("projects"));
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(projects, mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known-projects.txt"), catalog);
        var template =
                new ProjectLanguageTemplate(
                        "pbs",
                        List.of(
                                new ProjectLanguageTemplate.StdlibOption(
                                        1, ProjectLanguageTemplate.Stability.DEFAULT)),
                        new ProjectLanguageTemplate.StdlibOption(
                                1, ProjectLanguageTemplate.Stability.DEFAULT),
                        List.of("src"),
                        "src");
        var seed =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Existing Game",
                                projects,
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var initial = PresentationSettings.defaults(Locale.ENGLISH);
        var resources =
                new WindowResources(
                        initial,
                        new SettingsStore() {
                            public PresentationSettings load() {
                                return initial;
                            }

                            public void save(PresentationSettings value) {
                                assertFalse(Platform.isFxApplicationThread());
                            }
                        });
        var worker = Executors.newFixedThreadPool(3);
        var sessionsOpened = new AtomicInteger();
        var sessionsClosed = new AtomicInteger();
        var failOpen = new AtomicBoolean();
        var hold = new AtomicReference<CountDownLatch>();
        var localStore = new ProjectLocalStudioStateStore(mapper);
        ProjectSessionFactory sessions =
                new ProjectSessionFactory() {
                    public ProjectSession open(ProjectReference ref) {
                        throw new AssertionError("editor session must not start");
                    }

                    public ProjectSession openForPlay(ProjectReference ref) {
                        assertFalse(Platform.isFxApplicationThread());
                        var latch = hold.getAndSet(null);
                        if (latch != null)
                            try {
                                assertTrue(latch.await(10, TimeUnit.SECONDS));
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                        if (failOpen.get())
                            throw new IllegalStateException("session-fixture-failure");
                        sessionsOpened.incrementAndGet();
                        var execution = new DefaultExecutionSession();
                        var setup = setups.load(ref);
                        var localState = new AtomicReference<>(localStore.load(ref));
                        return (ProjectSession)
                                Proxy.newProxyInstance(
                                        getClass().getClassLoader(),
                                        new Class[] {ProjectSession.class},
                                        (proxy, method, args) ->
                                                switch (method.getName()) {
                                                    case "projectReference" -> ref;
                                                    case "projectLocalStudioSetup" -> setup;
                                                    case "executionSession" -> execution;
                                                    case "solution",
                                                            "bundledSources",
                                                            "sourceReader",
                                                            "documents",
                                                            "images",
                                                            "glyphBanks" ->
                                                            Optional.empty();
                                                    case "projectLocalStudioState" ->
                                                            localState.get();
                                                    case "replaceProjectLocalStudioState" -> {
                                                        localState.set(
                                                                (ProjectLocalStudioState) args[0]);
                                                        yield null;
                                                    }
                                                    case "saveProjectLocalStudioState" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        localStore.save(ref, localState.get());
                                                        yield null;
                                                    }
                                                    case "close" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        localStore.save(ref, localState.get());
                                                        execution.close();
                                                        sessionsClosed.incrementAndGet();
                                                        yield null;
                                                    }
                                                    default -> {
                                                        if (method.isDefault())
                                                            yield java.lang.reflect
                                                                    .InvocationHandler
                                                                    .invokeDefault(
                                                                            proxy, method, args);
                                                        throw new AssertionError(method.getName());
                                                    }
                                                });
                    }
                };
        var geometries = new ConcurrentHashMap<Path, WindowGeometry>();
        WindowStateStore windows =
                new WindowStateStore() {
                    public Optional<WindowGeometry> load(ProjectReference ref) {
                        assertFalse(Platform.isFxApplicationThread());
                        return Optional.ofNullable(geometries.get(ref.rootPath()));
                    }

                    public void save(ProjectReference ref, WindowGeometry geometry) {
                        assertFalse(Platform.isFxApplicationThread());
                        geometries.put(ref.rootPath(), geometry);
                    }
                };
        Stage stage = fx(Stage::new);
        var window =
                fx(() ->
                        new StudioWindowCoordinator(
                                stage,
                                catalog,
                                known,
                                sessions,
                                null,
                                (p, s) -> {},
                                worker,
                                resources,
                                () -> List.of(template),
                                windows));
        try {
            fx(() -> {
                window.showLauncher();
                return null;
            });
            Stage launcher = fx(window::launcherStage);
            fx(() -> {
                for (String id :
                        List.of(
                                "studio-shell",
                                "theme-select",
                                "language-select",
                                "typeface-select",
                                "scale-select"))
                    assertNull(
                            launcher.getScene().lookup("#" + id),
                            "Project selection must not contain " + id);
                var menu =
                        ((MenuBar) launcher.getScene().lookup("#studio-menus"))
                                .getMenus()
                                .getFirst();
                assertEquals("Prometeu Studio", menu.getText());
                assertNotNull(menu.getGraphic());
                var chooser = launcher.getScene().lookup("#project-chooser");
                assertTrue(
                        chooser.lookupAll(".label").stream()
                                .filter(n -> n instanceof Label)
                                .noneMatch(n -> "Prometeu Studio".equals(((Label) n).getText())),
                        "Brand must appear once, in the menu");
                return null;
            });
            await(() -> fx(() -> !launcher.getScene().lookup("#open-project").isDisabled()));
            assertFalse(fx(stage::isShowing));
            capture(launcher, "launcher-dark");
            double[] before = launcherLayout(launcher);
            assertTrue(before[0] >= 900, "The default chooser should provide a wider project list");
            fx(() -> {
                launcher.setWidth(launcher.getWidth() + 140);
                launcher.setHeight(launcher.getHeight() + 80);
                return null;
            });
            capture(launcher, "launcher-expanded");
            double[] expanded = launcherLayout(launcher);
            assertEquals(
                    expanded[0] - before[0],
                    expanded[2] - before[2],
                    3,
                    "Frame must follow viewport width");
            assertEquals(
                    expanded[1] - before[1],
                    expanded[3] - before[3],
                    3,
                    "Frame must follow viewport height");
            assertTrue(
                    expanded[4] > before[4] + 40,
                    "Additional window height must reach the project list");
            fx(() -> {
                launcher.setWidth(launcher.getWidth() - 140);
                launcher.setHeight(launcher.getHeight() - 80);
                return null;
            });
            capture(launcher, "launcher-restored");
            double[] restored = launcherLayout(launcher);
            assertEquals(before[2], restored[2], 3, "Frame must shrink with the window");
            assertEquals(before[3], restored[3], 3, "Frame must shrink with the window");
            System.out.println(
                    "launcher layout [viewportW, viewportH, frameW, frameH, listH]: default="
                            + Arrays.toString(before)
                            + ", expanded="
                            + Arrays.toString(expanded)
                            + ", restored="
                            + Arrays.toString(restored));
            double[] normalWindow =
                    fx(() -> new double[] {launcher.getWidth(), launcher.getHeight()});
            fx(() -> {
                launcher.setWidth(600);
                launcher.setHeight(440);
                return null;
            });
            capture(launcher, "launcher-minimum");
            fx(() -> {
                ((ScrollPane) launcher.getScene().lookup("#launcher-scroll")).setVvalue(1);
                return null;
            });
            capture(launcher, "launcher-minimum-actions");
            fx(() -> {
                var page = (ScrollPane) launcher.getScene().lookup("#launcher-scroll");
                var viewport = page.lookup(".viewport");
                var bounds = viewport.localToScene(viewport.getBoundsInLocal());
                for (String id :
                        List.of("open-project", "add-project", "new-project", "forget-project")) {
                    var button = launcher.getScene().lookup("#" + id);
                    var area = button.localToScene(button.getBoundsInLocal());
                    assertTrue(
                            bounds.contains(area.getCenterX(), area.getCenterY()),
                            id + " must remain reachable in a small window");
                }
                launcher.setWidth(normalWindow[0]);
                launcher.setHeight(normalWindow[1]);
                page.setVvalue(0);
                return null;
            });
            // Add remembers and selects without opening. Forget removes only the persisted
            // reference.
            fx(() -> {
                window.addProjectManifest(seed.rootPath().resolve("prometeu.json"));
                return null;
            });
            await(() -> fx(() -> !launcher.getScene().lookup("#forget-project").isDisabled()));
            assertEquals(0, sessionsOpened.get());
            fire(launcher, "forget-project");
            await(() ->
                    fx(() ->
                            launcher.getScene().lookup("#open-project").isDisabled()
                                    && !launcher.getScene().lookup("#add-project").isDisabled()));
            assertTrue(Files.isRegularFile(seed.rootPath().resolve("prometeu.json")));
            assertTrue(known.listKnownProjects().isEmpty());
            fx(() -> {
                window.addProjectManifest(seed.rootPath().resolve("prometeu.json"));
                return null;
            });
            await(() -> fx(() -> !launcher.getScene().lookup("#open-project").isDisabled()));
            long started = System.nanoTime();
            fire(launcher, "open-project");
            capture(shield(), "shield-ready");
            assertFalse(fx(stage::isShowing));
            assertFalse(fx(launcher::isShowing));
            await(() -> fx(() -> window.projectSession() != null));
            assertTrue(System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(1));
            assertTrue(fx(stage::isShowing));
            capture(stage, "project-ready");
            fx(() -> {
                stage.setWidth(1040);
                stage.setHeight(730);
                window.requestCloseProject();
                return null;
            });
            await(() ->
                    fx(() ->
                            launcher.isShowing()
                                    && !launcher.getScene().lookup("#open-project").isDisabled()));
            // Keyboard opening uses the selected project and restores its geometry.
            fx(() -> {
                Node list = launcher.getScene().lookup("#known-projects");
                list.fireEvent(
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            await(() -> fx(() -> window.projectSession() != null));
            assertEquals(1040, fx(stage::getWidth), 3);
            assertEquals(730, fx(stage::getHeight), 3);
            fx(() -> {
                assertNull(stage.getScene().lookup("#runtime-path"));
                assertNull(stage.getScene().lookup("#theme-select"));
                assertNotNull(stage.getScene().lookup("#project-tabs"));
                window.openPreferences();
                return null;
            });
            Stage preferences = settings();
            fx(() -> {
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                        .setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            fx(() -> {
                window.requestCloseProject();
                return null;
            });
            await(() ->
                    fx(() ->
                            launcher.isShowing()
                                    && !launcher.getScene().lookup("#new-project").isDisabled()));
            // A wizard cancellation does not leave a stale wizard owner behind.
            fire(launcher, "new-project");
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .anyMatch(w ->
                                            w.isShowing()
                                                    && w.getScene().lookup("#wizard-name")
                                                            != null)));
            fire(wizard(), "wizard-cancel");
            fire(launcher, "new-project");
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .anyMatch(w ->
                                            w.isShowing()
                                                    && w.getScene().lookup("#wizard-name")
                                                            != null)));
            Stage wizard = wizard();
            fire(wizard, "wizard-next");
            assertFalse(
                    fx(() ->
                            ((Label) wizard.getScene().lookup("#wizard-feedback"))
                                    .getText()
                                    .isBlank()));
            fx(() -> {
                ((TextField) wizard.getScene().lookup("#wizard-name")).setText("New Adventure");
                return null;
            });
            fire(wizard, "wizard-next");
            fire(wizard, "wizard-back");
            assertEquals(
                    "New Adventure",
                    fx(() -> ((TextField) wizard.getScene().lookup("#wizard-name")).getText()));
            fire(wizard, "wizard-next");
            fire(wizard, "wizard-next");
            fire(wizard, "wizard-next");
            fire(wizard, "wizard-next");
            // The selector and wizard inherit presentation chosen in the project window.
            assertTrue(
                    fx(() ->
                            ((Label) wizard.getScene().lookup("#wizard-summary"))
                                    .getText()
                                    .contains("Nome: New Adventure")));
            capture(wizard, "wizard-confirm-light-pt");
            fire(wizard, "wizard-create");
            await(() -> fx(() -> window.projectSession() != null));
            assertEquals(
                    "New Adventure", fx(() -> window.projectSession().projectReference().name()));
            Path created = projects.resolve("new-adventure");
            assertTrue(Files.isRegularFile(created.resolve("prometeu.json")));
            assertTrue(Files.isDirectory(created.resolve("src")));
            fx(() -> {
                window.openPreferences();
                return null;
            });
            Stage scalePreferences = settings();
            fx(() -> {
                ((ComboBox<Double>) scalePreferences.getScene().lookup("#scale-select"))
                        .setValue(1.5);
                return null;
            });
            fire(scalePreferences, "settings-apply");
            await(() -> fx(() -> !scalePreferences.isShowing()));
            fx(() -> {
                window.requestCloseProject();
                return null;
            });
            await(() ->
                    fx(() ->
                            launcher.isShowing()
                                    && !launcher.getScene().lookup("#open-project").isDisabled()));
            capture(launcher, "launcher-light-pt-150");
            fx(() -> {
                ((ScrollPane) launcher.getScene().lookup("#launcher-scroll")).setVvalue(1);
                return null;
            });
            capture(launcher, "launcher-light-pt-150-actions");
            failOpen.set(true);
            fire(launcher, "open-project");
            await(() ->
                    fx(() ->
                            launcher.isShowing()
                                    && ((Label) launcher.getScene().lookup("#launcher-notice"))
                                            .getText()
                                            .contains("log do Studio")));
            assertFalse(
                    fx(() ->
                            ((Label) launcher.getScene().lookup("#launcher-notice"))
                                    .getText()
                                    .contains("session-fixture-failure")));
            assertNull(fx(window::projectSession));
            assertTrue(fx(() -> !launcher.getScene().lookup("#open-project").isDisabled()));
            capture(launcher, "open-failure");
            failOpen.set(false);
            var latch = new CountDownLatch(1);
            hold.set(latch);
            fire(launcher, "open-project");
            await(() -> hold.get() == null);
            var stopped = fx(window::closeAsync).toCompletableFuture();
            assertFalse(stopped.isDone());
            latch.countDown();
            stopped.get(15, TimeUnit.SECONDS);
            Thread.sleep(1100);
            assertFalse(fx(stage::isShowing));
            assertFalse(fx(launcher::isShowing));
            assertEquals(sessionsOpened.get(), sessionsClosed.get());
            assertTrue(fx(() -> Window.getWindows().stream().noneMatch(Window::isShowing)));
            System.out.println(
                    "project desktop: sessions="
                            + sessionsOpened.get()
                            + ", closed="
                            + sessionsClosed.get()
                            + ", os="
                            + System.getProperty("os.name")
                            + ", java="
                            + System.getProperty("java.version"));
        } finally {
            fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            worker.shutdown();
            assertTrue(worker.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    static double[] launcherLayout(Stage launcher) throws Exception {
        return fx(() -> {
            var page = (ScrollPane) launcher.getScene().lookup("#launcher-scroll");
            var frame = (javafx.scene.layout.Region) launcher.getScene().lookup("#projects-frame");
            var list = (ListView<?>) launcher.getScene().lookup("#known-projects");
            return new double[] {
                page.getViewportBounds().getWidth(),
                page.getViewportBounds().getHeight(),
                frame.getWidth(),
                frame.getHeight(),
                list.getHeight()
            };
        });
    }
}
