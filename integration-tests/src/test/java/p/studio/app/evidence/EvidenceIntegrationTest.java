package p.studio.app.evidence;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.app.mcp.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.session.*;

@Tag("integration")
class EvidenceIntegrationTest {
    @TempDir Path root;
    ExecutorService pool;
    DefaultAutomationSession session;
    ProjectAccessRegistry projects;
    ObjectMapper mapper = new ObjectMapper();
    PngEvidenceCodec codec = new PngEvidenceCodec();
    EvidenceTools tools;
    String task;
    byte[] png;
    AtomicInteger lookups;

    @BeforeEach
    void open() throws Exception {
        root = root.toRealPath();
        pool = Executors.newCachedThreadPool();
        projects = new ProjectAccessRegistry();
        session = new DefaultAutomationSession(root, new ExecutorOperationExecutor(pool));
        projects.register(root, session::enterManual, () -> true, session);
        png =
                codec.encode(
                        new Evidence.Pixels(
                                2, 1, new byte[] {10, 20, 30, 0, 40, 50, 60, (byte) 255}));
        lookups = new AtomicInteger();
        TaskTools original =
                (TaskTools)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class[] {TaskTools.class},
                                (proxy, method, args) -> {
                                    if (!method.getName().equals("operation"))
                                        throw new AssertionError(
                                                "Evidence must never invoke " + method.getName());
                                    lookups.incrementAndGet();
                                    var capture =
                                            new CanonicalCapture(
                                                    "native-session", "build", 5, 9, 2, 1, 2, png);
                                    return new TrackedOperation(
                                            new OperationSnapshot(
                                                    new OperationId("original-operation"),
                                                    OperationState.SUCCEEDED,
                                                    Instant.now(),
                                                    "advance"),
                                            "advance-request",
                                            new TrackedOperation.Progress(1L, 1L),
                                            null,
                                            null,
                                            new AutomationOutcome(
                                                    AutomationOutcome.Kind.SUCCEEDED,
                                                    1,
                                                    1,
                                                    List.of(),
                                                    capture),
                                            null,
                                            true,
                                            true);
                                });
        tools = new DefaultEvidenceTools(projects, original, new FileEvidenceStore(mapper), codec);
        session.grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
        task = session.acquire().task().value();
    }

    @AfterEach
    void close() {
        if (session != null) session.closeAsync().toCompletableFuture().join();
        if (pool != null) pool.shutdownNow();
    }

    Evidence.Publication persist() {
        return tools.persist(
                root, task, "persist", new OperationLookup("original-operation", null));
    }

    @Test
    void originalCheckpointDedupReopenAndReacquisitionDoNotCallRuntimeOrRewriteHistory()
            throws Exception {
        var p = persist();
        var a = p.artifacts().getFirst();
        assertArrayEquals(png, tools.image(root, task, a.id()));
        assertEquals("original-operation", a.provenance().get("operationId"));
        assertEquals(9, ((Number) a.provenance().get("frameId")).intValue());
        assertEquals(
                p,
                tools.persist(
                        root, task, "persist", new OperationLookup("original-operation", null)));
        assertEquals(1, lookups.get());
        assertEquals(
                AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                assertThrows(
                                AutomationException.class,
                                () ->
                                        tools.persist(
                                                root,
                                                task,
                                                "persist",
                                                new OperationLookup("other", null)))
                        .failure()
                        .code());
        String oldTask = task;
        session.release(session.snapshot().task()).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertThrows(ControlDeniedException.class, () -> tools.metadata(root, oldTask, a.id()));
        // Human inspection survives authority return; persisted history is independent of the live
        // operation cache.
        assertTrue(tools.metadata(root, null, a.id()).stale());
        session.closeAsync().toCompletableFuture().join();
        projects = new ProjectAccessRegistry();
        session = new DefaultAutomationSession(root, new ExecutorOperationExecutor(pool));
        projects.register(root, session::enterManual, () -> true, session);
        tools = new DefaultEvidenceTools(projects, null, new FileEvidenceStore(mapper), codec);
        session.grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
        task = session.acquire().task().value();
        assertArrayEquals(png, tools.image(root, task, a.id()));
        assertEquals(p.id(), tools.list(root, task).getFirst().id());
        assertTrue(tools.metadata(root, task, a.id()).stale());
        assertEquals(
                p.id(),
                tools.persist(
                                root,
                                task,
                                "persist",
                                new OperationLookup("original-operation", null))
                        .id());
        assertEquals(1, lookups.get());
    }

    @Test
    void referenceAdmissionCanonicalPathsQuotaBoundsAndIntegrity() throws Exception {
        Path external = Files.createTempFile("studio-reference-", ".png");
        try {
            Files.write(external, png);
            Path link = root.resolve("escape.png");
            Files.createSymbolicLink(link, external);
            assertEquals(
                    AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE,
                    assertThrows(
                                    AutomationException.class,
                                    () -> tools.importReference(root, task, "escape", link, null))
                            .failure()
                            .code());
            assertThrows(
                    ControlDeniedException.class, () -> tools.authorizeReference(root, external));
            session.release(session.snapshot().task()).toCompletableFuture().join();
            String grant = tools.authorizeReference(root, external);
            var imported = tools.importReference(root, null, "selected", external, grant);
            assertNull(imported.baseline());
            assertEquals("external", imported.artifacts().getFirst().provenance().get("origin"));
            var a = imported.artifacts().getFirst();
            assertNull(a.provenance().get("frameId"));
            assertArrayEquals(
                    Arrays.copyOfRange(png, 1, 4), tools.read(root, null, a.id(), 1, 3).bytes());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> tools.read(root, null, a.id(), png.length, 1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> tools.read(root, null, a.id(), 0, Evidence.MAX_READ + 1));
            var low = new FileEvidenceStore(mapper, 1);
            var refusal =
                    assertThrows(
                            AutomationException.class,
                            () ->
                                    low.publish(
                                            root,
                                            new Evidence.Publication(
                                                    UUID.randomUUID().toString(),
                                                    "overflow",
                                                    "key",
                                                    root.toString(),
                                                    Instant.now().toString(),
                                                    List.of(),
                                                    null,
                                                    null),
                                            List.of()));
            assertEquals(AutomationFailure.Code.LIMIT_EXCEEDED, refusal.failure().code());
            assertTrue(refusal.failure().details().containsKey("used"));
            assertArrayEquals(png, tools.image(root, null, a.id()));
            Files.write(
                    root.resolve(".studio/evidence/pub-" + imported.id()).resolve(a.id() + ".png"),
                    new byte[] {1});
            assertThrows(AutomationException.class, () -> tools.image(root, null, a.id()));
        } finally {
            Files.deleteIfExists(external);
        }
    }

    @Test
    void comparisonMcpImageMetricsAndHumanOnlyBaselineReviewShareOneResult() throws Exception {
        var actual = persist().artifacts().getFirst();
        Path reference = root.resolve("reference.png");
        Files.write(reference, png);
        var expected =
                tools.importReference(root, task, "reference", reference, null)
                        .artifacts()
                        .getFirst();
        assertEquals(false, expected.provenance().get("humanSelected"));
        assertEquals(
                AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                assertThrows(
                                AutomationException.class,
                                () ->
                                        tools.importReference(
                                                root,
                                                task,
                                                "reference",
                                                reference,
                                                "unverified-grant"))
                        .failure()
                        .code());
        var report =
                tools.compare(
                        root,
                        task,
                        "comparison",
                        expected.id(),
                        actual.id(),
                        Evidence.Parameters.exact(Evidence.Alpha.compare));
        assertEquals(Evidence.Verdict.passed, report.report().verdict());
        assertEquals(2, report.report().comparedPixels());
        assertEquals(1, lookups.get());
        assertThrows(
                ControlDeniedException.class,
                () -> tools.approveBaseline(root, expected.id(), null));
        var registry =
                new McpToolRegistry(
                        new McpToolCatalog(mapper),
                        mapper,
                        McpEvidenceTools.handlers(tools, mapper));
        var args =
                mapper.createObjectNode()
                        .put("projectRoot", root.toString())
                        .put("taskId", task)
                        .put("artifactId", actual.id());
        var image = registry.call("studio_evidence_image", args).wire();
        assertArrayEquals(
                png,
                Base64.getDecoder().decode(image.path("content").get(1).path("data").asText()));
        assertEquals(
                actual.sha256(),
                image.path("structuredContent")
                        .path("value")
                        .path("artifact")
                        .path("sha256")
                        .asText());
        assertEquals(
                AutomationFailure.Code.BUSY,
                assertThrows(
                                AutomationException.class,
                                () -> tools.delete(root, task, actual.publicationId()))
                        .failure()
                        .code());
        session.release(session.snapshot().task()).toCompletableFuture().get(5, TimeUnit.SECONDS);
        var revision = tools.approveBaseline(root, expected.id(), null);
        assertEquals(expected.id(), revision.baseline().artifactId());
        assertThrows(
                AutomationException.class, () -> tools.approveBaseline(root, actual.id(), null));
        var revision2 = tools.approveBaseline(root, expected.id(), revision.baseline().id());
        assertEquals(revision.baseline().id(), revision2.baseline().previousRevision());
        assertThrows(
                AutomationException.class,
                () -> tools.delete(root, null, expected.publicationId()));
        assertTrue(tools.list(root, null).stream().anyMatch(p -> p.id().equals(report.id())));
        assertEquals(
                "INVALID_TASK",
                registry.call("studio_evidence_image", args)
                        .wire()
                        .path("structuredContent")
                        .path("error")
                        .path("code")
                        .asText());
    }

    @Test
    void interruptedAndAbandonedStagingNeverPublishesOrChangesBaseline() throws Exception {
        var p = persist();
        Path stage = root.resolve(".studio/evidence/staging-interrupted");
        Files.createDirectories(stage);
        Files.write(stage.resolve("partial.png"), new byte[] {1, 2});
        var reopened = new FileEvidenceStore(mapper);
        assertEquals(1, reopened.list(root).size());
        assertFalse(Files.exists(stage));
        Thread.currentThread().interrupt();
        try {
            var next =
                    new Evidence.Publication(
                            UUID.randomUUID().toString(),
                            "cancelled",
                            "cancelled",
                            root.toString(),
                            Instant.now().toString(),
                            List.of(),
                            null,
                            null);
            assertThrows(AutomationException.class, () -> reopened.publish(root, next, List.of()));
        } finally {
            Thread.interrupted();
        }
        assertEquals(1, reopened.list(root).size());
        assertArrayEquals(png, reopened.image(root, p.artifacts().getFirst().id()));
    }

    @Test
    void concurrentPublishersCannotBypassExactQuotaAndOtherProjectCannotReuseAnExternalGrant()
            throws Exception {
        var p1 =
                new Evidence.Publication(
                        UUID.randomUUID().toString(),
                        "one",
                        "one",
                        root.toString(),
                        "2026-11-10T00:00:00Z",
                        List.of(),
                        null,
                        null);
        var p2 =
                new Evidence.Publication(
                        UUID.randomUUID().toString(),
                        "two",
                        "two",
                        root.toString(),
                        "2026-11-10T00:00:00Z",
                        List.of(),
                        null,
                        null);
        long size = mapper.writeValueAsBytes(p1).length;
        assertEquals(size, mapper.writeValueAsBytes(p2).length);
        var store = new FileEvidenceStore(mapper, size);
        var start = new CountDownLatch(1);
        var first =
                pool.submit(() -> {
                    start.await();
                    try {
                        store.publish(root, p1, List.of());
                        return "ok";
                    } catch (AutomationException e) {
                        return e.failure().code().name();
                    }
                });
        var second =
                pool.submit(() -> {
                    start.await();
                    try {
                        store.publish(root, p2, List.of());
                        return "ok";
                    } catch (AutomationException e) {
                        return e.failure().code().name();
                    }
                });
        start.countDown();
        assertEquals(
                Set.of("ok", "LIMIT_EXCEEDED"),
                Set.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)));
        assertEquals(1, store.list(root).size());
        Path other = Files.createDirectory(root.resolve("other-project"));
        Path external = Files.createTempFile("outside-reference-", ".png");
        try {
            Files.write(external, png);
            String grant = store.authorizeReference(root, external);
            assertThrows(
                    AutomationException.class, () -> store.importReference(other, external, grant));
            // A valid artifact identifier does not escape the other project's namespace.
            var saved = persist();
            assertThrows(
                    AutomationException.class,
                    () -> store.image(other, saved.artifacts().getFirst().id()));
        } finally {
            Files.deleteIfExists(external);
        }
    }
}
