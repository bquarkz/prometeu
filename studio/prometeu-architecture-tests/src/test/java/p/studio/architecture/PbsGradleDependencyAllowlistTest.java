package p.studio.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PbsGradleDependencyAllowlistTest {
    private static final Pattern PBS_PROJECT_DEP =
            Pattern.compile(
                    "(\\w+)\\(\\s*project\\(\\s*\""
                            + Pattern.quote(PbsModuleOrigins.PBS_GRADLE_PATH)
                            + "\"\\s*\\)");
    private static final Map<String, Set<String>> ALLOWED_CONFIGURATIONS =
            Map.of(
                    ":prometeu-compiler:prometeu-frontend-registry",
                            Set.of("implementation", "api"),
                    ":prometeu-architecture-tests", Set.of("testImplementation"));

    @Test
    void onlyAllowlistedProjectsMayDependOnThePbsFrontendModule() throws IOException {
        final var repoRoot = locateRepoRoot();
        final var violations = new ArrayList<String>();

        try (final var paths = Files.walk(repoRoot)) {
            paths.filter(path -> path.getFileName().toString().equals("build.gradle.kts"))
                    .filter(path -> !path.toString().contains("/buildSrc/"))
                    .filter(path -> !path.toString().contains("/build/"))
                    .forEach(path -> collectViolations(repoRoot, path, violations));
        }

        assertTrue(
                violations.isEmpty(),
                "PBS Gradle project dependency allowlist violated: " + violations);
    }

    private static void collectViolations(
            final Path repoRoot, final Path buildFile, final ArrayList<String> violations) {
        final var projectPath = toProjectPath(repoRoot, buildFile);
        if (PbsModuleOrigins.PBS_GRADLE_PATH.equals(projectPath)) {
            return;
        }

        final String content;
        try {
            content = Files.readString(buildFile);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read " + buildFile, e);
        }

        final var matcher = PBS_PROJECT_DEP.matcher(content);
        while (matcher.find()) {
            final var configuration = matcher.group(1);
            final var allowed = ALLOWED_CONFIGURATIONS.getOrDefault(projectPath, Set.of());
            if (!allowed.contains(configuration)) {
                violations.add(
                        projectPath + " " + configuration + " " + PbsModuleOrigins.PBS_GRADLE_PATH);
            }
        }
    }

    private static String toProjectPath(final Path repoRoot, final Path buildFile) {
        final var relative =
                repoRoot.relativize(buildFile.getParent()).toString().replace('\\', '/');
        if (relative.isEmpty() || ".".equals(relative)) {
            return ":";
        }
        return ":" + relative.replace('/', ':');
    }

    private static Path locateRepoRoot() {
        var cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (cursor != null) {
            final var hasDocs = Files.isDirectory(cursor.resolve("../docs/specs/compiler"));
            final var hasCompiler = Files.isDirectory(cursor.resolve("prometeu-compiler"));
            if (hasDocs && hasCompiler) {
                return cursor;
            }
            cursor = cursor.getParent();
        }
        fail("could not locate repository root from working directory");
        throw new IllegalStateException("unreachable");
    }
}
