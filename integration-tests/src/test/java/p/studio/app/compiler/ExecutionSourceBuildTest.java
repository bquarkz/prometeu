package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.*;

class ExecutionSourceBuildTest {
    @TempDir Path root;

    @Test
    void capturesProjectDependencyAndSdkWithDistinctLogicalOriginsAndRejectsOversizedInput()
            throws Exception {
        Files.createDirectories(root.resolve("src"));
        Path dependency =
                Files.createDirectories(root.resolve(".workspace/repos/lib/src/probe"))
                        .getParent()
                        .getParent();
        Files.writeString(root.resolve(".workspace/repos/registry.json"), "{}");
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[{"path":".workspace/repos/lib"}]}
                """);
        Files.writeString(
                dependency.resolve("prometeu.json"),
                """
                {"name":"lib","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(
                dependency.resolve("src/probe/main.pbs"), "fn value() -> int { return 42; }");
        Files.writeString(dependency.resolve("src/probe/mod.barrel"), "pub fn value() -> int;");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String text =
                "import { value } from @lib:probe;\nimport { math } from @sdk:math;\n[Frame] fn frame() -> void { let number = math.abs(value()); }\n";
        Path main = root.resolve("src/main.pbs");
        Files.writeString(main, text);
        var project = new ProjectReference("app", "1", "pbs", 1, ProjectTarget.Game, root);
        var adapter = InstalledCompilerGateway.create(null);
        var build = adapter.compile(project, ignored -> {});
        var capture = build.executionSources();
        assertEquals(
                ExecutionSources.digest(Files.readAllBytes(build.bytecodeArtifact())),
                capture.programSha256());
        assertTrue(
                capture.sources().values().stream()
                        .anyMatch(s ->
                                s.kind().equals("dependency")
                                        && s.logicalPath().startsWith("@lib:")));
        assertTrue(capture.sources().values().stream().anyMatch(s -> s.kind().equals("sdk")));
        Files.delete(main);
        assertTrue(capture.sources().values().stream().anyMatch(s -> s.text().equals(text)));
        assertFalse(build.context().toString().contains("let number"));
        Files.writeString(
                main,
                "[Frame] fn frame() -> void {}\n//" + "x".repeat(ExecutionSources.MAX_FILE_BYTES));
        var failure =
                assertThrows(
                        IllegalStateException.class, () -> adapter.compile(project, ignored -> {}));
        assertTrue(failure.getMessage().contains("source byte limit"), failure.toString());
        assertTrue(
                capture.sources().values().stream()
                        .anyMatch(s ->
                                s.sha256()
                                        .equals(
                                                ExecutionSources.digest(
                                                        text.getBytes(StandardCharsets.UTF_8)))));
    }
}
