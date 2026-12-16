package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;

/** Opt-in controls for disposable benchmark processes; never part of the production classpath. */
final class RecoveryBenchmarkControls {
    record Document(String path, int revision, String sha256, String text) {}
    record Candidate(long generation, ProjectDocumentRecovery.Layout layout, Map<String, Document> dirty) {}
    private final Path output;
    private final long holdNs;
    private final String cut;
    private final BiConsumer<String, Long> testPoint;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Set<Object> installed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String, Map<Integer, Document>> history = new ConcurrentHashMap<>();
    private final Map<Long, Candidate> candidates = new TreeMap<>();
    private final Map<Long, Integer> ordinals = new ConcurrentHashMap<>();
    private final AtomicBoolean cutReached = new AtomicBoolean();
    volatile boolean armed;
    volatile long firstCaptureNs;
    private volatile long publishingGeneration;

    static RecoveryBenchmarkControls fromProperties(Path output) {
        String hold = System.getProperty("studio.benchmark.protocol.overlapHoldMs");
        if (hold == null) return null;
        int millis = Integer.parseInt(hold);
        if (millis != 150 && millis != 350) throw new IllegalArgumentException("Expected overlap hold150/350ms");
        return new RecoveryBenchmarkControls(output, millis,
                System.getProperty("studio.benchmark.protocol.cut", "none"), null);
    }

    RecoveryBenchmarkControls(Path output, int holdMs, String cut, BiConsumer<String, Long> testPoint) {
        if (!List.of("none", "before_publish", "during_stage_write", "after_durable", "exposure").contains(cut))
            throw new IllegalArgumentException("Unknown cut: " + cut);
        this.output = output;
        this.holdNs = holdMs * 1_000_000L;
        this.cut = cut;
        this.testPoint = testPoint;
    }

    /** Use the existing Fault seam before the journal is constructed, not a replacement journal. */
    synchronized void install(ProjectDocumentRecovery recovery) throws Exception {
        if (!installed.add(recovery)) return;
        var type = recovery.getClass();
        if (!type.getName().equals("p.studio.core.session.DefaultProjectDocuments$Recovery"))
            throw new IllegalStateException("Unsupported recovery implementation: " + type.getName());
        var started = type.getDeclaredField("started");
        started.setAccessible(true);
        if (started.getBoolean(recovery)) throw new IllegalStateException("Install controls before restore");
        var field = type.getDeclaredField("fault");
        field.setAccessible(true);
        var original = field.get(recovery);
        var faultType = field.getType();
        var at = Arrays.stream(faultType.getDeclaredMethods()).filter(m -> m.getName().equals("at") && m.getParameterCount() == 1).findFirst().orElseThrow();
        at.setAccessible(true);
        var controlled = Proxy.newProxyInstance(faultType.getClassLoader(), new Class<?>[]{faultType}, (proxy, method, args) -> {
            if (!method.getName().equals("at")) return method.invoke(original, args);
            try { at.invoke(original, args); }
            catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
            if (armed && ((Enum<?>) args[0]).name().equals("BEFORE_FILE_FORCE")
                    && ordinal(publishingGeneration) == 2 && cut.equals("during_stage_write"))
                point("during_stage_write", publishingGeneration);
            return null;
        });
        // Instance field, installed before restore reads it and before any journal exists. Verified on the recorded JDK.
        field.set(recovery, controlled);
    }

    synchronized void arm(Collection<ProjectDocuments.Document> initial, long generation,
            ProjectDocumentRecovery.Layout layout, Path project) throws Exception {
        for (var doc : initial) remember(doc);
        addCandidate(generation, layout);
        atomicJson("control-project.json", Map.of("project", project.toString(), "baselineGeneration", generation,
                "holdNs", holdNs, "cut", cut));
        event("armed", Map.of("baselineGeneration", generation));
        armed = true;
    }

    void disarm() { armed = false; }

    private void remember(ProjectDocuments.Document doc) throws Exception {
        var state = new Document(doc.path(), doc.revision(), RecoveryBenchmarkProtocol.hash(doc.text()),
                doc.dirty() ? doc.text() : null);
        history.computeIfAbsent(doc.id(), ignored -> new ConcurrentHashMap<>()).put(doc.revision(), state);
    }

    void accepted(ProjectDocuments.Document doc, String expectedSha256, String actionId, long acceptedNs) throws Exception {
        if (!armed) return;
        if (!RecoveryBenchmarkProtocol.hash(doc.text()).equals(expectedSha256)) throw new IllegalStateException("Controlled input oracle differs");
        remember(doc);
        var row = new LinkedHashMap<String, Object>();
        row.put("id", doc.id()); row.put("path", doc.path()); row.put("revision", doc.revision());
        row.put("sha256", expectedSha256); row.put("actionId", actionId); row.put("acceptedNs", acceptedNs);
        event("accepted", row);
    }

    synchronized void captured(long generation, ProjectDocumentRecovery.Layout layout, long startedNs) throws Exception {
        if (!armed) return;
        int ordinal = ordinals.size() + 1;
        ordinals.put(generation, ordinal);
        addCandidate(generation, layout);
        event("captured", Map.of("generation", generation, "ordinal", ordinal, "captureStartNs", startedNs));
        if (ordinal == 1) firstCaptureNs = startedNs;
    }

    private void addCandidate(long generation, ProjectDocumentRecovery.Layout layout) throws Exception {
        var dirty = new LinkedHashMap<String, Document>();
        for (var tab : layout.tabs()) {
            if (tab.revision() == 0) continue;
            var state = history.getOrDefault(tab.id(), Map.of()).get(tab.revision());
            if (state == null) throw new IllegalStateException("No independent oracle for capture document/revision " + tab.id() + "/" + tab.revision());
            if (state.text() != null) dirty.put(tab.id(), state);
        }
        candidates.put(generation, new Candidate(generation, layout, Map.copyOf(dirty)));
        atomicJson("capture-oracles.json", candidates.values());
    }

    void beforePublish(long generation) throws Exception {
        if (!armed) return;
        publishingGeneration = generation;
        int ordinal = ordinal(generation);
        if (ordinal == 1) {
            long deadline = firstCaptureNs + holdNs;
            event("hold-start", Map.of("generation", generation, "deadlineNs", deadline));
            long remaining;
            while ((remaining = deadline - System.nanoTime()) > 0) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Control stopped");
                LockSupport.parkNanos(Math.min(remaining, 1_000_000L));
            }
            event("hold-end", Map.of("generation", generation, "deadlineNs", deadline));
        }
        if (ordinal == 2 && cut.equals("before_publish")) point("before_publish", generation);
    }

    void afterPublish(long generation, ProjectDocumentRecovery.Status status, long endedNs) throws Exception {
        if (!armed) return;
        event("receipt", Map.of("generation", generation, "durableGeneration", status.durableGeneration(),
                "state", status.state().name(), "receiptNs", endedNs));
        if (status.state() != ProjectDocumentRecovery.State.DURABLE || status.durableGeneration() != generation) return;
        if (ordinal(generation) == 1 && cut.equals("exposure"))
            atomicJson("first-durable.json", Map.of("generation", generation, "receiptNs", endedNs));
        if (ordinal(generation) == 2 && cut.equals("after_durable")) point("after_durable", generation);
    }

    private int ordinal(long generation) { return ordinals.getOrDefault(generation, 0); }

    private void point(String phase, long generation) throws Exception {
        if (!cutReached.compareAndSet(false, true)) return;
        event("cut-point", Map.of("phase", phase, "generation", generation));
        if (testPoint != null) { testPoint.accept(phase, generation); return; }
        if (jdk.jfr.FlightRecorder.isAvailable()) {
            for (var recording : jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings())
                if (recording.getState() == jdk.jfr.RecordingState.RUNNING)
                    recording.dump(output.resolve("cut-snapshot-" + recording.getId() + ".jfr"));
        }
        atomicJson("cut-ready.json", Map.of("phase", phase, "generation", generation,
                "monotonicNs", System.nanoTime(), "pid", ProcessHandle.current().pid()));
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Control stopped");
            LockSupport.parkNanos(1_000_000L);
        }
        throw new IllegalStateException("Parent did not interrupt at requested cut point");
    }

    private synchronized void event(String type, Map<String, ?> fields) throws IOException {
        var row = new LinkedHashMap<String, Object>();
        row.put("type", type);
        row.put("monotonicNs", System.nanoTime());
        row.putAll(fields);
        Files.writeString(output.resolve("control-events.jsonl"), mapper.writeValueAsString(row) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void atomicJson(String name, Object value) throws IOException {
        Path temporary = output.resolve(name + ".pending");
        Files.writeString(temporary, mapper.writeValueAsString(value));
        Files.move(temporary, output.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
