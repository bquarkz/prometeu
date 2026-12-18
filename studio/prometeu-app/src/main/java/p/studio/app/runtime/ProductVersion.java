package p.studio.app.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import p.infra.process.ProcessExecutor;
import p.infra.process.ProcessExecutor.Request;

/** Product compatibility is independent of cartridge and protocol versions. */
public final class ProductVersion {
    private ProductVersion() {}

    public static String studio() {
        try (var input = ProductVersion.class.getResourceAsStream("/product-version.txt")) {
            if (input == null) throw new IllegalStateException("Studio product version is missing");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read Studio product version", failure);
        }
    }

    public static void requireCompatible(String installation) {
        String expected = studio();
        String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        for (String name : new String[] {"prometeu", "prometeu-runtime", "prometeu-headless"}) {
            Path executable = Path.of(installation).resolve(name + suffix);
            if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
                throw new IllegalArgumentException("Runtime executable not found: " + executable);
            try {
                var process =
                        ProcessExecutor.execute(
                                new Request(
                                        executable.toAbsolutePath(),
                                        List.of("--version"),
                                        null,
                                        Map.of(),
                                        Duration.ofSeconds(10),
                                        65536));
                String output = (process.stdout().text() + process.stderr().text()).trim();
                int separator = output.lastIndexOf(' ');
                if ((process.stdout().truncated() || process.stderr().truncated())
                        || process.exitCode() != 0
                        || separator < 0
                        || !output.substring(separator + 1).equals(expected))
                    throw new IllegalArgumentException(
                            "Runtime product version does not match Studio "
                                    + expected
                                    + ": "
                                    + executable);
            } catch (IOException failure) {
                throw new IllegalArgumentException(
                        "Cannot check runtime version: " + executable, failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalArgumentException(
                        "Runtime version check interrupted", interrupted);
            }
        }
    }
}
