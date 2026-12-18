package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.app.install.ManagedStudioInstallation;

@Tag("integration")
class InstalledEditorQualificationTest {
    @TempDir Path outside;

    @Test
    void installedDesktopEditsHandsOffAndRecoversOutsideTheCheckout() throws Exception {
        Path installation =
                ManagedStudioInstallation.install(
                        Path.of(System.getProperty("studio.test.distribution")),
                        outside.resolve("Studio installation"));
        Path probes = Files.createDirectory(outside.resolve("probe-classes"));
        copyProbe(probes, InstalledEditorProbe.class);
        copyProbe(probes, InstalledEditorProbe.Desktop.class);
        copyProbe(probes, InstalledEditorProbe.MemorySettings.class);
        copyProbe(probes, InstalledEditorProbe.McpClient.class);
        Files.createDirectory(outside.resolve("home"));
        run(
                installation,
                probes,
                "edit",
                0,
                "Edit, undo, save, move, rename, MCP handoff and installed SDK verified");
        run(installation, probes, "checkpoint", 42, "Private dirty checkpoint acknowledged");
        run(
                installation,
                probes,
                "recover",
                0,
                "Dirty text restored across installed JVMs and saved explicitly");
    }

    private static void copyProbe(Path destination, Class<?> probe) throws Exception {
        String resource = probe.getName().replace('.', '/') + ".class";
        Path target = destination.resolve(resource);
        Files.createDirectories(target.getParent());
        try (var bytes = probe.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(bytes, resource);
            Files.copy(bytes, target);
        }
    }

    private void run(Path installation, Path probes, String phase, int exitCode, String marker)
            throws Exception {
        Path log = outside.resolve(phase + ".log");
        Path home = outside.resolve("home");
        var builder =
                new ProcessBuilder(
                                installation.resolve("runtime/bin/java").toString(),
                                "--enable-native-access=ALL-UNNAMED",
                                "-Duser.home=" + home,
                                "-Duser.language=en",
                                "-Duser.country=US",
                                "-Djava.awt.headless=false",
                                "-Dstudio.installationRoot=" + installation.getParent().getParent(),
                                "-cp",
                                installation.resolve("lib/*") + File.pathSeparator + probes,
                                InstalledEditorProbe.class.getName(),
                                installation.toString(),
                                phase)
                        .directory(outside.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile());
        builder.environment().put("HOME", home.toString());
        var process = builder.start();
        try {
            assertTrue(
                    process.waitFor(90, TimeUnit.SECONDS),
                    () -> phase + " timed out\n" + read(log));
            String output = Files.readString(log);
            System.out.print(output);
            assertEquals(exitCode, process.exitValue(), output);
            assertTrue(output.contains(marker), output);
            assertFalse(
                    output.contains("Main Java thread detached")
                            || output.contains("Main Java thread is detached")
                            || output.contains("Exception in thread"),
                    output);
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    private static String read(Path log) {
        try {
            return Files.readString(log);
        } catch (IOException failure) {
            return failure.toString();
        }
    }
}
