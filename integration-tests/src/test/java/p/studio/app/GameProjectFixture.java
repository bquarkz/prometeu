package p.studio.app;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Copies the authored inputs of an example into a disposable Studio project. */
public final class GameProjectFixture {
    private GameProjectFixture() {}

    public static Path sample(String name) {
        String studioRoot = System.getProperty("studio.test.studioRoot");
        if (studioRoot != null) {
            Path sample = Path.of(studioRoot, "test-projects", name);
            if (Files.isRegularFile(sample.resolve("prometeu.json"))) return sample;
        }
        for (Path parent = Path.of("").toAbsolutePath();
                parent != null;
                parent = parent.getParent()) {
            Path sample = parent.resolve("test-projects").resolve(name);
            if (Files.isRegularFile(sample.resolve("prometeu.json"))) return sample;
        }
        throw new IllegalStateException("Sample project is unavailable: " + name);
    }

    public static void copy(Path source, Path target) throws IOException {
        Files.createDirectories(target);
        Files.copy(
                source.resolve("prometeu.json"), target.resolve("prometeu.json"), REPLACE_EXISTING);
        for (String directory : List.of("src", "scenes", "prefabs", "assets", "i18n", "sources")) {
            var from = source.resolve(directory);
            if (!Files.isDirectory(from)) continue;
            try (var files = Files.walk(from)) {
                for (var file : files.filter(Files::isRegularFile).toList()) {
                    var relative = source.relativize(file);
                    if (relative.equals(Path.of("assets/.prometeu/cache.json"))) continue;
                    var destination = target.resolve(relative);
                    Files.createDirectories(destination.getParent());
                    Files.copy(file, destination, REPLACE_EXISTING);
                }
            }
        }
    }
}
