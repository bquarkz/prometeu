package p.studio.app.shipper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.core.shipper.ManifestExecution;

/** Invokes the manifest operation on the same CLI used by compile and pack. */
public final class NativeManifestExecution implements ManifestExecution {
    private final RuntimeSettingsStore settings;

    public NativeManifestExecution(RuntimeSettingsStore settings) {
        this.settings = Objects.requireNonNull(settings);
    }

    @Override
    public Path prepare(
            ProjectReference project,
            Path output,
            List<String> capabilities,
            ProjectLocalStudioSetup setup)
            throws IOException {
        String installation = settings.resolve(setup == null ? null : setup.prometeuRuntimePath());
        String name =
                System.getProperty("os.name").startsWith("Windows") ? "prometeu.exe" : "prometeu";
        Path executable = Path.of(installation).resolve(name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
            throw new IOException("Runtime CLI not found: " + executable);
        var command =
                new ArrayList<>(
                        List.of(
                                executable.toString(),
                                "prepare-cartridge",
                                "--project",
                                project.rootPath().toString(),
                                "--output",
                                output.toString(),
                                "--title",
                                project.name(),
                                "--app-version",
                                project.version(),
                                "--app-mode",
                                project.target().exportReferenceName()));
        for (String capability : capabilities) command.addAll(List.of("--capability", capability));
        try {
            var process =
                    p.infra.process.ProcessExecutor.execute(
                            new p.infra.process.ProcessExecutor.Request(
                                    executable,
                                    command.subList(1, command.size()),
                                    null,
                                    java.util.Map.of(),
                                    java.time.Duration.ofMinutes(2),
                                    1024 * 1024));
            if (process.exitCode() != 0)
                throw new IOException(
                        "Native manifest preparation failed: "
                                + (process.stdout().text()
                                                + (process.stdout().truncated()
                                                        ? " [stdout truncated]"
                                                        : "")
                                                + process.stderr().text()
                                                + (process.stderr().truncated()
                                                        ? " [stderr truncated]"
                                                        : ""))
                                        .strip());
            Path result = output.resolve("manifest.json");
            if (!Files.isRegularFile(result))
                throw new IOException("Native manifest preparation did not produce " + result);
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Manifest preparation cancelled");
        }
    }
}
