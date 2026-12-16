package p.studio.app.shipper;

import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.core.shipper.ManifestExecution;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/** Invokes the manifest operation on the same CLI used by compile and pack. */
public final class NativeManifestExecution implements ManifestExecution {
    private final RuntimeSettingsStore settings;
    public NativeManifestExecution(RuntimeSettingsStore settings) { this.settings = Objects.requireNonNull(settings); }
    @Override public Path prepare(ProjectReference project, Path output, List<String> capabilities, ProjectLocalStudioSetup setup) throws IOException {
        String installation = settings.resolve(setup == null ? null : setup.prometeuRuntimePath());
        String name = System.getProperty("os.name").startsWith("Windows") ? "prometeu.exe" : "prometeu";
        Path executable = Path.of(installation).resolve(name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable)) throw new IOException("Runtime CLI not found: " + executable);
        var command = new ArrayList<>(List.of(executable.toString(), "prepare-cartridge", "--project", project.rootPath().toString(), "--output", output.toString(), "--title", project.name(), "--app-version", project.version(), "--app-mode", project.target().exportReferenceName()));
        for (String capability : capabilities) command.addAll(List.of("--capability", capability));
        Path log = Files.createTempFile("prometeu-manifest-", ".log");
        try {
            var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                int exit = process.waitFor();
                if (exit != 0) throw new IOException("Native manifest preparation failed: " + Files.readString(log).strip());
            } catch (InterruptedException interrupted) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new CancellationException("Manifest preparation cancelled");
            }
            Path result = output.resolve("manifest.json");
            if (!Files.isRegularFile(result)) throw new IOException("Native manifest preparation did not produce " + result);
            return result;
        } finally { Files.deleteIfExists(log); }
    }
}
