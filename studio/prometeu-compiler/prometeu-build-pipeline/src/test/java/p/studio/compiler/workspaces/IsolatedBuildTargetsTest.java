package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.logs.LogAggregator;

class IsolatedBuildTargetsTest {
    @TempDir Path root;

    @BeforeEach
    void fixture() throws Exception {
        root = root.toRealPath();
        write(
                "prometeu.json",
                """
                {"name":"fixture","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[],
                 "testTargets":{"schemaVersion":1,"targets":[
                  {"id":"life","entrypoint":"tests/life/main.pbs","sourceRoots":["src","tests/life"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["health"],"logTag":41000},
                  {"id":"shop-save","entrypoint":"tests/shop/main.pbs","sourceRoots":["src","tests/shop"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["save"],"logTag":41001}]}}
                """);
        write("src/main.pbs", "[Frame] fn frame() -> void {}\n");
        write("src/mod.barrel", "pub fn frame() -> void;\n");
        write("src/domain/main.pbs", "fn alive() -> bool { return true; }\n");
        write("src/domain/mod.barrel", "pub fn alive() -> bool;\n");
        write(
                "tests/life/main.pbs",
                "import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let health: bool = check(alive()); }\n");
        write(
                "tests/shop/main.pbs",
                "import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let saved: bool = check(alive()); }\n");
        write("tests/support/assert/main.pbs", "fn check(value: bool) -> bool { return value; }\n");
        write("tests/support/assert/mod.barrel", "pub fn check(value: bool) -> bool;\n");
    }

    BuilderPipelineContext context(String target) {
        return BuilderPipelineContext.fromConfig(
                new BuilderPipelineConfig(
                        false,
                        root.toString(),
                        "core-v1",
                        SourceProviderFactory.filesystem(),
                        target));
    }

    @Test
    void selectedEntrypointOwnsFrameAndOrdinaryModuleVisibilityStillApplies() throws Exception {
        write("tests/life/main.pbs", "fn helper() -> void {}\n");
        write("tests/life/driver.pbs", "[Frame] fn frame() -> void {}\n");
        var invalid =
                BuilderPipelineService.INSTANCE.analyze(context("life"), LogAggregator.empty());
        assertTrue(
                invalid.diagnostics().stream()
                        .anyMatch(i -> i.getCode().equals("E_SEM_TEST_TARGET_ENTRYPOINT")));
        Files.delete(root.resolve("tests/life/driver.pbs"));
        write("src/private/main.pbs", "fn secret() -> int { return 42; }\n");
        write("src/private/mod.barrel", "");
        write(
                "tests/life/main.pbs",
                "import { secret } from @fixture:private; [Frame] fn frame() -> void { let value: int = secret(); }\n");
        assertTrue(
                BuilderPipelineService.INSTANCE
                        .analyze(context("life"), LogAggregator.empty())
                        .diagnostics()
                        .stream()
                        .anyMatch(BuildingIssue::isError));
    }

    @Test
    void exactExclusionsAndCanonicalSourceScopeAreValidatedBeforeCompiling() throws Exception {
        assertThrows(
                BuildException.class,
                () ->
                        BuilderPipelineService.INSTANCE
                                .withBackend((context, logs) -> {
                                    throw new AssertionError("backend must not run");
                                })
                                .compile(context("missing"), LogAggregator.empty()));
        var manifest = Files.readString(root.resolve("prometeu.json"));
        write(
                "prometeu.json",
                manifest.replace(
                        "\"exclusions\":[\"src/main.pbs\"]",
                        "\"exclusions\":[\"src/missing.pbs\"]"));
        assertThrows(
                BuildException.class,
                () ->
                        BuilderPipelineService.INSTANCE
                                .withBackend((context, logs) -> {
                                    throw new AssertionError("backend must not run");
                                })
                                .compile(context("life"), LogAggregator.empty()));
        write(
                "prometeu.json",
                manifest.replace(
                        "\"sourceRoots\":[\"src\",\"tests/life\"]",
                        "\"sourceRoots\":[\"src\",\"tests/escape\"]"));
        Path external = Files.createTempDirectory("outside-target-");
        try {
            Files.createSymbolicLink(root.resolve("tests/escape"), external);
            assertThrows(
                    BuildException.class,
                    () ->
                            BuilderPipelineService.INSTANCE
                                    .withBackend((context, logs) -> {
                                        throw new AssertionError("backend must not run");
                                    })
                                    .compile(context("life"), LogAggregator.empty()));
        } finally {
            Files.deleteIfExists(external);
        }
    }

    void write(String path, String text) throws Exception {
        var file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    Set<String> paths(BuilderPipelineContext ctx) {
        var result = new HashSet<String>();
        for (var file : ctx.fileTable.values())
            if (file.getCanonPath().startsWith(root))
                result.add(root.relativize(file.getCanonPath()).toString());
        return result;
    }

    Map<String, String> hashes() throws Exception {
        var result = new TreeMap<String, String>();
        try (var files = Files.walk(root)) {
            for (var f : files.filter(Files::isRegularFile).toList())
                result.put(
                        root.relativize(f).toString(),
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(Files.readAllBytes(f))));
        }
        return result;
    }
}
