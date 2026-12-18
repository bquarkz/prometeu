package p.studio.app.install;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** One versioned application installation; client entries always refer to current. */
public final class ManagedStudioInstallation {
    public static final class MissingInstallation extends IOException {
        public MissingInstallation() {
            super(
                    "Studio installation is missing. In the Studio checkout, run ./gradlew :prometeu-app:stageStudioInstallation, then prepare the assistant again. If using an isolated installation, set -Dstudio.installationRoot to that installation in the desktop VM options.");
        }
    }

    private ManagedStudioInstallation() {}

    public static Path defaultRoot() {
        return Path.of(
                        System.getProperty(
                                "studio.installationRoot",
                                Path.of(
                                                System.getProperty("user.home"),
                                                "Library",
                                                "Application Support",
                                                "Prometeu",
                                                "Studio")
                                        .toString()))
                .toAbsolutePath();
    }

    public static void ensureAvailable(Path base) throws Exception {
        if (Files.isExecutable(base.resolve("current/runtime/bin/java"))
                && Files.isDirectory(base.resolve("current/lib"))) return;
        Path location =
                Path.of(
                        ManagedStudioInstallation.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        if (!Files.isRegularFile(location)
                || !Files.isDirectory(location.getParent().getParent().resolve("runtime")))
            throw new MissingInstallation();
        install(location.getParent().getParent(), base);
    }

    public static synchronized Path install(Path source, Path base) throws Exception {
        source = source.toRealPath();
        Files.createDirectories(base.resolve("versions"));
        Path version = base.resolve("versions").resolve(UUID.randomUUID().toString());
        Files.createDirectory(version);
        for (String part : List.of("lib", "runtime", "tools")) {
            if (!Files.isDirectory(source.resolve(part))) {
                if (part.equals("tools")) continue; // Older distributions predate bundled tools.
                throw new IOException("Incomplete Studio distribution");
            }
            try (var paths = Files.walk(source.resolve(part))) {
                for (Path from : paths.toList()) {
                    Path to = version.resolve(source.relativize(from));
                    if (Files.isDirectory(from)) Files.createDirectories(to);
                    else Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
        var process =
                new ProcessBuilder(
                                version.resolve("runtime/bin/java").toString(),
                                "-cp",
                                version.resolve("lib/*").toString(),
                                "p.studio.app.install.StudioInstallationProbe")
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Installation validation timed out");
        }
        if (process.exitValue() != 0) throw new IOException("Installation validation failed");
        Path link = base.resolve(".current-" + UUID.randomUUID());
        try {
            Files.createSymbolicLink(
                    link, base.toAbsolutePath().relativize(version.toAbsolutePath()));
            Files.move(
                    link,
                    base.resolve("current"),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(link);
        }
        return version;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2)
            throw new IllegalArgumentException("distribution and installation root required");
        install(Path.of(args[0]), Path.of(args[1]));
    }
}
