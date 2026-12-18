package p.studio.app.install;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.*;
import p.studio.app.mcp.StudioAgentPreparation;
import p.studio.core.project.*;

@Tag("integration")
class InstalledConnectorTest {
    @TempDir Path temporary;

    @Test
    void bundledJavaAndStableUpdateWorkWithSpacesMinimalEnvironmentAndBothPreparationPaths()
            throws Exception {
        Path base = temporary.resolve("Application Support/Studio");
        Path source = Path.of(System.getProperty("studio.test.distribution"));
        Path first = ManagedStudioInstallation.install(source, base);
        assertTrue(Files.isRegularFile(first.resolve("tools/pixelbolt-adapter/index.mjs")));
        assertArrayEquals(
                Files.readAllBytes(source.resolve("tools/pixelbolt-adapter/index.mjs")),
                Files.readAllBytes(first.resolve("tools/pixelbolt-adapter/index.mjs")));
        var mapper = new ObjectMapper();
        var preparation = new StudioAgentPreparation(base, mapper);
        var catalog =
                new ProjectCatalogService(
                        temporary, mapper, new ProjectLocalStudioSetupStore(mapper), preparation);
        var scaffold =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Scaffold Game",
                                temporary,
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                8,
                                "/my/runtime"));
        assertTrue(preparation.status(scaffold.rootPath()).ready());
        Path existing = Files.createDirectory(temporary.resolve("Existing Project"));
        Files.copy(scaffold.rootPath().resolve("prometeu.json"), existing.resolve("prometeu.json"));
        Files.createDirectory(existing.resolve(".studio"));
        Files.writeString(
                existing.resolve(".studio/setup.json"),
                "{\"runtimePath\":\"/preserved/runtime\",\"custom\":42}");
        Files.createDirectory(existing.resolve(".codex"));
        String custom =
                "# preserve\napproval_policy = \"on-request\"\n[mcp_servers.other]\ncommand = \"other\"\n";
        Files.writeString(existing.resolve(".codex/config.toml"), custom);
        assertTrue(preparation.prepare(existing).ready());
        var config = existing.resolve(".codex/config.toml");
        String stable = Files.readString(config);
        var modified = Files.getLastModifiedTime(config);
        assertTrue(stable.startsWith(custom));
        assertTrue(preparation.prepare(existing).ready());
        assertEquals(stable, Files.readString(config));
        assertEquals(modified, Files.getLastModifiedTime(config));
        var setup = mapper.readTree(Files.readString(existing.resolve(".studio/setup.json")));
        assertEquals(42, setup.path("custom").asInt());
        assertEquals("/preserved/runtime", setup.path("runtimePath").asText());
        assertFalse(Files.exists(existing.resolve(".studio/mcp/connection.json")));
        runConnector(base, existing);
        Path second = ManagedStudioInstallation.install(source, base);
        assertNotEquals(first, second);
        assertTrue(Files.isDirectory(first));
        assertEquals(second.toRealPath(), base.resolve("current").toRealPath());
        assertEquals(stable, Files.readString(config));
        runConnector(base, existing);
        assertThrows(Exception.class, () -> ManagedStudioInstallation.install(existing, base));
        assertEquals(second.toRealPath(), base.resolve("current").toRealPath());
        runConnector(base, existing);
        // Test fixture only: installed runtime/lib must load and start JavaFX, without checkout
        // application classes.
        String fixtures =
                Path.of(
                                DesktopProbe.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI())
                        .toString();
        Path log = temporary.resolve("desktop.log");
        var desktop =
                minimal(
                                base.resolve("current/runtime/bin/java").toString(),
                                "-Duser.home=" + Files.createDirectory(temporary.resolve("home")),
                                "-cp",
                                base.resolve("current/lib/*") + File.pathSeparator + fixtures,
                                DesktopProbe.class.getName())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            assertTrue(
                    desktop.waitFor(20, TimeUnit.SECONDS),
                    () -> "Installed chooser startup timed out\n" + read(log));
            assertCleanExit(desktop, log);
        } finally {
            if (desktop.isAlive()) desktop.destroyForcibly().waitFor();
        }
    }

    void runConnector(Path base, Path root) throws Exception {
        var process =
                minimal(
                                base.resolve("current/runtime/bin/java").toString(),
                                "-cp",
                                base.resolve("current/lib/*").toString(),
                                "p.studio.app.StudioLauncher",
                                "mcp",
                                "--project",
                                root.toRealPath().toString())
                        .start();
        try {
            String input =
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"installed-test\",\"version\":\"1\"}}}\n";
            process.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().close();
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            assertEquals(
                    "prometeu-studio",
                    new ObjectMapper()
                            .readTree(process.getInputStream())
                            .path("result")
                            .path("serverInfo")
                            .path("name")
                            .asText());
        } finally {
            process.destroyForcibly();
        }
    }

    ProcessBuilder minimal(String... args) {
        var builder = new ProcessBuilder(args).directory(temporary.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.environment().put("HOME", System.getProperty("user.home"));
        return builder;
    }

    @Test
    void closingInstalledLauncherEndsApplicationWithoutPresentingShell() throws Exception {
        Path base = temporary.resolve("Studio close test");
        ManagedStudioInstallation.install(
                Path.of(System.getProperty("studio.test.distribution")), base);
        String fixtures =
                Path.of(
                                LauncherCloseMain.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI())
                        .toString();
        Path log = temporary.resolve("launcher-close.log");
        var process =
                minimal(
                                base.resolve("current/runtime/bin/java").toString(),
                                "-Duser.home=" + Files.createDirectory(temporary.resolve("home")),
                                "-cp",
                                base.resolve("current/lib/*") + File.pathSeparator + fixtures,
                                LauncherCloseMain.class.getName())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            assertTrue(
                    process.waitFor(20, TimeUnit.SECONDS),
                    () ->
                            "Closing selection must terminate the installed application\n"
                                    + read(log));
            assertCleanExit(process, log);
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    private static void assertCleanExit(Process process, Path log) throws Exception {
        String output = Files.readString(log);
        assertEquals(0, process.exitValue(), output);
        assertFalse(
                output.contains("Exception in thread")
                        || output.contains("Main Java thread detached")
                        || output.contains("Main Java thread is detached"),
                output);
    }

    private static String read(Path log) {
        try {
            return Files.readString(log);
        } catch (IOException failure) {
            return failure.toString();
        }
    }

    private static void whenChooserAppears(Consumer<Stage> action, Consumer<Throwable> failure) {
        new AnimationTimer() {
            private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

            @Override
            public void handle(long now) {
                try {
                    var launcher =
                            Window.getWindows().stream()
                                    .filter(Stage.class::isInstance)
                                    .map(Stage.class::cast)
                                    .filter(window ->
                                            window.isShowing()
                                                    && window.getScene() != null
                                                    && window.getScene().lookup("#project-chooser")
                                                            != null)
                                    .findFirst();
                    if (launcher.isPresent()) {
                        stop();
                        action.accept(launcher.orElseThrow());
                    } else if (System.nanoTime() >= deadline) {
                        throw new AssertionError("Installed app did not show the project chooser");
                    }
                } catch (Throwable problem) {
                    stop();
                    failure.accept(problem);
                    Platform.exit();
                }
            }
        }.start();
    }

    private static void closeChooser(Stage launcher) {
        Platform.runLater(() ->
                launcher.fireEvent(new WindowEvent(launcher, WindowEvent.WINDOW_CLOSE_REQUEST)));
    }

    private static void failProbe(String message, Throwable failure) {
        new AssertionError(message, failure).printStackTrace();
        System.exit(1);
    }

    public static class LauncherCloseMain {
        public static void main(String[] args) {
            Application.launch(LauncherCloseProbe.class, args);
            if (LauncherCloseProbe.failure != null || !LauncherCloseProbe.stopped) {
                failProbe(
                        "Installed launcher must close without showing the project shell and call Application.stop",
                        LauncherCloseProbe.failure);
            }
        }
    }

    public static class LauncherCloseProbe extends p.studio.app.App {
        static boolean stopped;
        static Throwable failure;

        @Override
        public void start(Stage stage) {
            super.start(stage);
            if (stage.isShowing())
                throw new AssertionError(
                        "Project shell must stay hidden before a project is opened");
            stage.showingProperty()
                    .addListener((observable, before, showing) -> {
                        if (showing) {
                            failure =
                                    new AssertionError(
                                            "Closing selection showed the project shell");
                            Platform.exit();
                        }
                    });
            whenChooserAppears(
                    launcher -> {
                        for (String id :
                                List.of(
                                        "studio-shell",
                                        "theme-select",
                                        "language-select",
                                        "typeface-select",
                                        "scale-select")) {
                            if (launcher.getScene().lookup("#" + id) != null) {
                                throw new AssertionError("Selection contains global control " + id);
                            }
                        }
                        closeChooser(launcher);
                    },
                    problem -> failure = problem);
        }

        @Override
        public void stop() throws Exception {
            super.stop();
            stopped = true;
        }
    }

    public static class DesktopProbe {
        public static void main(String[] args) {
            Application.launch(DesktopStartupProbe.class, args);
            if (DesktopStartupProbe.failure != null) {
                failProbe("Installed desktop startup failed", DesktopStartupProbe.failure);
            }
        }
    }

    public static class DesktopStartupProbe extends p.studio.app.App {
        static Throwable failure;

        @Override
        public void start(Stage stage) {
            super.start(stage);
            whenChooserAppears(
                    launcher -> {
                        if (stage.isShowing()
                                || launcher.getScene().lookup("#studio-shell") != null
                                || launcher.getScene().lookup("#open-project") == null) {
                            throw new AssertionError(
                                    "Installed app did not open the new project chooser");
                        }
                        closeChooser(launcher);
                    },
                    problem -> failure = problem);
        }
    }
}
