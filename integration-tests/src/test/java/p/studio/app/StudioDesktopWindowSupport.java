package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

class StudioDesktopWindowSupport {
    static void startFx() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
    }

    static void endFx() {
        Platform.exit();
    }

    static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        fail("Desktop condition timed out");
    }

    static void fire(Stage stage, String id) throws Exception {
        fx(() -> {
            var b = (ButtonBase) stage.getScene().lookup("#" + id);
            assertNotNull(b, id);
            assertFalse(b.isDisabled(), id);
            b.fire();
            return null;
        });
    }

    static final class Harness implements AutoCloseable {
        final StudioWindowCoordinator window;
        final Stage stage;
        final ExecutorService worker;

        Harness(StudioWindowCoordinator window, Stage stage, ExecutorService worker) {
            this.window = window;
            this.stage = stage;
            this.worker = worker;
        }

        StudioWindowCoordinator window() {
            return window;
        }

        Stage stage() {
            return stage;
        }

        ExecutorService worker() {
            return worker;
        }

        @Override
        public void close() throws Exception {
            fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            worker.shutdown();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes)
            throws Exception {
        return harness(catalog, known, setups, windows, runtimes, null);
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions)
            throws Exception {
        return harness(
                catalog, known, setups, windows, runtimes, executions, ref -> Optional.empty());
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles)
            throws Exception {
        return harness(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                projectFiles,
                ref -> Optional.empty());
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions)
            throws Exception {
        return harness(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                projectFiles,
                solutions,
                ref -> Optional.empty());
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources)
            throws Exception {
        return harness(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                projectFiles,
                solutions,
                bundledSources,
                ref -> Optional.empty(),
                Executors.newFixedThreadPool(3));
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders,
            ExecutorService executor)
            throws Exception {
        return harness(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                projectFiles,
                solutions,
                bundledSources,
                sourceReaders,
                executor,
                ProjectLanguageService.unavailable());
    }

    Harness harness(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            Function<ProjectReference, Optional<ProjectFiles>> projectFiles,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders,
            ExecutorService executor,
            ProjectLanguageService language)
            throws Exception {
        ProjectSessionFactory sessions =
                new ProjectSessionFactory() {
                    public ProjectSession open(ProjectReference ref) {
                        throw new AssertionError("editor");
                    }

                    public ProjectSession openForPlay(ProjectReference ref) {
                        assertFalse(Platform.isFxApplicationThread());
                        var state = new DefaultExecutionSession();
                        var setup = setups.load(ref);
                        var localStore = new ProjectLocalStudioStateStore(new ObjectMapper());
                        var localState = new AtomicReference<>(localStore.load(ref));
                        return (ProjectSession)
                                Proxy.newProxyInstance(
                                        getClass().getClassLoader(),
                                        new Class[] {ProjectSession.class},
                                        (proxy, method, args) ->
                                                switch (method.getName()) {
                                                    case "projectReference" -> ref;
                                                    case "projectLocalStudioSetup" -> setup;
                                                    case "executionSession" -> state;
                                                    case "listScenes" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        yield ProjectSceneFiles.list(
                                                                ref.rootPath());
                                                    }
                                                    case "createScene" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        yield ProjectSceneFiles.create(
                                                                ref.rootPath(), (String) args[0]);
                                                    }
                                                    case "configuredScenePlay" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        var root = ref.rootPath();
                                                        yield ScenePlayCompositionFiles.configured(
                                                                        root)
                                                                ? Optional.of(
                                                                        ScenePlayCompositionFiles
                                                                                .read(root))
                                                                : Optional.empty();
                                                    }
                                                    case "saveScenePlay" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        ScenePlayCompositionFiles.save(
                                                                ref.rootPath(),
                                                                (ScenePlayComposition) args[0]);
                                                        yield null;
                                                    }
                                                    case "prefabs" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        yield new ProjectPrefabFiles(
                                                                ref.rootPath());
                                                    }
                                                    case "files" -> {
                                                        assertFalse(
                                                                Platform.isFxApplicationThread());
                                                        yield projectFiles.apply(ref);
                                                    }
                                                    case "solution" -> solutions.apply(ref);
                                                    case "bundledSources" ->
                                                            bundledSources.apply(ref);
                                                    case "sourceReader" -> sourceReaders.apply(ref);
                                                    case "documents",
                                                            "images",
                                                            "glyphBanks",
                                                            "waves",
                                                            "soundBanks",
                                                            "data" ->
                                                            Optional.empty();
                                                    case "language" -> language;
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
                                                        localStore.save(ref, localState.get());
                                                        state.close();
                                                        yield null;
                                                    }
                                                    default ->
                                                            throw new AssertionError(
                                                                    method.getName());
                                                });
                    }
                };
        return launch(catalog, known, setups, windows, runtimes, executions, sessions, executor);
    }

    Harness launch(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            ProjectSessionFactory sessions)
            throws Exception {
        return launch(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                sessions,
                Executors.newFixedThreadPool(3));
    }

    Harness launch(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            ProjectSessionFactory sessions,
            ExecutorService executor)
            throws Exception {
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
        String global = runtimes.load();
        Stage stage = fx(Stage::new);
        var window =
                fx(() ->
                        new StudioWindowCoordinator(
                                stage,
                                catalog,
                                known,
                                sessions,
                                executions,
                                setups::save,
                                executor,
                                resources,
                                () -> List.of(),
                                windows,
                                runtimes,
                                global));
        fx(() -> {
            window.showLauncher();
            return null;
        });
        await(() -> fx(() -> window.launcherStage().isShowing()));
        return new Harness(window, stage, executor);
    }

    static RuntimeSettingsStore noRuntimeSettings() {
        return new RuntimeSettingsStore() {
            public String load() {
                return null;
            }

            public void save(String value) {}
        };
    }
}
