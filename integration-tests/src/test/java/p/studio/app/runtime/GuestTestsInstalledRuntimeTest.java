package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.studio.AppMode;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.project.ProjectLocalStudioSetupStore;

/** Actual installed provider and PBS/compiler/packer/shared runner; no simulated protocol. */
@Tag("integration")
class GuestTestsInstalledRuntimeTest {
    @TempDir Path root;
    ConfigurableApplicationContext app;
    ProjectSession session;
    GuestTestTools tests;
    ObjectMapper mapper;
    String task;

    @BeforeEach
    void open() throws Exception {
        root = root.toRealPath();
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank(), "Select an installed protocol 1.2 runtime");
        String prefix = "pbs:example:game:1:isolated-tests/";
        for (var ref :
                FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, AppMode.Game)) {
            if (ref.id().startsWith(prefix)) {
                Path dest = root.resolve(ref.id().substring(prefix.length()));
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, ref.text());
            }
        }
        app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(true)
                        .run();
        var project = app.getBean(ProjectCatalog.class).openProject(root);
        app.getBean(ProjectLocalStudioSetupStore.class)
                .save(project, new ProjectLocalStudioSetup(install, null));
        session = app.getBean(ProjectSessionFactory.class).open(project);
        tests = app.getBean(GuestTestTools.class);
        mapper = app.getBean(ObjectMapper.class);
    }

    @AfterEach
    void close() {
        try {
            if (session != null) session.close();
        } finally {
            if (app != null) app.close();
        }
    }

    GuestTestTools.Request request(String target, long maxFrames) {
        return new GuestTestTools.Request(
                target, maxFrames, 1, 30_000, GuestTestTools.Media.memory_fresh, null, false);
    }

    GuestTestTools.View await(String request) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        do {
            var result = tests.get(root, task, new OperationLookup(null, request));
            if (result.workerTerminated()) return result;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Guest test worker did not terminate");
    }

    @Test
    void
            realLifePassAndDeliberateFailureHaveSeparateFreshSessionsAndPreserveProductionAndUserMedia()
                    throws Exception {
        var production = Files.readAllBytes(root.resolve("src/main.pbs"));
        var barrel = Files.readAllBytes(root.resolve("src/mod.barrel"));
        Path personal = root.resolve(".studio/memcard.pmc");
        Files.createDirectories(personal.getParent());
        Files.writeString(personal, "personal image must remain byte identical");
        byte[] personalBytes = Files.readAllBytes(personal);
        session.automation().grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
        task = app.getBean(TaskTools.class).acquire(root).task().value();
        assertEquals(2, tests.targets(root, task).targets().size());
        var started = tests.start(root, task, "pass", request("life", 20));
        assertEquals(
                started.operation().id(),
                tests.start(root, task, "pass", request("life", 20)).operation().id());
        assertEquals(
                AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                assertThrows(
                                AutomationException.class,
                                () -> tests.start(root, task, "pass", request("life-fail", 20)))
                        .failure()
                        .code());
        var passed = await("pass");
        assertNotNull(passed.result());
        assertEquals(
                GuestTests.CaseState.passed,
                passed.result().verdict(),
                String.valueOf(passed.result()));
        assertEquals(8, passed.result().transcript().size());
        assertEquals(2, passed.result().cases().size());
        assertEquals(true, passed.result().context().get("runtimeClosed"));
        assertNotNull(passed.result().context().get("captureArtifactId"));
        tests.start(root, task, "fail", request("life-fail", 20));
        var failed = await("fail");
        assertEquals(
                GuestTests.CaseState.failed,
                failed.result().verdict(),
                String.valueOf(failed.result()));
        assertNull(failed.result().failure());
        assertNotEquals(passed.result().sessionId(), failed.result().sessionId());
        assertNotEquals(passed.result().buildId(), failed.result().buildId());
        assertEquals(GuestTests.CaseState.failed, failed.result().cases().getFirst().state());
        assertEquals(
                8, tests.transcript(root, task, new OperationLookup(null, "pass"), 0, 128).total());
        assertArrayEquals(personalBytes, Files.readAllBytes(personal));
        assertArrayEquals(production, Files.readAllBytes(root.resolve("src/main.pbs")));
        assertArrayEquals(barrel, Files.readAllBytes(root.resolve("src/mod.barrel")));
        assertTrue(
                Files.isRegularFile(
                        root.resolve(".studio/test-runs")
                                .resolve(passed.runId())
                                .resolve("result.json")));
        var output = Path.of("build/guest-tests-qualification");
        Files.createDirectories(output);
        mapper.writeValue(output.resolve("life-pass.json").toFile(), passed.result());
        mapper.writeValue(output.resolve("life-known-fail.json").toFile(), failed.result());
        String artifact = String.valueOf(passed.result().context().get("captureArtifactId"));
        String checkpointSource =
                "import { Log } from @sdk:log;\ndeclare global tick: int=0;\n[Frame] fn frame() -> void { if tick==0 {"
                        + emit("suite_start", 0, null, Map.of())
                        + emit("case_start", 1, "image", Map.of())
                        + emit(
                                "assertion",
                                2,
                                "image",
                                Map.of(
                                        "name",
                                        "reference",
                                        "message",
                                        "Retained checkpoint",
                                        "passed",
                                        true))
                        + emit("checkpoint", 3, "image", Map.of("artifactId", artifact))
                        + "} else if tick==1 {"
                        + emit("case_end", 4, "image", Map.of())
                        + emit("suite_end", 5, null, Map.of("eventCount", 6))
                        + "} tick+=1; }\n";
        addTarget("checkpoint", checkpointSource, List.of("image"));
        tests.start(root, task, "checkpoint", request("checkpoint", 20));
        var checkpoint = await("checkpoint");
        assertEquals(
                GuestTests.CaseState.passed,
                checkpoint.result().verdict(),
                String.valueOf(checkpoint.result()));
        assertEquals(List.of(artifact), checkpoint.result().cases().getFirst().checkpointIds());
        var original = app.getBean(EvidenceTools.class).metadata(root, task, artifact).artifact();
        assertEquals(passed.result().sessionId(), original.provenance().get("sessionId"));
        assertEquals(passed.operation().id().value(), original.provenance().get("operationId"));
        assertNotEquals(checkpoint.result().sessionId(), original.provenance().get("sessionId"));
        mapper.writeValue(
                output.resolve("original-checkpoint-reference.json").toFile(), checkpoint.result());
        var ordinary = app.getBean(TaskTools.class);
        ordinary.build(root, task, "production-after-test");
        TrackedOperation built;
        do {
            built =
                    ordinary.operation(
                            root, task, new OperationLookup(null, "production-after-test"));
            Thread.sleep(5);
        } while (!built.workerTerminated());
        assertTrue(built.buildResult().success(), built.buildResult().diagnostics().toString());
        assertEquals("production", built.buildResult().context().get("targetId"));
        ordinary.headless(root, task, TaskTools.HeadlessAction.BOOT, built.buildId(), Map.of());
        ordinary.advance(root, task, "ordinary-frame", 1);
        TrackedOperation frame;
        do {
            frame = ordinary.operation(root, task, new OperationLookup(null, "ordinary-frame"));
            Thread.sleep(5);
        } while (!frame.workerTerminated());
        assertEquals(AutomationOutcome.Kind.SUCCEEDED, frame.runtimeResult().kind());
        ordinary.headless(root, task, TaskTools.HeadlessAction.SHUTDOWN, null, Map.of());
        app.getBean(TaskTools.class)
                .release(root, task)
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS);
        assertThrows(
                ControlDeniedException.class,
                () -> tests.get(root, task, new OperationLookup(null, "pass")));
        assertEquals(
                GuestTests.CaseState.passed,
                tests.get(root, null, new OperationLookup(null, "pass")).result().verdict());
    }

    void addTarget(String id, String source, List<String> cases) throws Exception {
        Path path = root.resolve("tests/" + id + "/main.pbs");
        Files.createDirectories(path.getParent());
        Files.writeString(path, source);
        var manifest = (ObjectNode) mapper.readTree(root.resolve("prometeu.json").toFile());
        var array = (ArrayNode) manifest.path("testTargets").path("targets");
        var target =
                array.addObject()
                        .put("id", id)
                        .put("entrypoint", "tests/" + id + "/main.pbs")
                        .put("logTag", 41000);
        target.putArray("sourceRoots").add("src").add("tests/" + id);
        target.putArray("supportRoots");
        target.putArray("exclusions").add("src/main.pbs");
        target.set("cases", mapper.valueToTree(cases));
        mapper.writeValue(root.resolve("prometeu.json").toFile(), manifest);
    }

    @Test
    void timeoutAndCancellationFinishWorkersWithoutInventingASuccessfulSuite() throws Exception {
        addTarget("waiting", "[Frame] fn frame() -> void {}\n", List.of("never"));
        tests.start(root, null, "timeout", request("waiting", 1));
        var timeout = await("timeout");
        assertEquals(GuestTests.Completion.timed_out, timeout.result().completion());
        assertEquals(GuestTests.CaseState.not_run, timeout.result().cases().getFirst().state());
        assertFalse(timeout.runtimeRetained());
        var started = tests.start(root, null, "cancel", request("waiting", 100_000));
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (tests.get(root, null, new OperationLookup(null, "cancel"))
                                .progress()
                                .completedFrames()
                        < 2
                && System.nanoTime() < end) Thread.sleep(5);
        assertTrue(tests.cancel(root, null, started.operation().id().value()));
        var cancelled = await("cancel");
        assertEquals(GuestTests.Completion.cancelled, cancelled.result().completion());
        assertFalse(cancelled.runtimeRetained());
        assertEquals(0, session.automation().snapshot().manualOperations());
    }

    @Test
    void droppedGuestAssertionWithContiguousNativeLogsIsRejected() throws Exception {
        String first =
                "{\"schemaVersion\":1,\"suiteId\":\"drop\",\"eventId\":\"s\",\"kind\":\"suite_start\",\"payload\":{\"ordinal\":0}}";
        var events = new ArrayList<String>();
        events.add(first);
        events.add(
                "{\"schemaVersion\":1,\"suiteId\":\"drop\",\"caseId\":\"check\",\"eventId\":\"c\",\"kind\":\"case_start\",\"payload\":{\"ordinal\":1}}");
        events.add(
                "{\"schemaVersion\":1,\"suiteId\":\"drop\",\"caseId\":\"check\",\"eventId\":\"a\",\"kind\":\"assertion\",\"payload\":{\"ordinal\":2,\"name\":\"kept\",\"message\":\"kept\",\"passed\":true}}");
        String dropped =
                events.getLast()
                        .replace("\"a\"", "\"lost\"")
                        .replace("\"ordinal\":2", "\"ordinal\":3")
                        .replace("\"passed\":true", "\"passed\":false");
        var source =
                new StringBuilder(
                        "import { Log } from @sdk:log;\ndeclare global tick: int=0;\n[Frame] fn frame() -> void { if tick==0 {\n");
        for (var event : events)
            source.append("Log.report(41000,")
                    .append(mapper.writeValueAsString(event))
                    .append(");\n");
        source.append("for i: int from 0 until 7 { Log.info(0,\"ordinary\"); }\nLog.report(41000,")
                .append(mapper.writeValueAsString(dropped))
                .append(");\n} else if tick==1 {\n");
        String endCase =
                "{\"schemaVersion\":1,\"suiteId\":\"drop\",\"caseId\":\"check\",\"eventId\":\"ce\",\"kind\":\"case_end\",\"payload\":{\"ordinal\":4}}";
        String endSuite =
                "{\"schemaVersion\":1,\"suiteId\":\"drop\",\"eventId\":\"se\",\"kind\":\"suite_end\",\"payload\":{\"ordinal\":5,\"eventCount\":6}}";
        source.append("Log.report(41000,")
                .append(mapper.writeValueAsString(endCase))
                .append(");Log.report(41000,")
                .append(mapper.writeValueAsString(endSuite))
                .append(");\n} tick+=1; }\n");
        addTarget("drop", source.toString(), List.of("check"));
        tests.start(root, null, "drop-test", request("drop", 20));
        var result = await("drop-test").result();
        assertEquals(
                GuestTests.CaseState.infrastructure_failure,
                result.verdict(),
                String.valueOf(result));
        assertTrue(result.failure().message().contains("ordinal"), result.failure().message());
        assertFalse(result.lossDetected());
        assertEquals(1, result.cases().getFirst().assertions().size());
        assertTrue(result.cases().getFirst().assertions().getFirst().passed());
        var output = Path.of("build/guest-tests-qualification");
        Files.createDirectories(output);
        mapper.writeValue(output.resolve("producer-drop-rejected.json").toFile(), result);
        String emptySource =
                "import { Log } from @sdk:log;\ndeclare global tick: int=0;\n[Frame] fn frame() -> void { if tick==0 {"
                        + emit("suite_start", 0, null, Map.of())
                        + emit("suite_end", 1, null, Map.of("eventCount", 2))
                        + "} tick+=1; }\n";
        addTarget("empty", emptySource, List.of());
        tests.start(root, null, "empty", request("empty", 20));
        var empty = await("empty").result();
        assertEquals(GuestTests.CaseState.infrastructure_failure, empty.verdict());
        assertTrue(empty.failure().message().contains("Empty suite"));
        mapper.writeValue(output.resolve("empty-suite-rejected.json").toFile(), empty);
    }

    String emit(String kind, int ordinal, String caseId, Map<String, Object> payload)
            throws Exception {
        return emit("dirty", kind, ordinal, caseId, payload);
    }

    String emit(String suite, String kind, int ordinal, String caseId, Map<String, Object> payload)
            throws Exception {
        var event =
                mapper.createObjectNode()
                        .put("schemaVersion", 1)
                        .put("suiteId", suite)
                        .put("eventId", "e" + ordinal)
                        .put("kind", kind);
        if (caseId != null) event.put("caseId", caseId);
        var values = new LinkedHashMap<>(payload);
        values.put("ordinal", ordinal);
        event.set("payload", mapper.valueToTree(values));
        String message = mapper.writeValueAsString(event);
        assertTrue(message.getBytes(StandardCharsets.UTF_8).length <= 256);
        return "Log.report(41000," + mapper.writeValueAsString(message) + ");";
    }

    @Test
    void handWrittenContractViewsShareOnlyTheirConcreteReceiver() throws Exception {
        checkReceiverIdentity(
                """
                declare contract Writer { fn write(n: int); }
                declare contract Reader { fn read() -> int; }
                declare struct PulseTool(pub mut value: int);
                implements Writer for PulseTool using tool { fn write(n: int) { tool.value = n; } }
                implements Reader for PulseTool using tool { fn read() -> int { return tool.value; } }
                fn verify_receivers() -> bool {
                    let first = new PulseTool(0);
                    let second = new PulseTool(3);
                    let writer: Writer = first;
                    let reader: Reader = first;
                    let other: Reader = second;
                    writer.write(7);
                    return reader.read() == 7 and other.read() == 3;
                }
                """);
    }

    @Test
    void composedContractViewsShareOnlyTheirConcreteReceiver() throws Exception {
        var examples = mixinExamples();
        String valid =
                examples.stream()
                        .filter(s -> s.contains("fn verify_receivers()"))
                        .findFirst()
                        .orElseThrow();
        checkReceiverIdentity(valid);
        String sealed =
                examples.stream()
                        .filter(s -> s.stripLeading().startsWith("override implements Reader"))
                        .findFirst()
                        .orElseThrow();
        addTarget("sealed", valid + sealed + "[Frame] fn frame() -> void {}", List.of("sealed"));
        tests.start(root, null, "sealed", request("sealed", 10));
        var failure = await("sealed").result().failure();
        assertNotNull(failure);
        assertTrue(failure.details().toString().contains("E_SEM_MIXIN_SEALED"), failure.toString());
    }

    @Test
    void receivedBodiesShareStateAndPreserveDynamicContractCalls() throws Exception {
        var declarations =
                mixinExamples().stream()
                        .filter(s -> s.contains("fn verify_base_chain()"))
                        .findFirst()
                        .orElseThrow();
        checkReceiverIdentity(declarations, "verify_base_chain");
    }

    private List<String> mixinExamples() {
        var chapter =
                FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, AppMode.Game)
                        .stream()
                        .filter(r -> r.id().equals("pbs:spec:28"))
                        .findFirst()
                        .orElseThrow()
                        .text();
        return Pattern.compile("(?s)```pbs\\R(.*?)```")
                .matcher(chapter)
                .results()
                .map(match -> match.group(1))
                .toList();
    }

    private void checkReceiverIdentity(String declarations) throws Exception {
        checkReceiverIdentity(declarations, "verify_receivers");
    }

    private void checkReceiverIdentity(String declarations, String predicate) throws Exception {
        String suite = "receivers";
        String caseId = "identity";
        String program =
                """
                import { Log } from @sdk:log;
                %s
                [Frame] fn frame() -> void {
                    %s
                    %s
                    if %s() { %s } else { %s }
                    %s
                    %s
                }
                """
                        .formatted(
                                declarations,
                                emit(suite, "suite_start", 0, null, Map.of()),
                                emit(suite, "case_start", 1, caseId, Map.of()),
                                predicate,
                                emit(
                                        suite,
                                        "assertion",
                                        2,
                                        caseId,
                                        Map.of(
                                                "name",
                                                "identity",
                                                "message",
                                                "two views share one receiver",
                                                "passed",
                                                true)),
                                emit(
                                        suite,
                                        "assertion",
                                        2,
                                        caseId,
                                        Map.of(
                                                "name",
                                                "identity",
                                                "message",
                                                "two views share one receiver",
                                                "passed",
                                                false)),
                                emit(suite, "case_end", 3, caseId, Map.of()),
                                emit(suite, "suite_end", 4, null, Map.of("eventCount", 5)));
        addTarget(suite, program, List.of(caseId));
        tests.start(root, null, suite, request(suite, 10));
        var run = await(suite);
        assertEquals(GuestTests.CaseState.passed, run.result().verdict(), run.toString());
    }

    @Test
    void nativeDirtyRefusalRetainsRuntimeUntilExplicitDiscardWithoutChangingOriginalResult()
            throws Exception {
        var manifest = (ObjectNode) mapper.readTree(root.resolve("prometeu.json").toFile());
        manifest.put("memcard_slots", 1);
        mapper.writeValue(root.resolve("prometeu.json").toFile(), manifest);
        String source =
                "import { Log } from @sdk:log;\nimport { Mem, MemcardBuffer } from @sdk:mem;\ndeclare global context: long=0;\ndeclare global tick: int=0;\n"
                        + "[MemcardBoot] fn boot_card(value: long) -> int { context=value; if Mem.presentation(value,\"Dirty test\",1 as long,1,1,new MemcardBuffer(560),0,560)!=0 as long { return 1; } return 0; }\n[Frame] fn frame() -> void { if tick==0 {"
                        + emit("suite_start", 0, null, Map.of())
                        + emit("case_start", 1, "write", Map.of())
                        + "} else if tick==1 { let bytes=new MemcardBuffer(1);bytes.write(0,7);let write=Mem.slot_write(context,0,0,bytes,0,1);if write.status==0 as long {"
                        + emit(
                                "assertion",
                                2,
                                "write",
                                Map.of(
                                        "name",
                                        "RAM write",
                                        "message",
                                        "native write accepted",
                                        "passed",
                                        true))
                        + "} else {"
                        + emit(
                                "assertion",
                                2,
                                "write",
                                Map.of(
                                        "name",
                                        "RAM write",
                                        "message",
                                        "native write accepted",
                                        "passed",
                                        false))
                        + "}"
                        + emit("case_end", 3, "write", Map.of())
                        + "} else if tick==2 {"
                        + emit("suite_end", 4, null, Map.of("eventCount", 5))
                        + "} tick+=1; }\n";
        addTarget("dirty", source, List.of("write"));
        tests.start(root, null, "dirty-run", request("dirty", 20));
        var run = await("dirty-run");
        assertEquals(
                AutomationFailure.Code.MEMCARD_ERROR,
                run.result().failure().code(),
                String.valueOf(run.result()));
        assertTrue(run.runtimeRetained());
        assertEquals(GuestTests.CaseState.passed, run.result().cases().getFirst().state());
        assertEquals(false, run.result().context().get("runtimeClosed"));
        assertEquals(
                ControlResult.Status.BUSY,
                session.automation()
                        .grant(false)
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                        .status());
        assertThrows(
                AutomationException.class,
                () -> tests.shutdown(root, null, run.operation().id().value(), false));
        tests.shutdown(root, null, run.operation().id().value(), true);
        var recovered = tests.get(root, null, new OperationLookup(null, "dirty-run"));
        assertFalse(recovered.runtimeRetained());
        assertSame(run.result(), recovered.result());
        assertFalse(session.automation().runtimeAttached());
        assertTrue(
                session.automation()
                        .grant(false)
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                        .success());
    }

    @Test
    void manualTestUsesTheSameRunnerAndBlocksGrantUntilTermination() throws Exception {
        tests.start(root, null, "manual-life", request("life", 20));
        var run = await("manual-life");
        assertEquals(
                GuestTests.CaseState.passed, run.result().verdict(), String.valueOf(run.result()));
        assertFalse(session.automation().runtimeAttached());
        assertEquals(0, session.automation().snapshot().manualOperations());
        assertTrue(
                session.automation()
                        .grant(false)
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                        .success());
        assertThrows(
                ControlDeniedException.class,
                () -> tests.start(root, null, "denied", request("life", 20)));
    }
}
