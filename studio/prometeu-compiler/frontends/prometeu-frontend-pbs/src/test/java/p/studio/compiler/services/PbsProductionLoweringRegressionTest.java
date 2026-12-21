package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import p.studio.AppMode;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.source.diagnostics.*;
import p.studio.compiler.source.tables.*;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class PbsProductionLoweringRegressionTest {
    @TempDir Path root;

    static Stream<String> cases() throws Exception {
        try (var input =
                PbsProductionLoweringRegressionTest.class.getResourceAsStream(
                        "/production-regressions/cases.json")) {
            byte[] corpus = input.readAllBytes();
            // Pre-manifest-v2 corpus SHA-256:
            // 0ad291942af21e990f5cae3348a5be368dee865aa2843ba0d0effd1a9136cb87.
            // Each case retains its previousSourceSha256 to link the original file map.
            assertEquals(
                    "04162a1a2293af174ad551dd5a4e592445cb79d24b9fdafabed3f11a48e44c45",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(corpus)));
            return new ObjectMapper()
                    .readTree(corpus).path("cases").findValuesAsText("id").stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void originalCorpusKeepsSourceAndExpectedFrontendResult(String id) throws Exception {
        var corpus =
                new ObjectMapper()
                        .readTree(
                                getClass()
                                        .getResourceAsStream("/production-regressions/cases.json"));
        JsonNode example = null;
        for (var c : corpus.path("cases")) if (c.path("id").asText().equals(id)) example = c;
        assertNotNull(example);
        checkCase(example);
    }

    static Stream<String> focusedCases() throws Exception {
        return new ObjectMapper()
                        .readTree(
                                PbsProductionLoweringRegressionTest.class.getResourceAsStream(
                                        "/production-regressions/focused-cases.json"))
                        .path("cases")
                        .findValuesAsText("id")
                        .stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("focusedCases")
    void focusedContextVisibilityAndSharedIdentity(String id) throws Exception {
        var examples =
                new ObjectMapper()
                        .readTree(
                                getClass()
                                        .getResourceAsStream(
                                                "/production-regressions/focused-cases.json"))
                        .path("cases");
        for (var example : examples)
            if (example.path("id").asText().equals(id)) {
                checkCase(example);
                return;
            }
        fail("Unknown focused case " + id);
    }

    void checkCase(JsonNode example) throws Exception {
        var id = example.path("id").asText();
        var files = new LinkedHashMap<String, String>();
        var entries = example.path("files").fields();
        while (entries.hasNext()) {
            var entry = entries.next();
            files.put(entry.getKey(), entry.getValue().asText());
        }
        var result = compile(files);
        assertEquals(
                example.path("expectedCompile").asText().equals("rejected"),
                result.diagnostics().hasErrors(),
                id + ": " + result.diagnostics().asCollection());
        if (id.equals("F3-global"))
            assertEquals(
                    1,
                    result.backend().getGlobals().stream()
                            .filter(g -> g.name().equals("count"))
                            .count());
        for (var entry : files.entrySet())
            assertEquals(entry.getValue(), Files.readString(root.resolve(entry.getKey())));
    }

    @Test
    void expectedReturnOverloadsRemainContextual() throws Exception {
        var result =
                compile(
                        Map.of(
                                "src/mod.barrel",
                                "pub fn frame() -> void;\n",
                                "src/main.pbs",
                                """
                                declare struct Probe() { fn value() -> int { return 1; } fn value() -> bool { return true; } }
                                declare global data: Probe = new Probe();
                                fn check() -> bool { return data.value(); }
                                [Frame] fn frame() -> void { let number: int=data.value(); let flag: bool=data.value(); if !check() || !flag || number!=1 { let failure=1/0; } }
                                """));
        assertFalse(
                result.diagnostics().hasErrors(), result.diagnostics().asCollection().toString());
    }

    @Test
    void admittedSiblingConstantsAreMaterializedInCallsAndArithmetic() throws Exception {
        var result =
                compile(
                        Map.of(
                                "src/mod.barrel",
                                        "pub fn frame() -> void; mod const HOME_X; mod const HOME_Y; mod const SCALE;",
                                "src/settings.pbs",
                                        "declare const HOME_X:int=64; declare const HOME_Y:int=256; declare const SCALE:int=256;",
                                "src/main.pbs",
                                        """
                                        declare struct Position(pub mut x:int,pub mut y:int) {
                                            fn reset(x:int,y:int)->void { this.x=x*SCALE; this.y=y*SCALE; }
                                        }
                                        declare global position:Position=new Position(0,0);
                                        [Frame] fn frame()->void {
                                            position.reset(HOME_X,HOME_Y);
                                            if position.x!=16384 || position.y!=65536 { let failure=1/0; }
                                        }
                                        """));
        assertFalse(
                result.diagnostics().hasErrors(), result.diagnostics().asCollection().toString());
    }

    record Compiled(IRBackend backend, DiagnosticSink diagnostics) {}

    Compiled compile(Map<String, String> sources) throws Exception {
        root = root.toRealPath();
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var owner =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("caseapp")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.from(root.resolve("src")))
                                .build());
        for (var entry : sources.entrySet()) {
            var path = root.resolve(entry.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, entry.getValue());
            if (entry.getKey().endsWith(".pbs") || entry.getKey().endsWith(".barrel"))
                files.register(
                        new SourceHandle(
                                owner,
                                root.relativize(path),
                                path,
                                Files.size(path),
                                0,
                                SourceProviderFactory.filesystem()));
        }
        var diagnostics = DiagnosticSink.empty();
        var backend =
                new PbsFrontendPhaseService()
                        .compile(
                                new FrontendPhaseContext(
                                        projects,
                                        files,
                                        new BuildStack(ReadOnlyList.from(owner)),
                                        1,
                                        AppMode.Game),
                                diagnostics,
                                LogAggregator.empty(),
                                BuildingIssueSink.empty());
        return new Compiled(backend, diagnostics);
    }
}
