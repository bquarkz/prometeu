package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.management.ThreadMXBean;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TreeView;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.robot.Robot;
import javafx.stage.Screen;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.core.project.*;
import p.studio.core.project.preferences.JsonWindowStateStore;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.studio.utilities.structures.ReadOnlySet;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static p.studio.app.StudioProjectsDesktopTest.*;

/** Opt-in launcher. Run only on a visible, exclusive desktop. */
public final class StudioEditorBenchmark {
    private static final long INTERVAL = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long MAX_LATENESS = TimeUnit.MILLISECONDS.toNanos(25);
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(3);
    private static final long STOP_EPOCH_MS = Long.getLong("studio.benchmark.stopEpochMs", Long.MAX_VALUE);
    private static final String FIXTURE = "benchmark-fixture";
    private static final int TOTAL_DOCUMENTS = 30;
    private static final int[] SIZES = {10, 100};

    enum Mode { EDIT, REOPEN, SELECT, SDK, COLD }

    private enum WarmRun {
        REOPEN_SAMPLE(0, 1, 100, 100), WARM(5, 30, 100, 100), QUICK(1, 3, 20, 3), SMOKE(1, 1, 100, 6), QUALIFY(0, 2, 6, 0), FOCUSCHECK(0, 1, 6, 0);

        final int warmups, repetitions, edits, otherActions;

        WarmRun(int warmups, int repetitions, int edits, int otherActions) {
            this.warmups = warmups;
            this.repetitions = repetitions;
            this.edits = edits;
            this.otherActions = otherActions;
        }

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Expected prepare|qualify|focuscheck|warm|cold|quick|smoke|cell OUTPUT [cold-index | frontend kib mode]");
        Path output = Files.createDirectories(Path.of(args[1]).toAbsolutePath());
        if (args[0].equals("protocol-validate")) {
            Path manifest = Path.of(args[2]);
            int cells = new ObjectMapper().readTree(Files.readString(manifest)).path("cells").size();
            if (cells == 0) throw new IllegalArgumentException("No cells");
            int actions = 0;
            for (int c = 0; c < cells; c++) actions += RecoveryBenchmarkProtocol.read(manifest, c).actions().size();
            Files.writeString(output.resolve("validation.txt"), "cells=" + cells + "\nactions=" + actions + "\n");
            return;
        }
        if (args[0].equals("protocol") && (args.length != 5 || !List.of("true", "false").contains(args[4])))
            throw new IllegalArgumentException("protocol OUTPUT MANIFEST CELL_INDEX WARMUP(true|false)");
        registerFixture();
        if (args[0].equals("readback")) {
            if (args.length != 3) throw new IllegalArgumentException("readback OUTPUT ORIGINAL_PROJECT_PATH");
            RecoveryBenchmarkReadback.read(output, Path.of(args[2]));
            return;
        }
        if (args[0].equals("prepare")) {
            prepare(output);
            return;
        }
        boolean protocol = args[0].equals("protocol");
        RecoveryBenchmarkProtocol.Cell protocolCell = protocol
                ? RecoveryBenchmarkProtocol.read(Path.of(args[2]), Integer.parseInt(args[3])) : null;
        if (protocol) {
            prepare(output);
            for (int d = 0; d < protocolCell.documents(); d++) {
                Files.writeString(output.resolve("corpus").resolve(protocolCell.frontend()).resolve("src")
                        .resolve("protocol-" + d + extension(protocolCell.frontend())), protocolCell.initial());
            }
            Files.copy(Path.of(args[2]), output.resolve("planned-actions.json"));
        }
        if (protocol) RecoveryBenchmarkEnvironment.record(output);
        boolean cold = args[0].equals("cold");
        boolean cell = args[0].equals("cell");
        boolean observer = args[0].equals("observer");
        WarmRun warm = cold || protocol || observer ? null : cell ? WarmRun.WARM : WarmRun.valueOf(args[0].toUpperCase(Locale.ROOT));
        int index = cold ? Integer.parseInt(args[2]) : -1;
        if (Boolean.getBoolean("studio.benchmark.cell.prewarmAwt")) {
            long before = System.nanoTime();
            new java.awt.Robot(); // Initialize the observer toolkit; no input or capture here.
            new ObjectMapper().writeValue(output.resolve("awt-prewarm.json").toFile(), Map.of(
                    "startNs", before, "endNs", System.nanoTime(), "pid", ProcessHandle.current().pid(),
                    "inputOrCapturePerformed", false));
        }
        start();
        try (var writer = Files.newBufferedWriter(output.resolve(cold ? "cold-%02d.csv".formatted(index)
                : protocol ? "protocol.csv" : observer || cell ? "cell.csv" : warm.label() + ".csv"), java.nio.file.StandardOpenOption.CREATE_NEW)) {
            writer.write("mode,frontend,kib,repetition,input,warmup,scheduled,activation,keyDispatch,accepted,readStart,"
                    + "readEnd,modelReady,pulse,captureStart,paint,robotNs,pixelConversionNs,negativeStart,negativeEnd,attempts,revision,checkpointGeneration,"
                    + "checkpointRevision,checkpointCapture,checkpointPublishStart,ack,allocationBytes,outcome,ackOutcome,document,correctness,schemaVersion,actionId,target,offset,preparationStart,preparationEnd,fxQueued,dispatchAttempt,firstPulse,finished,documentPrepareStart,documentPrepareEnd,documentOpenStart,documentOpenEnd,readyChecks,readyCheckNs,roiNs,comparisonNs,checkpointCaptureStart,keyTypeEnd\n");
            if (protocol) {
                try (var run = new Run(output, protocolCell.frontend(), "protocol-" + protocolCell.load())) {
                    run.protocol(writer, protocolCell, Boolean.parseBoolean(args[4]));
                }
            } else if (cold) {
                String frontend = index % 2 == 0 ? "pbs" : FIXTURE;
                int size = SIZES[(index / 2) % 2];
                try (var run = new Run(output, frontend, "cold-%02d".formatted(index))) {
                    run.cold(writer, size, index);
                }
            } else if (observer) {
                try (var run = new Run(output, "pbs", "observer")) {
                    run.observer(writer, Integer.parseInt(args[2]), args[3],
                            args.length > 4 ? Integer.valueOf(args[4]) : null);
                }
            } else if (cell) {
                String frontend = args[2];
                int size = Integer.parseInt(args[3]);
                Mode mode = Mode.valueOf(args[4]);
                if (!List.of("pbs", FIXTURE).contains(frontend) || Arrays.stream(SIZES).noneMatch(k -> k == size)
                        || mode == Mode.COLD || mode == Mode.SDK && !frontend.equals(FIXTURE)) {
                    throw new IllegalArgumentException("Unsupported benchmark cell");
                }
                try (var run = new Run(output, frontend, "cell-" + mode + "-" + size)) {
                    run.cell(writer, size, mode);
                }
            } else {
                for (String frontend : List.of("pbs", FIXTURE)) {
                    try (var run = new Run(output, frontend, warm.label())) {
                        run.warm(writer, warm);
                    }
                }
            }
        } finally {
            end();
        }
    }

    private static void registerFixture() {
        var modules = List.of(new FrontendBundledSources.Module(FrontendBundledSources.Family.SDK,
                List.of("benchmark"), Arrays.stream(SIZES).mapToObj(kib -> {
                    byte[] bytes = input("sdk-" + kib, kib * 1024, true, false).getBytes(StandardCharsets.UTF_8);
                    return new FrontendBundledSources.Source(name(Mode.SDK, kib, false, FIXTURE),
                            FrontendBundledSources.Role.SOURCE, Optional.of(() -> new ByteArrayInputStream(bytes)));
                }).toList()));
        var spec = FrontendSpec.builder().languageId(FIXTURE).sourceRoots(ReadOnlySet.from("src"))
                .allowedExtensions(ReadOnlySet.from("fixture"))
                .bundledSources(Optional.of((major, target, cancellation) -> modules)).build();
        FrontendRegistryService.register(new FrontendProvider() {
            @Override
            public FrontendSpec specification() {
                return spec;
            }

            @Override
            public FrontendPhaseService compiler() {
                throw new AssertionError("The benchmark must not build the project");
            }
        });
    }

    private static void prepare(Path output) throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(output.resolve("corpus"), mapper, setups);
        try (var digests = Files.newBufferedWriter(output.resolve("corpus-sha256.tsv"),
                java.nio.file.StandardOpenOption.CREATE_NEW)) {
            for (String frontend : List.of("pbs", FIXTURE)) {
                var project = catalog.createProject(new ProjectCreationRequest(frontend, catalog.projectsRoot(),
                        frontend, 1, ProjectTarget.Game, "src", 4, null));
                Path root = project.rootPath().resolve("src");
                Files.createDirectories(root);
                for (int kib : SIZES) {
                    for (boolean second : List.of(false, true)) {
                        String file = name(Mode.EDIT, kib, second, frontend);
                        writeInput(root, file, input(file, kib * 1024, second, second), digests);
                    }
                }
                for (int i = 0; i < 995; i++) {
                    String file = filler(i, frontend);
                    String text = input(file, 512 + (i % 16) * 67, i % 2 == 0, i % 7 == 0);
                    if (i % 3 == 0) text = text.replaceFirst("\r\n|\n", "\r");
                    writeInput(root, file, text, digests);
                }
                writeInput(root, "unsupported-utf16" + extension(frontend), "// UTF-16 BOM 😀\n"
                        .getBytes(StandardCharsets.UTF_16), digests);
                if (frontend.equals(FIXTURE)) {
                    for (int kib : SIZES) {
                        String file = name(Mode.SDK, kib, false, FIXTURE);
                        String text = input("sdk-" + kib, kib * 1024, true, false);
                        digest(digests, "SDK/" + file, text.getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        }
    }

    private static void writeInput(Path root, String file, String text, BufferedWriter digests) throws Exception {
        writeInput(root, file, text.getBytes(StandardCharsets.UTF_8), digests);
    }

    private static void writeInput(Path root, String file, byte[] bytes, BufferedWriter digests) throws Exception {
        Files.write(root.resolve(file), bytes);
        digest(digests, root.getParent().getFileName() + "/src/" + file, bytes);
    }

    private static void digest(BufferedWriter writer, String name, byte[] bytes) throws Exception {
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        writer.write(name + "\t" + bytes.length + "\t" + digest + "\n");
    }

    private static String extension(String frontend) {
        return frontend.equals("pbs") ? ".pbs" : ".fixture";
    }

    private static String name(Mode mode, int kib, boolean second, String frontend) {
        String label = mode == Mode.SDK ? "sdk" : second ? "local-b" : "local-a";
        return label + "-" + kib + extension(frontend);
    }

    private static String filler(int index, String frontend) {
        return "import-%04d".formatted(index) + extension(frontend);
    }

    private static String input(String label, int byteLength, boolean crlf, boolean bom) {
        String eol = crlf ? "\r\n" : "\n";
        String marker = label.startsWith("local-a") ? "AAAAA" : label.startsWith("local-b") ? "BBBBB" : "SSSSS";
        String start = (bom ? "\uFEFF" : "") + "// " + marker + " SOURCE " + label + " 😀" + eol
                + ("// 😀 " + ".".repeat(10) + eol).repeat(10);
        if (label.endsWith(".pbs")) {
            start += "declare host BenchSymbol" + eol;
        }
        String line = "// deterministic UTF-8 sample 😀 abcdef0123456789" + eol;
        int available = byteLength - start.getBytes(StandardCharsets.UTF_8).length;
        int lineBytes = line.getBytes(StandardCharsets.UTF_8).length;
        String suffix = "//" + " ".repeat(available % lineBytes);
        if (available % lineBytes < 2) suffix = " ".repeat(available % lineBytes);
        else suffix = suffix.substring(0, available % lineBytes);
        return start + line.repeat(available / lineBytes) + suffix;
    }

    private static String normalized(String text) {
        return text.replaceFirst("^\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
    }

    private static final class Sample {
        final Mode mode;
        final String frontend;
        final int kib, repetition, input;
        final boolean warmup;
        final long scheduled;
        volatile long activation, keyDispatch, accepted, readStart, readEnd, modelReady, pulse, captureStart, paint;
        volatile long robotNs, pixelConversionNs, negativeStart, negativeEnd;
        volatile long checkpointGeneration, checkpointCapture, checkpointPublishStart, ack;
        volatile int attempts, revision, checkpointRevision;
        volatile long preparationStart, preparationEnd, fxQueued, dispatchAttempt, firstPulse, finished;
        volatile long documentPrepareStart, documentPrepareEnd, documentOpenStart, documentOpenEnd;
        volatile long readyCheckNs, roiNs, comparisonNs, checkpointCaptureStart, keyTypeEnd;
        volatile int readyChecks;
        Raster positiveFrame, negativeFrame;
        volatile String document;
        String target;
        Path diagnostic;
        Reference idealReference;
        Reference realReference;
        int offset;
        String correctness = "ok";
        volatile String acceptedText;
        String controlledExpectedSha256;
        volatile String outcome = "pending", ackOutcome = "not_applicable";

        Sample(Mode mode, String frontend, int kib, int repetition, int input, boolean warmup, long scheduled) {
            this.mode = mode;
            this.frontend = frontend;
            this.kib = kib;
            this.repetition = repetition;
            this.input = input;
            this.warmup = warmup;
            this.scheduled = scheduled;
            if (mode == Mode.EDIT) ackOutcome = "not_accepted";
        }

        String actionId() {
            return frontend + ":" + mode + ":" + kib + ":" + repetition + ":" + input;
        }

        void write(BufferedWriter writer, long allocation) throws IOException {
            writer.write(String.join(",", mode.name(), frontend, Integer.toString(kib), Integer.toString(repetition),
                    Integer.toString(input), Boolean.toString(warmup), Long.toString(scheduled),
                    Long.toString(activation), Long.toString(keyDispatch), Long.toString(accepted), Long.toString(readStart),
                    Long.toString(readEnd), Long.toString(modelReady), Long.toString(pulse), Long.toString(captureStart),
                    Long.toString(paint), Long.toString(robotNs), Long.toString(pixelConversionNs),
                    Long.toString(negativeStart), Long.toString(negativeEnd), Integer.toString(attempts), Integer.toString(revision),
                    Long.toString(checkpointGeneration), Integer.toString(checkpointRevision), Long.toString(checkpointCapture),
                    Long.toString(checkpointPublishStart), Long.toString(ack), Long.toString(allocation), outcome, ackOutcome, Objects.toString(document, ""), correctness,
                    "2", actionId(), Objects.toString(target, ""), Integer.toString(offset),
                    Long.toString(preparationStart), Long.toString(preparationEnd), Long.toString(fxQueued),
                    Long.toString(dispatchAttempt), Long.toString(firstPulse), Long.toString(finished),
                    Long.toString(documentPrepareStart), Long.toString(documentPrepareEnd),
                    Long.toString(documentOpenStart), Long.toString(documentOpenEnd), Integer.toString(readyChecks),
                    Long.toString(readyCheckNs), Long.toString(roiNs), Long.toString(comparisonNs),
                    Long.toString(checkpointCaptureStart), Long.toString(keyTypeEnd)));
            writer.newLine();
        }
    }

    private record Checkpoint(ProjectDocumentRecovery.Layout layout, long captureStart, long captured) {}
    private record Publication(long generation, Checkpoint checkpoint, long start, long end,
            ProjectDocumentRecovery.Status status) {}
    private record CaptureObservation(Sample sample, int attempt, PixelBox roi, long pulse, long queued, long start, long end,
            long conversionNs, long comparisonNs, Classification classification, Raster diagnosticFrame) {}
    private record SavedFrame(Path path, Raster raster) {}

    /** Delegates to the App's production services while observing real replace and publish boundaries. */
    private static final class Trace {
        private final Queue<Sample> edits = new ConcurrentLinkedQueue<>();
        private final Queue<Publication> publications = new ConcurrentLinkedQueue<>();
        private final Map<String, ProjectDocuments.Editor> editors = new ConcurrentHashMap<>();
        volatile Checkpoint durable;
        volatile long durableGeneration;
        private final Map<Long, Checkpoint> captures = new ConcurrentHashMap<>();
        volatile Sample active;
        RecoveryBenchmarkControls controls;

        ProjectSession wrapSession(ProjectSession session) {
            return decorate(ProjectSession.class, session, Map.of(
                    "sourceReader", value -> ((Optional<?>) value).map(reader -> wrapReader((ProjectSourceReader) reader)),
                    "documents", value -> ((Optional<?>) value).map(documents -> wrapDocuments((ProjectDocuments) documents))));
        }

        private ProjectSourceReader wrapReader(ProjectSourceReader reader) {
            return new ProjectSourceReader() {
                @Override
                public Result read(Request request, BooleanSupplier cancelled) {
                    return reader.read(request, cancelled);
                }

                @Override
                public Prepared readPrepared(Request request, BooleanSupplier cancelled) {
                    Sample sample = active;
                    if (sample != null && request instanceof FileEntry entry
                            && !entry.relativePath().equals("src/" + sample.target)) sample = null;
                    if (sample != null && request instanceof InstalledSource && sample.mode != Mode.SDK) sample = null;
                    if (sample != null) sample.readStart = System.nanoTime();
                    try {
                        var prepared = reader.readPrepared(request, cancelled);
                        if (sample != null && prepared.result() instanceof Problem problem) {
                            sample.outcome = "read_" + problem.issue();
                        }
                        return prepared;
                    } catch (CancellationException cancelledRead) {
                        if (sample != null) sample.outcome = "cancelled";
                        throw cancelledRead;
                    } finally {
                        if (sample != null) sample.readEnd = System.nanoTime();
                    }
                }
            };
        }

        private ProjectDocuments wrapDocuments(ProjectDocuments documents) {
            return (ProjectDocuments) Proxy.newProxyInstance(ProjectDocuments.class.getClassLoader(),
                    new Class<?>[]{ProjectDocuments.class}, (proxy, method, args) -> {
                Sample sample = active;
                String name = method.getName();
                if (sample != null && name.equals("prepare")) sample.documentPrepareStart = System.nanoTime();
                if (sample != null && name.equals("open")) sample.documentOpenStart = System.nanoTime();
                Object result;
                try {
                    result = method.invoke(documents, args);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                } finally {
                    if (sample != null && name.equals("prepare")) sample.documentPrepareEnd = System.nanoTime();
                    if (sample != null && name.equals("open")) sample.documentOpenEnd = System.nanoTime();
                }
                if (name.equals("open") && result != null) return wrapEditor((ProjectDocuments.Editor) result);
                if (name.equals("recovery")) return ((Optional<?>) result).map(value -> wrapRecovery((ProjectDocumentRecovery) value));
                return result;
            });
        }

        private ProjectDocuments.Editor wrapEditor(ProjectDocuments.Editor editor) {
            var initial = editor.snapshot();
            if (initial.path() != null) editors.put(initial.path(), editor);
            return decorate(ProjectDocuments.Editor.class, editor, Map.of(), (name, args, value) -> {
                if (!name.equals("replace")) return value;
                var revision = (ProjectDocuments.Document) value;
                Sample sample = active;
                if (sample != null && sample.mode == Mode.EDIT && sample.accepted == 0
                        && ("src/" + sample.target).equals(revision.path())
                        && revision.revision() > (int) args[0]
                        && (int) args[1] == sample.offset && (int) args[2] == sample.offset
                        && "w".equals(args[3])) {
                    sample.document = revision.id();
                    sample.revision = revision.revision();
                    sample.ackOutcome = "pending";
                    sample.acceptedText = revision.text();
                    sample.accepted = System.nanoTime();
                    if (controls != null && controls.armed) {
                        try { controls.accepted(revision, sample.controlledExpectedSha256, sample.actionId(), sample.accepted); }
                        catch (Exception failure) { throw new IllegalStateException("Could not preserve controlled input", failure); }
                    }
                    edits.add(sample);
                }
                return value;
            });
        }

        private ProjectDocumentRecovery wrapRecovery(ProjectDocumentRecovery recovery) {
            if (controls != null) {
                try { controls.install(recovery); }
                catch (Exception failure) { throw new IllegalStateException("Cannot install journal control", failure); }
            }
            return new ProjectDocumentRecovery() {
                @Override
                public Startup restore() {
                    return recovery.restore();
                }

                @Override
                public Capture capture(Layout layout) {
                    long captureStart = System.nanoTime();
                    Capture capture = recovery.capture(layout);
                    if (controls != null) {
                        try { controls.captured(capture.generation(), layout, captureStart); }
                        catch (Exception failure) { throw new IllegalStateException("Cannot preserve captured oracle", failure); }
                    }
                    captures.put(capture.generation(), new Checkpoint(layout, captureStart, System.nanoTime()));
                    return capture;
                }

                @Override
                public Status publish(Capture capture) {
                    long start = System.nanoTime();
                    if (controls != null) {
                        try { controls.beforePublish(capture.generation()); }
                        catch (Exception failure) { throw new IllegalStateException("Publication control failed", failure); }
                    }
                    Status result = recovery.publish(capture);
                    long end = System.nanoTime();
                    Checkpoint checkpoint = captures.remove(capture.generation());
                    publications.add(new Publication(capture.generation(), checkpoint, start, end, result));
                    if (result.state() == State.DURABLE && result.durableGeneration() == capture.generation()) {
                        durable = checkpoint;
                        durableGeneration = result.durableGeneration();
                        for (Sample sample : edits) {
                            checkpoint.layout().tabs().stream()
                                    .filter(tab -> tab.id().equals(sample.document) && tab.revision() >= sample.revision)
                                    .findFirst().ifPresent(tab -> {
                                        sample.checkpointGeneration = capture.generation();
                                        sample.checkpointRevision = tab.revision();
                                        sample.checkpointCaptureStart = checkpoint.captureStart();
                                        sample.checkpointCapture = checkpoint.captured();
                                        sample.checkpointPublishStart = start;
                                        sample.ackOutcome = tab.revision() == sample.revision ? "exact" : "coalesced";
                                        sample.ack = end;
                                        edits.remove(sample);
                                    });
                        }
                    }
                    if (controls != null) {
                        try { controls.afterPublish(capture.generation(), result, end); }
                        catch (Exception failure) { throw new IllegalStateException("Receipt/cut control failed", failure); }
                    }
                    return result;
                }

                @Override
                public Status discard(Layout afterClose, Map<String, Integer> revisions) {
                    return recovery.discard(afterClose, revisions);
                }

                @Override
                public Status status() {
                    return recovery.status();
                }
            };
        }
    }

    @FunctionalInterface
    private interface CallObserver {
        Object observe(String method, Object[] args, Object value);
    }

    private static <T> T decorate(Class<T> type, T delegate, Map<String, Function<Object, Object>> observers) {
        return decorate(type, delegate, observers, (method, args, value) -> value);
    }

    private static <T> T decorate(Class<T> type, T delegate, Map<String, Function<Object, Object>> observers,
            CallObserver callObserver) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            try {
                Object result = method.invoke(delegate, args);
                var observer = observers.get(method.getName());
                return callObserver.observe(method.getName(), args, observer == null || result == null ? result : observer.apply(result));
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }));
    }

    private record Target(String name, String expected, TreeView<?> tree, boolean editable) {}
    private record PixelBox(double x, double y, int width, int height) {}

    record Raster(int width, int height, int[] pixels) {
        static Raster of(Image image) {
            int width = (int) image.getWidth();
            int height = (int) image.getHeight();
            int[] pixels = new int[width * height];
            var reader = image.getPixelReader();
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) pixels[y * width + x] = reader.getArgb(x, y);
            }
            return new Raster(width, height, pixels);
        }

        static Raster of(BufferedImage image) {
            int width = image.getWidth(), height = image.getHeight();
            return new Raster(width, height, image.getRGB(0, 0, width, height, null, 0, width));
        }

        Raster region(int x, int y, int regionWidth, int regionHeight) {
            if (x < 0 || y < 0 || regionWidth <= 0 || regionHeight <= 0
                    || x + regionWidth > width || y + regionHeight > height) throw new IllegalArgumentException("ROI outside capture");
            int[] result = new int[regionWidth * regionHeight];
            for (int row = 0; row < regionHeight; row++)
                System.arraycopy(pixels, (y + row) * width + x, result, row * regionWidth, regionWidth);
            return new Raster(regionWidth, regionHeight, result);
        }

        Raster logicalRegion(double x, double y, double regionWidth, double regionHeight, double logicalWidth, double logicalHeight) {
            double sx = width / logicalWidth, sy = height / logicalHeight;
            int left = (int) Math.round(x * sx), top = (int) Math.round(y * sy);
            int right = (int) Math.round((x + regionWidth) * sx), bottom = (int) Math.round((y + regionHeight) * sy);
            return region(left, top, right - left, bottom - top);
        }

        boolean hasInk() {
            int background = pixels[0];
            int varied = 0;
            for (var pixel : pixels) {
                if (pixel != background && ++varied >= 64) return true;
            }
            return false;
        }

        long difference(Raster other) {
            if (width != other.width || height != other.height) return Long.MAX_VALUE;
            long difference = 0;
            for (int index = 0; index < pixels.length; index++) {
                int a = pixels[index], b = other.pixels[index];
                difference += Math.abs((a & 255) - (b & 255));
                difference += Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255));
                difference += Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255));
            }
            return difference;
        }

        void save(Path path) throws IOException {
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, pixels, 0, width);
            ImageIO.write(image, "png", path.toFile());
        }

        static Raster load(Path path) throws IOException {
            var image = ImageIO.read(path.toFile());
            int width = image.getWidth(), height = image.getHeight();
            return new Raster(width, height, image.getRGB(0, 0, width, height, null, 0, width));
        }
    }

    record Reference(Raster expected, Raster other, List<Raster> positives, List<Raster> negatives,
            long contrast) {
        Reference(Raster expected, Raster other) {
            this(expected, other, List.of(expected), List.of(other), expected.difference(other));
        }

        Reference {
            if (contrast == Long.MAX_VALUE || contrast < 120) {
                throw new IllegalStateException("Frame calibration cannot distinguish the two screen patches: " + contrast);
            }
        }

        static Reference editBank(Reference[] references) {
            var positives = new ArrayList<Raster>();
            var negatives = new ArrayList<Raster>();
            for (Reference reference : references) {
                if (positives.stream().noneMatch(r -> r.difference(reference.expected) == 0)) positives.add(reference.expected);
                if (negatives.stream().noneMatch(r -> r.difference(reference.other) == 0)) negatives.add(reference.other);
            }
            long contrast = positives.stream().flatMapToLong(a -> negatives.stream().mapToLong(a::difference)).min().orElseThrow();
            return new Reference(positives.getFirst(), negatives.getFirst(), List.copyOf(positives), List.copyOf(negatives), contrast);
        }

        Classification classify(Raster frame) {
            long expectedDistance = positives.stream().mapToLong(r -> r.difference(frame)).min().orElseThrow();
            long otherDistance = negatives.stream().mapToLong(r -> r.difference(frame)).min().orElseThrow();
            return new Classification(expectedDistance, otherDistance, contrast,
                    expectedDistance <= contrast / 4 && expectedDistance < otherDistance);
        }

        boolean matches(Raster frame) {
            return classify(frame).matches();
        }
    }

    private record Classification(long positiveDistance, long negativeDistance, long contrast, boolean matches) {}

    private static final class Run implements AutoCloseable {
        private final Path output;
        private final String frontend, label;
        private final ProjectReference project;
        private final Harness harness;
        private final ExecutorService operations;
        private final DefaultProjectSessionFactory sessions;
        private final Path scratch;
        private final Map<String, String> dirtyImports = new LinkedHashMap<>();
        private byte[] acknowledgedCheckpoint;
        private final TreeView<?> files;
        private final Robot robot;
        private final Trace trace = new Trace();
        private final ThreadMXBean allocations = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        private final Scene scene;
        private final long processReady;
        private volatile boolean focusLost;
        private final BenchmarkFocusGuard focusGuard = new BenchmarkFocusGuard();
        private volatile CompletableFuture<String> focusDiagnostic;
        private final Queue<String> focusEvents = new ConcurrentLinkedQueue<>();
        private final Queue<Map<String, Object>> focusWindows = new ConcurrentLinkedQueue<>();
        private final Map<String, Reference> protocolAwtBanks = new HashMap<>();
        private final Queue<CaptureObservation> observations = new ConcurrentLinkedQueue<>();
        private final Queue<SavedFrame> savedFrames = new ConcurrentLinkedQueue<>();

        Run(Path output, String frontend, String label) throws Exception {
            this.output = output;
            this.frontend = frontend;
            this.label = label;
            var mapper = new ObjectMapper();
            scratch = Files.createDirectories(output.resolve("sessions").resolve(label).resolve(frontend));
            var setups = new ProjectLocalStudioSetupStore(mapper);
            var catalog = new ProjectCatalogService(scratch, mapper, setups);
            var known = new KnownProjectsService(scratch.resolve("known.txt"), catalog);
            var states = new ProjectLocalStudioStateStore(mapper);
            var windows = new JsonWindowStateStore(scratch.resolve("windows.json"), mapper);
            Path corpus = output.resolve("corpus").resolve(frontend);
            Path root = Files.createDirectory(scratch.resolve("project"));
            try (var paths = Files.walk(corpus)) {
                for (Path from : paths.toList()) {
                    Path target = root.resolve(corpus.relativize(from));
                    if (Files.isDirectory(from)) Files.createDirectories(target);
                    else Files.copy(from, target);
                }
            }
            project = catalog.openProject(root);
            trace.controls = RecoveryBenchmarkControls.fromProperties(scratch);
            operations = Executors.newSingleThreadExecutor();
            LspLifecyclePort noLsp = new LspLifecyclePort() {
                @Override public void boot(ProjectReference ref) {}
                @Override public void shutdown(ProjectReference ref) {}
            };
            var factory = new StudioApplicationConfiguration().projectSessionFactory(states, setups, noLsp,
                    new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations),
                    AutomationConnectionLifecycle.none(), AgentIntegrationPreparation.unavailable(), null, null, null);
            sessions = factory;
            Harness launched = null;
            try {
                var app = new StudioProjectsDesktopTest();
                app.temporary = scratch;
                launched = app.launch(catalog, known, setups, windows, noRuntimeSettings(), null,
                        new ProjectSessionFactory() {
                            @Override
                            public ProjectSession open(ProjectReference ref) {
                                return trace.wrapSession(factory.open(ref));
                            }

                            @Override
                            public ProjectSession openForPlay(ProjectReference ref) {
                                return trace.wrapSession(factory.openForPlay(ref));
                            }
                        });
                harness = launched;
                openCode(harness, project);
                scene = fx(() -> harness.stage().getScene());
                fx(() -> {
                    var screen = Screen.getPrimary();
                    var bounds = screen.getVisualBounds();
                    if (bounds.getWidth() < 1250 || bounds.getHeight() < 921) {
                        throw new IllegalStateException("Primary display cannot fit 1250 × 921: " + bounds);
                    }
                    var stage = harness.stage();
                    stage.setMaximized(false);
                    stage.setWidth(1250);
                    stage.setHeight(921);
                    stage.setX(Double.parseDouble(System.getProperty("studio.benchmark.stageX",
                            Double.toString(bounds.getMinX() + (bounds.getWidth() - 1250) / 2))));
                    stage.setY(Double.parseDouble(System.getProperty("studio.benchmark.stageY",
                            Double.toString(bounds.getMinY() + (bounds.getHeight() - 921) / 2))));
                    return null;
                });
                foreground(harness.stage());
                robot = fx(Robot::new);
                files = showFilesForOpening(harness);
                processReady = System.nanoTime();
                Files.writeString(scratch.resolve("host.txt"), fx(() -> {
                    var stage = harness.stage();
                    return "pid=" + ProcessHandle.current().pid() + "\n"
                            + "readyMonotonicNs=" + processReady + "\n"
                            + "jvmUptimeAtReadyMs=" + ManagementFactory.getRuntimeMXBean().getUptime() + "\n"
                            + "java=" + Runtime.version() + "\n"
                            + "flags=" + ManagementFactory.getRuntimeMXBean().getInputArguments() + "\n"
                            + "javafx=" + System.getProperty("javafx.runtime.version") + "\n"
                            + "stage=" + stage.getX() + "," + stage.getY() + "," + stage.getWidth() + "," + stage.getHeight() + "\n"
                            + "outputScale=" + stage.getOutputScaleX() + "," + stage.getOutputScaleY() + "\n"
                            + "primary=" + Screen.getPrimary().getBounds() + "\n"
                            + "visualBounds=" + Screen.getPrimary().getVisualBounds() + "\n";
                }));
                if (allocations.isThreadAllocatedMemorySupported() && !allocations.isThreadAllocatedMemoryEnabled()) {
                    allocations.setThreadAllocatedMemoryEnabled(true);
                }
                if (!label.startsWith("cold-")) loadTabs();
                fx(() -> {
                    harness.stage().focusedProperty().addListener((observable, oldValue, focused) -> {
                        focusGuard.observe(focused, scene.getFocusOwner(), System.nanoTime());
                        if (focusGuard.stopped()) { focusLost = true; recordFocusDiagnostic(); }
                        Sample sample = trace.active;
                        focusEvents.add(System.nanoTime() + "\t" + focused + "\t" + harness.stage().isIconified()
                                + "\t" + harness.stage().isShowing() + "\t" + (sample == null ? "outside_action" : sample.actionId()));
                        if (!focused && Boolean.getBoolean("studio.benchmark.diagnostics.focusWindows")) {
                            var ownedWindows = javafx.stage.Window.getWindows().stream().map(window -> Map.<String, Object>of(
                                    "type", window.getClass().getName(), "benchmarkStage", window == harness.stage(),
                                    "focused", window.isFocused(), "showing", window.isShowing(),
                                    "title", window instanceof javafx.stage.Stage stage ? String.valueOf(stage.getTitle()) : "",
                                    "ownerType", window instanceof javafx.stage.Stage stage && stage.getOwner() != null
                                            ? stage.getOwner().getClass().getName() : "")).toList();
                            focusWindows.add(Map.of("timeNs", System.nanoTime(), "actionId",
                                    sample == null ? "outside_action" : sample.actionId(), "windows", ownedWindows));
                        }
                    });
                    scene.focusOwnerProperty().addListener((observable, oldValue, owner) -> {
                        focusGuard.observe(harness.stage().isFocused(), owner, System.nanoTime());
                        if (focusGuard.stopped()) { focusLost = true; recordFocusDiagnostic(); }
                    });
                    return null;
                });
            } catch (Exception | Error failure) {
                try {
                    if (launched != null) {
                        try {
                            discardDocumentsForTeardown(launched);
                            launched.close();
                        } catch (Exception | Error cleanup) {
                            failure.addSuppressed(cleanup);
                        } finally {
                            launched.worker().shutdownNow();
                        }
                    }
                    factory.close();
                } finally {
                    operations.shutdownNow();
                }
                throw failure;
            }
        }

        private void loadTabs() throws Exception {
            for (int index = 0; index < TOTAL_DOCUMENTS - 2; index++) {
                String filename = filler(index, frontend);
                Target target = local(filename);
                unmeasuredOpen(target);
                if (index == 1 || index == 2) {
                    var editor = fx(() -> editor());
                    String expected = target.expected();
                    int surrogate = expected.indexOf("😀");
                    String changed = expected.substring(0, surrogate) + "𐐷" + expected.substring(surrogate + 2);
                    fx(() -> {
                        replaceEditorText(editor, surrogate, surrogate + 2, "𐐷");
                        if (!editorText(editor).equals(changed)) {
                            throw new IllegalStateException("UTF-16 edit mismatch for " + filename);
                        }
                        return null;
                    });
                    String path = "src/" + filename;
                    var binding = trace.editors.get(path);
                    if (binding == null || !binding.snapshot().dirty() || !binding.snapshot().text().equals(changed)) {
                        throw new IllegalStateException("Backend UTF-16 change did not commit for " + path);
                    }
                    dirtyImports.put(path, changed);
                }
            }
            String unsupported = "unsupported-utf16" + extension(frontend);
            selectDocumentLeaf(files, unsupported);
            fx(() -> {
                enterSource(files);
                return null;
            });
            await(() -> fx(() -> documentNoticeContains(harness.stage(), "valid UTF-8")
                    || documentNoticeContains(harness.stage(), "unsupported characters")));
            fx(() -> {
                var tabs = documentTabs();
                if (tabs.getTabs().size() != TOTAL_DOCUMENTS - 2) {
                    throw new IllegalStateException("Unsupported UTF-16 source produced a tab");
                }
                return null;
            });
        }

        private Target local(String filename) throws IOException {
            String raw = Files.readString(project.rootPath().resolve("src").resolve(filename));
            boolean hasLoneCr = raw.replace("\r\n", "").contains("\r");
            return new Target(filename, normalized(raw), files, !hasLoneCr);
        }

        private Target sdk(int kib) throws Exception {
            var tree = (TreeView<?>) fx(() -> scene.lookup("#code-bundled-sources-tree"));
            if (tree == null || tree.getRoot() == null) {
                fire(harness.stage(), "code-show-dependencies");
                await(() -> fx(() -> scene.lookup("#code-bundled-sources-tree") instanceof TreeView<?> ready
                        && ready.getRoot() != null));
                tree = (TreeView<?>) fx(() -> scene.lookup("#code-bundled-sources-tree"));
            }
            return new Target(name(Mode.SDK, kib, false, FIXTURE),
                    normalized(input("sdk-" + kib, kib * 1024, true, false)), tree, false);
        }

        private boolean ready(Target target, String expected) throws Exception {
            var tabs = documentTabs();
            var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
            if (selected == null || !selected.getText().equals(target.name())) return false;
            var node = editor();
            return node != null && node.isVisible() && !node.isDisabled()
                    && (Boolean) editorCall(node, "isEditable") == target.editable()
                    && editorText(node).equals(expected);
        }

        private TabPane cachedDocumentTabs;
        private record CachedEditor(Node content, Node editor) {}
        private final Map<Tab, CachedEditor> cachedEditors = new IdentityHashMap<>();
        private final javafx.collections.ListChangeListener<Tab> evictClosedEditors = change -> {
            while (change.next()) change.getRemoved().forEach(cachedEditors::remove);
        };

        /** Harness-only handles. Never cache text, readiness or a rendering result. FX thread only. */
        private TabPane documentTabs() {
            if (cachedDocumentTabs == null || cachedDocumentTabs.getScene() != scene) {
                if (cachedDocumentTabs != null) cachedDocumentTabs.getTabs().removeListener(evictClosedEditors);
                cachedDocumentTabs = openDocumentTabs(harness.stage());
                cachedEditors.clear();
                if (cachedDocumentTabs != null) cachedDocumentTabs.getTabs().addListener(evictClosedEditors);
            }
            return cachedDocumentTabs;
        }

        private Node editor() {
            var selected = documentTabs().getSelectionModel().getSelectedItem();
            if (selected == null || selected.getContent() == null) return null;
            var content = selected.getContent();
            var cached = cachedEditors.get(selected);
            if (cached == null || cached.content() != content || !descendantOf(cached.editor(), content)) {
                var node = content.lookup(".code-editor");
                cached = node == null ? null : new CachedEditor(content, node);
                if (cached != null) cachedEditors.put(selected, cached);
            }
            return cached == null ? null : cached.editor();
        }

        private boolean descendantOf(Node node, Node ancestor) {
            for (Node current = node; current != null; current = current.getParent())
                if (current == ancestor) return true;
            return false;
        }

        private void unmeasuredOpen(Target target) throws Exception {
            selectDocumentLeaf(target.tree(), target.name());
            fx(() -> {
                enterSource(target.tree());
                return null;
            });
            try {
                await(() -> fx(() -> ready(target, target.expected())));
            } catch (AssertionError failure) {
                System.err.println("Preparing source " + target.name() + " expected " + target.expected().length()
                        + "/" + target.editable() + " observed " + fx(() -> {
                            var tabs = documentTabs();
                            var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
                            if (selected == null) return "no selected tab";
                            var node = editor();
                            return selected.getText() + "/" + (node == null ? "no editor"
                                    : editorText(node).length() + "/" + editorCall(node, "isEditable"));
                        }));
                throw failure;
            }
        }

        private boolean contains(Target target) {
            return documentTabs().getTabs().stream().anyMatch(tab -> tab.getText().equals(target.name()));
        }

        private Tab tab(Target target) {
            for (var candidate : documentTabs().getTabs())
                if (candidate.getText().equals(target.name())) return candidate;
            throw new IllegalStateException("No document tab for " + target.name());
        }

        private void select(Target target) {
            documentTabs().getSelectionModel().select(tab(target));
        }

        private void closeTarget(Target target) {
            if (!contains(target)) return;
            Tab tab = tab(target);
            javafx.event.Event.fireEvent(tab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
        }

        @SuppressWarnings("unchecked")
        private PixelBox crop(Node node, int first, int last) throws Exception {
            var projected = (Optional<Bounds>) node.getClass().getMethod("getCharacterBoundsOnScreen", int.class, int.class)
                    .invoke(node, first, last);
            if (projected.isEmpty()) return null;
            var bounds = projected.orElseThrow();
            int left = (int) Math.ceil(bounds.getMinX() + 1);
            int top = (int) Math.ceil(bounds.getMinY() + 1);
            int right = left + (last - first == 1 ? 5 : 126);
            int bottom = top + 13;
            if (right <= left || bottom <= top || !Screen.getPrimary().getBounds().contains(left, top, right - left, bottom - top)) {
                throw new IllegalStateException("Invalid visible glyph bounds: " + bounds);
            }
            return new PixelBox(left, top, right - left, bottom - top);
        }

        private Raster raster(PixelBox box) {
            if (box == null) return null;
            return Raster.of(captureImage(box));
        }

        private Image captureImage(PixelBox box) {
            return robot.getScreenCapture(null, box.x(), box.y(), box.width(), box.height(), false);
        }

        private Raster calibration(Target target) throws Exception {
            fx(() -> {
                select(target);
                Platform.requestNextPulse();
                return null;
            });
            long deadline = System.nanoTime() + TIMEOUT;
            Raster latest = null;
            do {
                Thread.sleep(35);
                Raster observed = fx(() -> {
                    if (!focused() || !ready(target, target.expected())) return null;
                    return raster(crop(editor(), 3, 25));
                });
                if (observed != null && observed.hasInk() && latest != null && observed.difference(latest) < 120) {
                    return observed;
                }
                latest = observed;
            } while (System.nanoTime() < deadline);
            if (latest != null) latest.save(scratch.resolve("failed-calibration-" + target.name() + ".png"));
            saveStageCapture(scratch.resolve("failed-calibration-window.png"));
            throw new IllegalStateException("Expected visible source text during calibration of " + target.name());
        }

        private void watch(Sample sample, Target target, String expected, int first, int last,
                Reference reference, Runnable action) throws Exception {
            var completed = new CompletableFuture<Void>();
            Runnable afterLayout = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (sample.activation == 0) return;
                        if (sample.firstPulse == 0) sample.firstPulse = System.nanoTime();
                        if (!sample.outcome.equals("pending") || System.nanoTime() - sample.activation > TIMEOUT) {
                            if (sample.outcome.equals("pending")) sample.outcome = sample.modelReady == 0
                                    ? "model_timeout" : "paint_timeout";
                            finish();
                            return;
                        }
                        if (!focused()) {
                            sample.outcome = "focus_lost";
                            finish();
                            return;
                        }
                        if (sample.modelReady == 0) {
                            long checkStart = System.nanoTime();
                            boolean ready = !(sample.mode == Mode.EDIT && sample.accepted == 0) && ready(target, expected);
                            sample.readyChecks++;
                            sample.readyCheckNs += System.nanoTime() - checkStart;
                            if (!ready) {
                                Platform.requestNextPulse();
                                return;
                            }
                            sample.modelReady = System.nanoTime();
                            Platform.requestNextPulse();
                            return;
                        }
                        sample.pulse = System.nanoTime();
                        long roiStart = System.nanoTime();
                        PixelBox box = crop(editor(), first, last);
                        sample.roiNs += System.nanoTime() - roiStart;
                        if (box == null) {
                            Platform.requestNextPulse();
                            return;
                        }
                        long observedPulse = sample.pulse;
                        long captureQueued = System.nanoTime();
                        Platform.runLater(() -> {
                            if (completed.isDone()) return;
                            try {
                                if (!focused()) {
                                    sample.outcome = "focus_lost";
                                    finish();
                                    return;
                                }
                                long before = System.nanoTime();
                                Image image = captureImage(box);
                                long after = System.nanoTime();
                                Raster actual = Raster.of(image);
                                sample.captureStart = before;
                                sample.robotNs += after - before;
                                long conversionNs = System.nanoTime() - after;
                                sample.pixelConversionNs += conversionNs;
                                long compareStart = System.nanoTime();
                                Classification classification = reference.classify(actual);
                                long comparisonNs = System.nanoTime() - compareStart;
                                sample.comparisonNs += comparisonNs;
                                sample.attempts++;
                                observations.add(new CaptureObservation(sample, sample.attempts, box, observedPulse, captureQueued, before, after,
                                        conversionNs, comparisonNs, classification, sample.diagnostic == null ? null : actual));
                                // Retain small rasters in memory; PNG encoding and disk writes happen after the repetition.
                                if (sample.diagnostic != null) {
                                    savedFrames.add(new SavedFrame(sample.diagnostic.resolve("capture-%03d.png".formatted(sample.attempts)), actual));
                                }

                                if (classification.matches()) {
                                    sample.positiveFrame = actual;
                                    sample.paint = after;
                                    sample.outcome = "ok";
                                    if (sample.input == 0 && (sample.warmup || sample.mode == Mode.COLD)) {
                                        savedFrames.add(new SavedFrame(output.resolve("%s-%s-%s-%s-%s.png".formatted(label, frontend,
                                                sample.mode, sample.kib, sample.repetition)), actual));
                                    }
                                    finish();
                                } else {
                                    sample.negativeFrame = actual;
                                    sample.negativeStart = before;
                                    sample.negativeEnd = after;
                                    Platform.requestNextPulse();
                                }
                            } catch (Exception | Error exception) {
                                completed.completeExceptionally(exception);
                                scene.removePostLayoutPulseListener(this);
                            }
                        });
                    } catch (Exception | Error exception) {
                        completed.completeExceptionally(exception);
                        scene.removePostLayoutPulseListener(this);
                    }
                }

                private void finish() {
                    sample.finished = System.nanoTime();
                    scene.removePostLayoutPulseListener(this);
                    completed.complete(null);
                }
            };
            long wait = sample.scheduled - System.nanoTime();
            if (sample.mode == Mode.EDIT && wait > 0) LockSupport.parkNanos(wait);
            trace.active = sample;
            try {
                sample.fxQueued = System.nanoTime();
                fx(() -> {
                    sample.dispatchAttempt = System.nanoTime();
                    if (System.currentTimeMillis() >= STOP_EPOCH_MS) {
                        sample.outcome = "session_deadline";
                        completed.complete(null);
                        return null;
                    }
                    if (!focused() || sample.mode == Mode.EDIT && scene.getFocusOwner() != editor()) {
                        sample.outcome = "focus_lost";
                        completed.complete(null);
                        return null;
                    }
                    scene.addPostLayoutPulseListener(afterLayout);
                    long now = System.nanoTime();
                    if (sample.mode == Mode.EDIT && now > sample.scheduled + MAX_LATENESS) {
                        sample.outcome = "missed_slot";
                        completed.complete(null);
                        return null;
                    }
                    sample.activation = now;
                    action.run();
                    Platform.requestNextPulse();
                    return null;
                });
                completed.get(5, TimeUnit.SECONDS);
            } catch (TimeoutException noPulse) {
                sample.outcome = "pulse_timeout";
            } catch (Exception | Error failure) {
                sample.outcome = "harness_error";
                failure.printStackTrace();
            } finally {
                if (sample.finished == 0) sample.finished = System.nanoTime();
                trace.active = null;
                fx(() -> {
                    scene.removePostLayoutPulseListener(afterLayout);
                    return null;
                });
            }
        }

        private record ProtocolFrame(Sample sample, Target target, String expected, int end, Reference reference) {}

        /** Captures native pixels independently from delivery of the FX callback. */
        private final class ProtocolVisuals implements AutoCloseable, Runnable {
            private final List<ProtocolFrame> pending = new ArrayList<>(); // FX thread only
            private boolean captureQueued;
            private volatile boolean closed;
            private volatile long viewEpoch;
            private final boolean awt = System.getProperty("studio.benchmark.protocol.capture", "fx").equals("awt");
            private final boolean enabled = Boolean.parseBoolean(System.getProperty("studio.benchmark.protocol.visual", "true"));
            private final ExecutorService captureWorker = Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "benchmark-screen-capture");
                thread.setDaemon(true);
                return thread;
            });
            private final Queue<String> discarded = new ConcurrentLinkedQueue<>();
            private final javafx.beans.InvalidationListener invalidateView = ignored -> viewEpoch++;
            private java.awt.Robot awtRobot; // worker only

            ProtocolVisuals() throws Exception {
                String backend = System.getProperty("studio.benchmark.protocol.capture", "fx");
                if (!List.of("fx", "awt").contains(backend)) throw new IllegalArgumentException("Unknown capture backend: " + backend);
                if (enabled) fx(() -> {
                    scene.addPostLayoutPulseListener(this);
                    documentTabs().getSelectionModel().selectedItemProperty().addListener(invalidateView);
                    harness.stage().xProperty().addListener(invalidateView);
                    harness.stage().yProperty().addListener(invalidateView);
                    harness.stage().widthProperty().addListener(invalidateView);
                    harness.stage().heightProperty().addListener(invalidateView);
                    return null;
                });
            }

            @Override public void run() {
                long pulse = System.nanoTime();
                pending.removeIf(frame -> !frame.sample().outcome.equals("pending"));
                for (var frame : pending) {
                    var sample = frame.sample();
                    if (sample.firstPulse == 0) sample.firstPulse = pulse;
                    if (sample.activation != 0 && pulse - sample.activation > TIMEOUT) {
                        sample.outcome = sample.modelReady == 0 ? "model_timeout" : "paint_timeout";
                        sample.finished = pulse;
                    }
                }
                if (captureQueued || pending.isEmpty()) return;
                try {
                    var frames = new ArrayList<ProtocolFrame>();
                    var boxes = new ArrayList<PixelBox>();
                    for (var frame : pending) {
                        var sample = frame.sample();
                        if (sample.accepted == 0 || !sample.outcome.equals("pending")) continue;
                        long before = System.nanoTime();
                        boolean ready = protocolReady(frame.target(), frame.expected(), frame.end());
                        sample.readyChecks++;
                        sample.readyCheckNs += System.nanoTime() - before;
                        if (!ready) continue;
                        if (sample.modelReady == 0) sample.modelReady = System.nanoTime();
                        PixelBox box = crop(editor(), frame.end() - 1, frame.end());
                        if (box != null) { frames.add(frame); boxes.add(box); sample.pulse = pulse; }
                    }
                    if (frames.isEmpty()) { Platform.requestNextPulse(); return; }
                    double left = boxes.stream().mapToDouble(PixelBox::x).min().orElseThrow();
                    double top = boxes.stream().mapToDouble(PixelBox::y).min().orElseThrow();
                    double right = boxes.stream().mapToDouble(b -> b.x() + b.width()).max().orElseThrow();
                    double bottom = boxes.stream().mapToDouble(b -> b.y() + b.height()).max().orElseThrow();
                    var union = new PixelBox(left, top, (int) (right - left), (int) (bottom - top));
                    long queued = System.nanoTime(), epoch = viewEpoch;
                    captureQueued = true;
                    Platform.runLater(() -> {
                        if (closed || epoch != viewEpoch) { releaseCapture(); return; }
                        if (!focused()) {
                            frames.forEach(f -> f.sample().outcome = "focus_lost");
                            releaseCapture();
                            return;
                        }
                        if (awt) captureWorker.execute(() -> captureAwt(frames, boxes, union, pulse, queued, epoch));
                        else {
                            try {
                                long before = System.nanoTime();
                                Image image = captureImage(union);
                                long after = System.nanoTime();
                                Raster raster = Raster.of(image);
                                classify(frames, boxes, union, raster, pulse, queued, before, after, System.nanoTime() - after);
                            } catch (Exception | Error failure) { fail(frames, failure); }
                            finally { releaseCapture(); }
                        }
                    });
                } catch (Exception | Error failure) { fail(pending, failure); }
            }

            private void captureAwt(List<ProtocolFrame> frames, List<PixelBox> boxes, PixelBox union,
                    long pulse, long queued, long epoch) {
                try {
                    if (awtRobot == null) awtRobot = new java.awt.Robot();
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100);
                    while (!closed && !focusLost && epoch == viewEpoch && System.nanoTime() < deadline
                            && frames.stream().anyMatch(f -> f.sample().outcome.equals("pending"))) {
                        long before = System.nanoTime();
                        var multi = awtRobot.createMultiResolutionScreenCapture(new java.awt.Rectangle(
                                (int) union.x(), (int) union.y(), union.width(), union.height()));
                        var image = (BufferedImage) multi.getResolutionVariants().getLast();
                        long after = System.nanoTime();
                        if (closed || focusLost || epoch != viewEpoch) {
                            discarded.add(before + "\t" + after + "\t" + epoch + "\t" + viewEpoch + "\tview_or_focus_changed");
                            break;
                        }
                        Raster raster = Raster.of(image);
                        classify(frames, boxes, union, raster, pulse, queued, before, after, System.nanoTime() - after);
                        if (frames.stream().anyMatch(f -> f.sample().outcome.equals("pending")))
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                    }
                } catch (Exception | Error failure) { fail(frames, failure); }
                finally { Platform.runLater(this::releaseCapture); }
            }

            /** In AWT mode only the worker writes these visual fields; outcome publishes the completed frame. */
            private void classify(List<ProtocolFrame> frames, List<PixelBox> boxes, PixelBox union, Raster raster,
                    long pulse, long queued, long before, long after, long conversion) {
                boolean sharedCostAssigned = false;
                for (int i = 0; i < frames.size(); i++) {
                    var frame = frames.get(i);
                    var sample = frame.sample();
                    if (!sample.outcome.equals("pending") || after > sample.activation + TIMEOUT) continue;
                    var box = boxes.get(i);
                    Raster actual = raster.logicalRegion(box.x() - union.x(), box.y() - union.y(),
                            box.width(), box.height(), union.width(), union.height());
                    sample.captureStart = before;
                    long attributedConversion = sharedCostAssigned ? 0 : conversion;
                    if (!sharedCostAssigned) { sample.robotNs += after - before; sample.pixelConversionNs += conversion; }
                    sharedCostAssigned = true;
                    long compare = System.nanoTime();
                    var classification = frame.reference().classify(actual);
                    long comparison = System.nanoTime() - compare;
                    sample.comparisonNs += comparison;
                    sample.attempts++;
                    observations.add(new CaptureObservation(sample, sample.attempts, box, pulse, queued, before, after,
                            attributedConversion, comparison, classification, null));
                    if (classification.matches()) {
                        sample.positiveFrame = actual;
                        sample.paint = after;
                        sample.finished = System.nanoTime();
                        sample.outcome = "ok";
                    } else {
                        sample.negativeFrame = actual;
                        sample.negativeStart = before;
                        sample.negativeEnd = after;
                    }
                }
            }

            private void releaseCapture() { captureQueued = false; if (!closed) Platform.requestNextPulse(); }

            private void fail(List<ProtocolFrame> frames, Throwable failure) {
                frames.forEach(f -> { if (f.sample().outcome.equals("pending")) f.sample().outcome = "harness_error"; });
                failure.printStackTrace();
            }

            void awaitResults() throws Exception {
                if (!enabled) {
                    fx(() -> {
                        for (var frame : pending) {
                            var sample = frame.sample();
                            if (sample.outcome.equals("pending")) {
                                sample.finished = System.nanoTime();
                                sample.outcome = "visual_observer_disabled";
                            }
                        }
                        return null;
                    });
                    return;
                }
                long deadline = System.nanoTime() + TIMEOUT + TimeUnit.SECONDS.toNanos(1);
                while (fx(() -> pending.stream().anyMatch(f -> f.sample().outcome.equals("pending"))) && System.nanoTime() < deadline)
                    LockSupport.parkNanos(1_000_000);
                fx(() -> { for (var f : pending) if (f.sample().outcome.equals("pending")) f.sample().outcome = "pulse_timeout"; return null; });
            }

            @Override public void close() throws Exception {
                fx(() -> {
                    closed = true;
                    scene.removePostLayoutPulseListener(this);
                    documentTabs().getSelectionModel().selectedItemProperty().removeListener(invalidateView);
                    harness.stage().xProperty().removeListener(invalidateView);
                    harness.stage().yProperty().removeListener(invalidateView);
                    harness.stage().widthProperty().removeListener(invalidateView);
                    harness.stage().heightProperty().removeListener(invalidateView);
                    return null;
                });
                captureWorker.shutdownNow();
                if (!captureWorker.awaitTermination(5, TimeUnit.SECONDS))
                    throw new IllegalStateException("Native screen capture did not terminate");
                fx(() -> { pending.clear(); return null; });
                var rows = new ArrayList<String>();
                rows.add("start\tend\texpectedEpoch\tobservedEpoch\treason");
                rows.addAll(discarded);
                Files.write(scratch.resolve("protocol-capture-discards.tsv"), rows);
            }
        }

        private boolean recoveryQuiescent() throws Exception {
            var field = harness.window().getClass().getDeclaredField("activeDocumentRequests");
            field.setAccessible(true);
            var pump = field.get(harness.window());
            if (pump == null) return false;
            for (String name : List.of("recoveryChanged", "recoveryWriting", "recoveryLoading", "recoveryInstalling", "recoveryFlushing")) {
                var flag = pump.getClass().getDeclaredField(name);
                flag.setAccessible(true);
                if (flag.getBoolean(pump)) return false;
            }
            return trace.durable != null;
        }

        /** Native omission/contrast control, separate from every performance estimator. */
        private void protocolProbe(BufferedWriter writer, Target target, RecoveryBenchmarkProtocol.Cell cell) throws Exception {
            var bank = protocolAwtBanks.get(target.name());
            if (bank == null) throw new IllegalStateException("Native probe requires AWT calibration");
            var nativeRobot = new java.awt.Robot();
            var expected = new StringBuilder(cell.initial());
            var samples = new ArrayList<Sample>();
            var records = new ArrayList<Map<String, Object>>();
            int inserted = 0;
            try {
                for (int i = 0; i < 6; i++) {
                    int offset = 3 + inserted;
                    var sample = new Sample(Mode.EDIT, frontend, cell.kib(), -2, i, true, System.nanoTime() + INTERVAL);
                    sample.target = target.name();
                    sample.offset = offset;
                    samples.add(sample);
                    fx(() -> { select(target); editor().requestFocus(); selectEditorRange(editor(), offset, offset); return null; });
                    Thread.sleep(110);
                    PixelBox box = fx(() -> {
                        if (!focused()) throw new IllegalStateException("Probe lost focus");
                        return crop(editor(), offset, offset + 1);
                    });
                    Raster before = awtPatch(nativeRobot, box);
                    before.save(scratch.resolve("native-probe-" + i + "-before.png"));
                    if (bank.matches(before)) throw new IllegalStateException("Native probe false positive before input " + i);
                    if (i == 1) {
                        Thread.sleep(110);
                        Raster omitted = awtPatch(nativeRobot, box);
                        omitted.save(scratch.resolve("native-probe-" + i + "-omitted.png"));
                        if (bank.matches(omitted)) throw new IllegalStateException("Native omitted input produced a false positive");
                        sample.outcome = "controlled_omission";
                    } else {
                        trace.active = sample;
                        fx(() -> {
                            if (!focused()) throw new IllegalStateException("Probe lost focus before input");
                            sample.activation = sample.keyDispatch = System.nanoTime();
                            robot.keyType(KeyCode.W);
                            sample.keyTypeEnd = System.nanoTime();
                            return null;
                        });
                        long deadline = System.nanoTime() + TIMEOUT;
                        while (sample.accepted == 0 && System.nanoTime() < deadline) LockSupport.parkNanos(100_000);
                        if (sample.accepted == 0) throw new IllegalStateException("Native probe input not accepted");
                        expected.insert(offset, 'w');
                        inserted++;
                        if (!sample.acceptedText.equals(expected.toString())) throw new IllegalStateException("Native probe oracle differs");
                        Raster actual;
                        do {
                            if (!fx(this::focused)) throw new IllegalStateException("Probe lost focus during capture");
                            sample.captureStart = System.nanoTime();
                            actual = awtPatch(nativeRobot, box);
                            sample.paint = System.nanoTime();
                            sample.attempts++;
                            if (bank.matches(actual)) break;
                            LockSupport.parkNanos(2_000_000);
                        } while (System.nanoTime() < deadline);
                        actual.save(scratch.resolve("native-probe-" + i + "-after.png"));
                        if (!bank.matches(actual)) { sample.paint = 0; throw new IllegalStateException("Native probe missed accepted glyph"); }
                        sample.outcome = "ok";
                    }
                    sample.finished = System.nanoTime();
                    String text = fx(() -> editorText(editor()));
                    if (!text.equals(expected.toString())) throw new IllegalStateException("Native probe changed omitted/oracle text");
                    records.add(Map.of("index", i, "outcome", sample.outcome, "offset", offset,
                            "acceptedCount", inserted, "actualSha256", RecoveryBenchmarkProtocol.hash(text),
                            "expectedSha256", RecoveryBenchmarkProtocol.hash(expected.toString())));
                    trace.active = null;
                }
                waitForAck(samples);
                if (samples.stream().filter(s -> s.accepted > 0).anyMatch(s -> s.ack == 0))
                    throw new IllegalStateException("Native probe missing DURABLE receipt");
                if (!verifyEditsAndReset(target, expected.toString())) throw new IllegalStateException("Native probe reset mismatch");
            } finally {
                trace.active = null;
                for (var sample : samples) sample.write(writer, -1);
                writer.flush();
                new ObjectMapper().writeValue(scratch.resolve("native-probe-oracles.json").toFile(), records);
            }
        }

        private Raster awtPatch(java.awt.Robot capture, PixelBox box) {
            var image = capture.createMultiResolutionScreenCapture(new java.awt.Rectangle(
                    (int) box.x(), (int) box.y(), box.width(), box.height()));
            return Raster.of((BufferedImage) image.getResolutionVariants().getLast());
        }

        private boolean protocolReady(Target target, String expected, int insertionEnd) throws Exception {
            var selected = documentTabs().getSelectionModel().getSelectedItem();
            if (selected == null || !selected.getText().equals(target.name())) return false;
            var node = editor();
            return node != null && node.isVisible() && !node.isDisabled()
                    && RecoveryBenchmarkProtocol.successor(editorText(node), expected, insertionEnd);
        }

        private long allocated() {
            return allocations.isThreadAllocatedMemorySupported() ? allocations.getTotalThreadAllocatedBytes() : -1;
        }

        private boolean focused() {
            return !focusLost && harness.stage().isFocused();
        }

        private void recordFocusDiagnostic() {
            if (focusDiagnostic != null || !focusGuard.stopped()) return;
            String windows = javafx.stage.Window.getWindows().stream().map(window ->
                    "ownStage=" + (window == harness.stage()) + ",type=" + window.getClass().getName()
                    + ",focused=" + window.isFocused() + ",showing=" + window.isShowing()
                    + ",ownerType=" + (window.getScene() == null || window.getScene().getFocusOwner() == null
                            ? "none" : window.getScene().getFocusOwner().getClass().getName()))
                    .collect(java.util.stream.Collectors.joining("\n"));
            focusDiagnostic = BenchmarkFocusDiagnostics.afterStop(focusGuard, windows);
        }

        private void armEditor() throws Exception {
            if (focusGuard.stopped()) throw new IllegalStateException("Focus already lost");
            // One initial acquisition after calibration, never a recovery after arming or dispatch.
            if (focusGuard.claimInitialSetup()) {
                Files.writeString(scratch.resolve("initial-focus-setup.txt"), "before="
                        + fx(() -> harness.stage().isFocused()) + "\n");
                foreground(harness.stage());
                Files.writeString(scratch.resolve("initial-focus-setup.txt"), "after="
                        + fx(() -> harness.stage().isFocused()) + "\n", java.nio.file.StandardOpenOption.APPEND);
            }
            fx(() -> {
                if (focusGuard.stopped()) throw new IllegalStateException("Focus already lost");
                editor().requestFocus(); // Initial setup only, before the protected typing window.
                return null;
            });
            await(() -> fx(() -> scene.getFocusOwner() == editor()));
            fx(() -> {
                focusGuard.arm(editor(), harness.stage().isFocused(), scene.getFocusOwner(), System.nanoTime());
                return null;
            });
        }

        /** Fixed-cadence observer cohort, separate from the historical adaptive watch loop. */
        void observer(BufferedWriter writer, int condition, String control, Integer repetition) throws Exception {
            if (condition < 0 || condition > 7 || !List.of("none", "freeze", "negative", "positive", "delay",
                    "omission", "stage-focus", "editor-focus").contains(control)) {
                throw new IllegalArgumentException("observer OUTPUT condition[0..7] control");
            }
            boolean editing = (condition & 1) != 0;
            boolean capturing = (condition & 2) != 0;
            boolean telemetry = (condition & 4) != 0;
            if (control.equals("none") && (repetition == null || repetition < -5 || repetition >= 30)) {
                throw new IllegalArgumentException("Matrix requires one explicit repetition [-5..29] per fresh session");
            }
            if (!control.equals("none") && repetition != null) {
                throw new IllegalArgumentException("Controls do not accept a matrix repetition");
            }
            Target first = local(name(Mode.EDIT, 100, false, frontend));
            Target second = local(name(Mode.EDIT, 100, true, frontend));
            preparePair(first, second);
            int[] offsets = editOffsets(first.expected(), 100);
            if (offsets.length != 100) throw new IllegalStateException("Expected 100 insertion offsets");
            Reference bank = Reference.editBank(calibrateEdits(first, offsets));
            saveBank(bank, 100);
            PixelBox roi = fx(() -> crop(editor(), offsets[0], offsets[0] + 1));
            Files.writeString(scratch.resolve("observer-freeze.txt"), "protocol=" + System.getProperty("studio.benchmark.protocol", "wrk0005-observer-v1") + "\ncondition=" + condition
                    + "\ncontrol=" + control + "\nroi=" + roi + "\nperiodNs=" + INTERVAL
                    + "\nattemptOffsetsNs=20000000,40000000,60000000\n");
            String expectedRoi = System.getProperty("studio.benchmark.expectedRoi", "");
            String expectedGeometry = System.getProperty("studio.benchmark.expectedGeometry", "");
            String geometry = fx(() -> {
                var stage = harness.stage();
                return stage.getX() + "," + stage.getY() + "," + stage.getWidth() + "," + stage.getHeight()
                        + "|" + stage.getOutputScaleX() + "," + stage.getOutputScaleY();
            });
            if (!expectedRoi.isEmpty() && !expectedRoi.equals(roi.toString())) throw new IllegalStateException("ROI drift");
            if (!expectedGeometry.isEmpty() && !expectedGeometry.equals(geometry)) throw new IllegalStateException("Display/stage drift");
            if (control.equals("freeze")) return;
            Path controlFrames = control.equals("none") ? null : Files.createDirectories(scratch.resolve("control-frames"));
            int firstRep = control.equals("none") ? repetition : 0;
            int lastRep = firstRep + 1;
            var all = new ArrayList<Sample>();
            var attempts = new ArrayList<String>();
            attempts.add("actionId\tattempt\tdeadline\tqueued\tinjectedStart\tinjectedEnd\tnativeStart\tnativeEnd\toutcome");
            var baselines = new ArrayList<String>();
            baselines.add("actionId\tstart\tend\tmatched");
            var audit = new ArrayList<String>();
            audit.add("actionId\tattempt\tdeadline\tqueued\tstart\tend\tpositiveDistance\tnegativeDistance\tcontrast\tmatched");
            String abort = "";
            try (var resources = telemetry ? new BenchmarkResourceProbe(scratch.resolve("resources.tsv")) : null) {
                for (int rep = firstRep; rep < lastRep; rep++) {
                    var group = new ArrayList<Sample>();
                    StringBuilder expected = new StringBuilder(first.expected());
                    int inserted = 0;
                    long origin = System.nanoTime() + INTERVAL;
                    try {
                        if (abort.isEmpty()) armEditor();
                        origin = System.nanoTime() + INTERVAL;
                        for (int index = 0; index < 100; index++) {
                            var sample = new Sample(editing ? Mode.EDIT : Mode.SELECT, frontend, 100, rep, index,
                                    rep < 0, origin + index * INTERVAL);
                            all.add(sample);
                            group.add(sample);
                            sample.target = first.name();
                            sample.offset = offsets[index] + inserted;
                            if (!abort.isEmpty() || focusGuard.stopped()) {
                                sample.outcome = "aborted_" + (abort.isEmpty() ? focusGuard.reason() : abort);
                                continue;
                            }
                            if (System.currentTimeMillis() >= STOP_EPOCH_MS) {
                                abort = "session_deadline";
                                sample.outcome = "aborted_" + abort;
                                continue;
                            }
                            sample.preparationStart = System.nanoTime();
                            if (editing) fx(() -> {
                                if (focusGuard.canDispatch(harness.stage().isFocused(), scene.getFocusOwner(), System.nanoTime())) {
                                    selectEditorRange(editor(), sample.offset, sample.offset);
                                }
                                return null;
                            });
                            PixelBox box = fx(() -> crop(editor(), sample.offset, sample.offset + 1));
                            sample.preparationEnd = System.nanoTime();
                            while (System.nanoTime() < sample.scheduled) LockSupport.parkNanos(sample.scheduled - System.nanoTime());
                            trace.active = sample;
                            sample.fxQueued = System.nanoTime();
                            fx(() -> {
                                if (!control.equals("none") && editing && !focusGuard.stopped()) {
                                    long before = System.nanoTime();
                                    var baseline = Raster.of(captureImage(box));
                                    long after = System.nanoTime();
                                    savedFrames.add(new SavedFrame(controlFrames.resolve("baseline-%03d.png".formatted(sample.input)), baseline));
                                    var classification = bank.classify(baseline);
                                    baselines.add(sample.actionId() + "\t" + before + "\t" + after + "\t" + classification.matches());
                                    if (!classification.matches()) {
                                        sample.negativeStart = before;
                                        sample.negativeEnd = after;
                                        sample.negativeFrame = baseline;
                                    }
                                }
                                sample.dispatchAttempt = System.nanoTime();
                                if (!focusGuard.canDispatch(harness.stage().isFocused(), scene.getFocusOwner(), sample.dispatchAttempt)) {
                                    sample.outcome = "focus_lost";
                                } else if (control.equals("omission") && sample.input % 20 == 10) {
                                    sample.outcome = "intentional_omission";
                                } else if (sample.dispatchAttempt > sample.scheduled + MAX_LATENESS) {
                                    sample.outcome = "missed_slot";
                                } else {
                                    sample.activation = sample.dispatchAttempt;
                                    if (editing) {
                                        sample.keyDispatch = System.nanoTime();
                                        robot.keyType(KeyCode.W);
                                        sample.keyTypeEnd = System.nanoTime();
                                    }
                                }
                                return null;
                            });
                            for (int attempt = 1; attempt <= (capturing ? 3 : 0); attempt++) {
                                long deadline = sample.scheduled + attempt * 20_000_000L;
                                while (System.nanoTime() < deadline) LockSupport.parkNanos(deadline - System.nanoTime());
                                long injectionBefore = 0, injectionAfter = 0;
                                if (control.equals("delay") && attempt == 1 && sample.input % 20 == 10) {
                                    if (Platform.isFxApplicationThread()) throw new IllegalStateException("Probe delay must not block FX");
                                    injectionBefore = System.nanoTime();
                                    long until = injectionBefore + 200_000_000L;
                                    while (System.nanoTime() < until) LockSupport.parkNanos(until - System.nanoTime());
                                    injectionAfter = System.nanoTime();
                                }
                                final long injectedStart = injectionBefore, injectedEnd = injectionAfter;
                                long queued = System.nanoTime();
                                int ordinal = attempt;
                                fx(() -> {
                                    if (!focusGuard.canDispatch(harness.stage().isFocused(), scene.getFocusOwner(), System.nanoTime())) {
                                        attempts.add(sample.actionId() + "\t" + ordinal + "\t" + deadline + "\t" + queued + "\t" + injectedStart + "\t" + injectedEnd + "\t0\t0\taborted_focus");
                                        return null;
                                    }
                                    long start = System.nanoTime();
                                    Image image;
                                    try {
                                        image = captureImage(box);
                                    } catch (RuntimeException | Error failure) {
                                        attempts.add(sample.actionId() + "\t" + ordinal + "\t" + deadline + "\t" + queued
                                                + "\t" + injectedStart + "\t" + injectedEnd + "\t" + start + "\t"
                                                + System.nanoTime() + "\tnative_error_" + failure.getClass().getSimpleName());
                                        sample.outcome = "capture_error";
                                        throw failure;
                                    }
                                    long end = System.nanoTime();
                                    int attemptRow = attempts.size();
                                    String attemptPrefix = sample.actionId() + "\t" + ordinal + "\t" + deadline + "\t" + queued
                                            + "\t" + injectedStart + "\t" + injectedEnd + "\t" + start + "\t" + end + "\t";
                                    attempts.add(attemptPrefix + "native_complete_unconverted");
                                    Raster frame = Raster.of(image);
                                    long converted = System.nanoTime();
                                    Classification classified = bank.classify(frame);
                                    long compared = System.nanoTime();
                                    if (controlFrames != null) savedFrames.add(new SavedFrame(controlFrames.resolve(
                                            "frame-%03d-%d.png".formatted(sample.input, ordinal)), frame));
                                    sample.attempts++;
                                    sample.robotNs += end - start;
                                    sample.pixelConversionNs += converted - end;
                                    observations.add(new CaptureObservation(sample, ordinal, box, 0, queued, start, end,
                                            converted - end, compared - converted, classified, null));
                                    attempts.set(attemptRow, attemptPrefix + "observed");
                                    if (sample.paint == 0) {
                                        if (classified.matches()) { sample.captureStart = start; sample.paint = end; sample.positiveFrame = frame; }
                                        else { sample.negativeStart = start; sample.negativeEnd = end; sample.negativeFrame = frame; }
                                    }
                                    return null;
                                });
                            }
                            if (!capturing) {
                                long observationEnd = sample.scheduled + 60_000_000L;
                                while (System.nanoTime() < observationEnd && !focusGuard.stopped()) {
                                    LockSupport.parkNanos(Math.min(1_000_000L, observationEnd - System.nanoTime()));
                                }
                            }
                            // Native key delivery is asynchronous. Keep ownership until acceptance or an explicit stop.
                            if (sample.keyDispatch != 0 && sample.accepted == 0) {
                                while (sample.accepted == 0 && System.nanoTime() - sample.keyDispatch < TIMEOUT
                                        && !focusGuard.stopped()) LockSupport.parkNanos(1_000_000L);
                                if (sample.accepted == 0 && !focusGuard.stopped()) {
                                    sample.outcome = "model_timeout";
                                    abort = "model_timeout";
                                }
                            }
                            // Qualification-only audit: never updates the fixed observer's paint/censoring.
                            if (controlFrames != null && sample.accepted != 0 && sample.paint == 0) {
                                int auditAttempt = 0;
                                while (System.nanoTime() - sample.keyDispatch < TIMEOUT && !focusGuard.stopped()) {
                                    long auditDeadline = System.nanoTime() + 20_000_000L;
                                    LockSupport.parkNanos(20_000_000L);
                                    long auditQueued = System.nanoTime();
                                    int ordinal = ++auditAttempt;
                                    boolean matched = fx(() -> {
                                        if (!focusGuard.canDispatch(harness.stage().isFocused(), scene.getFocusOwner(), System.nanoTime())) return true;
                                        long before = System.nanoTime();
                                        Image image = captureImage(box);
                                        long after = System.nanoTime();
                                        Raster frame = Raster.of(image);
                                        Classification result = bank.classify(frame);
                                        savedFrames.add(new SavedFrame(controlFrames.resolve(
                                                "audit-%03d-%d.png".formatted(sample.input, ordinal)), frame));
                                        audit.add(sample.actionId() + "\t" + ordinal + "\t" + auditDeadline + "\t" + auditQueued + "\t" + before + "\t" + after
                                                + "\t" + result.positiveDistance() + "\t" + result.negativeDistance()
                                                + "\t" + result.contrast() + "\t" + result.matches());
                                        return result.matches();
                                    });
                                    if (matched) break;
                                }
                            }
                            if (sample.accepted != 0) { expected.insert(sample.offset, 'w'); inserted++; }
                            if (sample.outcome.equals("pending")) sample.outcome = !capturing ? "capture_disabled" : editing
                                    ? sample.paint == 0 ? "visual_censored" : "ok"
                                    : sample.paint == 0 ? "stable_negative" : "unexpected_positive";
                            sample.finished = System.nanoTime();
                            trace.active = null;
                            if (index == 10 && control.endsWith("focus")) fx(() -> {
                                if (control.equals("stage-focus")) harness.stage().setIconified(true);
                                else files.requestFocus();
                                return null;
                            });
                        }
                    } catch (Exception | Error failure) {
                        abort = "harness_error";
                        if (!group.isEmpty() && group.getLast().outcome.equals("pending")) {
                            group.getLast().outcome = "harness_error";
                        }
                        Files.writeString(scratch.resolve("failure.txt"), failure.toString());
                        for (int index = group.size(); index < 100; index++) {
                            var missing = new Sample(editing ? Mode.EDIT : Mode.SELECT, frontend, 100, rep, index,
                                    rep < 0, origin + index * INTERVAL);
                            missing.outcome = "aborted_harness_error";
                            group.add(missing);
                            all.add(missing);
                        }
                    } finally {
                        trace.active = null;
                        focusGuard.disarm();
                        waitForAck(group);
                        if (focusGuard.stopped()) abort = focusGuard.reason();
                        if (abort.isEmpty()) {
                            try {
                                if (!verifyEditsAndReset(first, expected.toString())) {
                                    abort = "text_mismatch";
                                    group.forEach(s -> s.correctness = "cumulative_text_mismatch");
                                }
                            } catch (Exception | Error failure) {
                                abort = "verification_error";
                                group.forEach(s -> s.correctness = "verification_error");
                                Files.writeString(scratch.resolve("failure.txt"), failure.toString());
                            }
                        }
                        // Preserve all planned attempts, including slots never reached after an error.
                        var recordedAttempts = new java.util.HashSet<String>();
                        for (String row : attempts.subList(1, attempts.size())) {
                            String[] fields = row.split("\t", 3);
                            recordedAttempts.add(fields[0] + "\t" + fields[1]);
                        }
                        for (Sample sample : group) {
                            for (int ordinal = 1; ordinal <= (capturing ? 3 : 0); ordinal++) {
                                String id = sample.actionId() + "\t" + ordinal;
                                if (!recordedAttempts.contains(id)) attempts.add(id + "\t"
                                        + (sample.scheduled + ordinal * 20_000_000L)
                                        + "\t0\t0\t0\t0\t0\tunattempted_" + sample.outcome);
                            }
                            sample.write(writer, -1);
                        }
                        writer.flush();
                        flushObservations(group);
                        flushPublications();
                    }
                }
            } finally {
                Files.write(scratch.resolve("positive-audit.tsv"), audit);
                Files.write(scratch.resolve("control-baseline.tsv"), baselines);
                Files.write(scratch.resolve("attempt-schedule.tsv"), attempts);
                Files.writeString(scratch.resolve("abort.txt"), "reason=" + abort + "\natNs=" + focusGuard.stoppedAt()
                        + "\nplanned=" + (lastRep - firstRep) * 100 + "\nrows=" + all.size() + "\n");
            }
            if (!abort.isEmpty()) throw new IllegalStateException("Observer stopped: " + abort);
            verifySourceDigests();
        }

        void warm(BufferedWriter writer, WarmRun warm) throws Exception {
            for (int kib : SIZES) {
                var first = local(name(Mode.EDIT, kib, false, frontend));
                var second = local(name(Mode.EDIT, kib, true, frontend));
                preparePair(first, second);
                for (Mode mode : (warm == WarmRun.QUALIFY || warm == WarmRun.FOCUSCHECK) ? List.of(Mode.EDIT) : List.of(Mode.REOPEN, Mode.SELECT, Mode.EDIT)) {
                    if (!fx(() -> contains(first))) unmeasuredOpen(first);
                    measure(writer, kib, mode, first, second, warm);
                }
                if (kib != SIZES[SIZES.length - 1] || frontend.equals(FIXTURE)) {
                    fx(() -> {
                        closeTarget(first);
                        closeTarget(second);
                        return null;
                    });
                }
                if (frontend.equals(FIXTURE) && warm != WarmRun.QUALIFY && warm != WarmRun.FOCUSCHECK) {
                    var sdk = sdk(kib);
                    preparePair(sdk, second);
                    measure(writer, kib, Mode.SDK, sdk, second, warm);
                    if (kib != SIZES[SIZES.length - 1]) {
                        fx(() -> {
                            closeTarget(sdk);
                            closeTarget(second);
                            return null;
                        });
                    } else if (!fx(() -> contains(sdk))) {
                        unmeasuredOpen(sdk);
                    }
                }
            }
            verifySourceDigests();
            if (warm == WarmRun.QUALIFY || warm == WarmRun.FOCUSCHECK) return;
            finishWarmIntegrity();
        }

        void cell(BufferedWriter writer, int kib, Mode mode) throws Exception {
            Target first = mode == Mode.SDK ? sdk(kib) : local(name(Mode.EDIT, kib, false, frontend));
            Target second = local(name(Mode.EDIT, kib, true, frontend));
            preparePair(first, second);
            measure(writer, kib, mode, first, second,
                    mode == Mode.REOPEN && Boolean.getBoolean("studio.benchmark.cell.quickReopen")
                            ? WarmRun.REOPEN_SAMPLE : WarmRun.WARM);
            verifySourceDigests();
            fx(() -> {
                if (cachedEditors.size() > documentTabs().getTabs().size()) throw new IllegalStateException("Closed editor retained by harness");
                Files.writeString(scratch.resolve("editor-cache-state.tsv"), "cached\topenTabs\n" + cachedEditors.size()
                        + "\t" + documentTabs().getTabs().size() + "\n");
                return null;
            });
            finishWarmIntegrity();
        }

        private void finishWarmIntegrity() throws Exception {
            await(() -> {
                var durable = trace.durable;
                return durable != null && durable.layout().tabs().size() == TOTAL_DOCUMENTS
                        && dirtyImports.keySet().stream().allMatch(path -> {
                            var revision = trace.editors.get(path).snapshot();
                            return durable.layout().tabs().stream().anyMatch(tab -> tab.id().equals(revision.id())
                                    && tab.revision() == revision.revision());
                        });
            });
            acknowledgedCheckpoint = Files.readAllBytes(checkpointPath());
            Files.write(scratch.resolve("acknowledged-checkpoint.bin"), acknowledgedCheckpoint);
        }

        private void verifySourceDigests() throws Exception {
            Path corpusRoot = output.resolve("corpus").resolve(frontend).resolve("src");
            Path sessionRoot = project.rootPath().resolve("src");
            try (var sources = Files.list(corpusRoot)) {
                for (Path source : sources.toList()) {
                    if (Files.mismatch(source, sessionRoot.resolve(source.getFileName())) != -1) {
                        throw new IllegalStateException("Benchmark wrote to source " + source.getFileName());
                    }
                }
            }
        }

        private Path checkpointPath() {
            return project.rootPath().resolve(".studio/document-recovery-v1.bin");
        }

        private void verifyRecoveryReadback() throws Exception {
            Files.write(checkpointPath(), acknowledgedCheckpoint);
            try (var owner = sessions.openForPlay(project)) {
                var startup = owner.documents().orElseThrow().recovery().orElseThrow().restore();
                if (startup.layout() == null || startup.layout().tabs().size() != TOTAL_DOCUMENTS) {
                    throw new IllegalStateException("Recovery restart did not retain all 30 tabs");
                }
                var restored = new LinkedHashMap<String, String>();
                startup.editors().values().forEach(editor -> {
                    var revision = editor.snapshot();
                    if (revision.dirty()) restored.put(revision.path(), revision.text());
                });
                if (!restored.equals(dirtyImports)) {
                    throw new IllegalStateException("Recovery restart did not retain both exact private imports. Expected "
                            + dirtyImports.keySet() + ", observed " + restored.keySet());
                }
                Files.writeString(scratch.resolve("recovery-readback.txt"), "tabs=30\ndirtyImports=2\nresult=exact\n");
            }
        }

        private void preparePair(Target first, Target second) throws Exception {
            unmeasuredOpen(second);
            unmeasuredOpen(first);
            fx(() -> {
                int count = documentTabs().getTabs().size();
                if (count != TOTAL_DOCUMENTS) throw new IllegalStateException("Unexpected tabs: " + count);
                return null;
            });
        }

        private void measure(BufferedWriter writer, int kib, Mode mode, Target first, Target second, WarmRun warm)
                throws Exception {
            int warmups = warm.warmups;
            int repetitions = warm.repetitions;
            int actions = mode == Mode.EDIT ? warm.edits : warm.otherActions;
            if (focusLost) throw new IllegalStateException("Benchmark stopped after focus loss");
            foreground(harness.stage());
            Reference firstRef = null;
            Reference secondRef = null;
            Reference[] edits = null;
            int[] offsets = editOffsets(first.expected(), actions);
            if (mode == Mode.EDIT) {
                edits = calibrateEdits(first, offsets);
            } else {
                Raster firstImage = calibration(first);
                Raster secondImage = calibration(second);
                firstImage.save(output.resolve("reference-" + label + "-" + frontend + "-" + mode + "-" + kib + "-a.png"));
                secondImage.save(output.resolve("reference-" + label + "-" + frontend + "-" + mode + "-" + kib + "-b.png"));
                firstRef = new Reference(firstImage, secondImage);
                secondRef = new Reference(secondImage, firstImage);
                writeCalibrationGeometry(mode, kib);
                if (mode != Mode.SELECT) selectDocumentLeaf(first.tree(), first.name());
            }

            Reference editBank = edits == null ? null : Reference.editBank(edits);
            if (editBank != null) saveBank(editBank, kib);
            var gc = ManagementFactory.getGarbageCollectorMXBeans();
            for (int rep = -warmups; rep < repetitions; rep++) {
                // Two paired diagnostic sequences; the second omits input 1 deliberately.
                Reference[] real = warm == WarmRun.QUALIFY
                        ? calibratePrefixes(first, offsets, rep == 1 ? 1 : -1, rep, edits) : null;
                var group = new ArrayList<Sample>(actions);
                long gcCount = gc.stream().mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionCount).filter(n -> n >= 0).sum();
                long gcMs = gc.stream().mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionTime).filter(n -> n >= 0).sum();
                long before = allocated();
                StringBuilder expected = new StringBuilder(first.expected());
                if (mode == Mode.EDIT) armEditor();
                long scheduled = System.nanoTime() + INTERVAL;
                int inserted = 0;
                for (int index = 0; index < actions; index++) {
                    long slot = mode == Mode.EDIT ? scheduled + index * INTERVAL : System.nanoTime();
                    var sample = new Sample(mode, frontend, kib, rep, index, rep < 0 || warm == WarmRun.QUALIFY, slot);
                    group.add(sample);
                    sample.preparationStart = System.nanoTime();
                    if (warm == WarmRun.QUALIFY && rep == 1 && index == 1) {
                        sample.target = first.name();
                        sample.offset = offsets[index] + inserted;
                        sample.outcome = "controlled_omission";
                        sample.preparationEnd = sample.finished = System.nanoTime();
                        continue;
                    }
                    if (mode == Mode.EDIT) {
                        int offset = offsets[index] + inserted;
                        sample.target = first.name();
                        sample.offset = offset;
                        if (real != null) {
                            sample.diagnostic = diagnosticDirectory(kib, rep, index);
                            sample.idealReference = edits[index];
                            sample.realReference = real[index];
                        }
                        expected.insert(offset, 'w');
                        fx(() -> {
                            if (!focused()) return null;
                            var editor = editor();
                            selectEditorRange(editor, offset, offset);
                            return null;
                        });
                        sample.preparationEnd = System.nanoTime();
                        watch(sample, first, expected.toString(), offset, offset + 1, editBank, () -> {
                            sample.keyDispatch = System.nanoTime();
                            robot.keyType(KeyCode.W);
                            sample.keyTypeEnd = System.nanoTime();
                        });
                        if (sample.accepted != 0) inserted++;
                        else expected.deleteCharAt(offset);
                        if (warm == WarmRun.FOCUSCHECK && index == 0) {
                            fx(() -> { harness.stage().setIconified(true); return null; });
                            await(() -> focusLost);
                        }
                        if (sample.diagnostic != null) {
                            Files.writeString(sample.diagnostic.resolve("actual.txt"), fx(() -> editorText(editor())));
                        }
                    } else {
                        Target target = mode == Mode.SELECT && index % 2 == 1 ? second : first;
                        Reference reference = target == second ? secondRef : firstRef;
                        sample.target = target.name();
                        if (mode != Mode.SELECT) {
                            fx(() -> { select(second); closeTarget(first); return null; });
                            if (fx(() -> contains(first))) {
                                sample.outcome = "close_failed";
                                continue;
                            }
                        } else if (index == 0) {
                            fx(() -> { select(second); return null; });
                        }
                        sample.preparationEnd = System.nanoTime();
                        watch(sample, target, target.expected(), 3, 25, reference, () -> {
                            if (mode == Mode.SELECT) select(target);
                            else enterSource(target.tree());
                        });
                    }
                    if (sample.outcome.equals("focus_lost") || sample.outcome.equals("session_deadline")) break;
                    if (!sample.outcome.equals("ok")) {
                        System.err.printf("%s %s %d KiB rep %d input %d: %s (%d captures)%n", frontend, mode, kib,
                                rep, index, sample.outcome, sample.attempts);
                    }
                }
                if (mode == Mode.EDIT && !focusGuard.stopped()) {
                    waitForAck(group);
                    if (!verifyEditsAndReset(first, expected.toString())) {
                        group.forEach(sample -> sample.correctness = "cumulative_text_mismatch");
                    }
                }
                focusGuard.disarm();
                if (focusGuard.stopped()) {
                    for (int index = group.size(); index < actions; index++) {
                        var missing = new Sample(mode, frontend, kib, rep, index, rep < 0, scheduled + index * INTERVAL);
                        missing.outcome = "aborted_" + focusGuard.reason();
                        group.add(missing);
                    }
                    Files.writeString(scratch.resolve("abort.txt"), "reason=" + focusGuard.reason()
                            + "\natNs=" + focusGuard.stoppedAt() + "\nplanned=" + actions + "\n");
                }
                long allocation = before < 0 ? -1 : allocated() - before;
                for (Sample sample : group) sample.write(writer, allocation);
                writer.flush();
                long gcCountDelta = gc.stream().mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionCount).filter(n -> n >= 0).sum() - gcCount;
                long gcMsDelta = gc.stream().mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionTime).filter(n -> n >= 0).sum() - gcMs;
                Path repetitionLog = scratch.resolve("repetitions.tsv");
                if (!Files.exists(repetitionLog)) Files.writeString(repetitionLog,
                        "mode\tkib\trepetition\tplannedActions\tobservedActions\tprocessAllocatedBytes\tgcCountDelta\tgcCollectorMillisDelta\n");
                Files.writeString(repetitionLog, mode + "\t" + kib + "\t" + rep + "\t" + actions
                        + "\t" + group.size() + "\t" + allocation + "\t" + gcCountDelta + "\t" + gcMsDelta + "\n",
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                flushObservations(group);
                writer.flush();
                flushPublications();
                if (group.stream().anyMatch(sample -> sample.outcome.equals("session_deadline"))) {
                    throw new IllegalStateException("Benchmark session time window ended");
                }
                if (focusGuard.stopped() || group.stream().anyMatch(sample -> sample.outcome.equals("focus_lost"))) {
                    throw new IllegalStateException("Benchmark requires exclusive foreground Stage focus");
                }
                System.out.printf("%s %s %d KiB rep %d: %d/%d frames%n", frontend, mode, kib, rep,
                        group.stream().filter(sample -> sample.paint != 0).count(), actions);
            }
        }

        /** Absolute slots never depend on ACK; an incomplete sequence fails without replay. */
        void protocol(BufferedWriter writer, RecoveryBenchmarkProtocol.Cell cell, boolean warmup) throws Exception {
            Target[] targets = new Target[cell.documents()];
            Reference[] banks = new Reference[cell.documents()];
            StringBuilder[] expected = new StringBuilder[cell.documents()];
            int[] initialRevisions = new int[cell.documents()];
            for (int d = 0; d < targets.length; d++) {
                Target target = local("protocol-" + d + extension(frontend));
                targets[d] = target;
                expected[d] = new StringBuilder(cell.initial());
                unmeasuredOpen(target);
                int document = d;
                var actions = cell.actions().stream().filter(a -> a.document() == document).toList();
                int[] baseOffsets = new int[actions.size()];
                for (int i = 0; i < baseOffsets.length; i++) baseOffsets[i] = actions.get(i).offset() - i;
                banks[d] = Reference.editBank(calibrateEdits(target, baseOffsets));
                initialRevisions[d] = trace.editors.get("src/" + target.name()).snapshot().revision();
            }
            // Exercise the native event path before the fixed-cadence load; keep every setup result.
            for (int setupDocument = 0; setupDocument < targets.length; setupDocument++) {
            var setup = new ArrayList<Sample>();
            Target setupTarget = targets[setupDocument];
            Reference setupBank = banks[setupDocument];
            var setupText = new StringBuilder(cell.initial());
            for (int i = 0; i < 10; i++) {
                int offset = 3 + i;
                setupText.insert(offset, 'w');
                String text = setupText.toString();
                var sample = new Sample(Mode.EDIT, frontend, cell.kib(), -1, setupDocument * 10 + i, true, System.nanoTime() + INTERVAL);
                sample.target = setupTarget.name();
                sample.offset = offset;
                setup.add(sample);
                fx(() -> { select(setupTarget); editor().requestFocus(); selectEditorRange(editor(), offset, offset); return null; });
                watch(sample, setupTarget, text, offset, offset + 1, setupBank, () -> {
                    sample.keyDispatch = System.nanoTime(); robot.keyType(KeyCode.W); sample.keyTypeEnd = System.nanoTime();
                });
                if (sample.accepted == 0) break;
            }
            waitForAck(setup);
            for (Sample sample : setup) sample.write(writer, -1);
            writer.flush();
            flushObservations(setup);
            if (!verifyEditsAndReset(setupTarget, setupText.toString())
                    || setup.size() != 10 || setup.stream().anyMatch(a -> !a.outcome.equals("ok") || a.ack == 0))
                throw new IllegalStateException("Native setup failed; retained in protocol.csv");
            }
            fx(() -> { select(targets[0]); return null; });
            if (Boolean.getBoolean("studio.benchmark.protocol.probeOnly")) {
                protocolProbe(writer, targets[0], cell);
                return;
            }
            for (int d = 0; d < targets.length; d++)
                initialRevisions[d] = trace.editors.get("src/" + targets[d].name()).snapshot().revision();
            var bindings = new ArrayList<Map<String, Object>>();
            for (int d = 0; d < targets.length; d++) {
                var snapshot = trace.editors.get("src/" + targets[d].name()).snapshot();
                bindings.add(Map.of("protocolDocument", d, "documentId", snapshot.id(), "path", snapshot.path(),
                        "initialRevision", initialRevisions[d], "initialSha256", RecoveryBenchmarkProtocol.hash(snapshot.text())));
            }
            new ObjectMapper().writeValue(scratch.resolve("protocol-bindings.json").toFile(), bindings);
            Thread.sleep(1000);
            flushPublications();
            var executionActions = cell.actions();
            if (trace.controls != null) {
                await(() -> fx(this::recoveryQuiescent));
                var baseDocuments = trace.editors.values().stream().map(ProjectDocuments.Editor::snapshot).toList();
                var checkpoint = trace.durable;
                trace.controls.arm(baseDocuments, trace.durableGeneration, checkpoint.layout(), project.rootPath());
                int nextDocument = targets.length > 1 ? 1 : 0;
                var firstText = new StringBuilder(cell.initial()).insert(3, 'w').toString();
                var secondText = nextDocument == 0 ? new StringBuilder(firstText).insert(4, 'w').toString()
                        : new StringBuilder(cell.initial()).insert(3, 'w').toString();
                executionActions = List.of(new RecoveryBenchmarkProtocol.Action(0, 0, 0, 1, 3, "w", RecoveryBenchmarkProtocol.hash(firstText)),
                        new RecoveryBenchmarkProtocol.Action(1, 0, nextDocument, nextDocument == 0 ? 2 : 1,
                                nextDocument == 0 ? 4 : 3, "w", RecoveryBenchmarkProtocol.hash(secondText)));
                new ObjectMapper().writeValue(scratch.resolve("controlled-actions.json").toFile(),
                        Map.of("rule", "second input scheduled firstCheckpointCaptureStart+50000000ns", "actions", executionActions));
            }
            var group = new ArrayList<Sample>();
            var visuals = new ProtocolVisuals();
            var actionRevisions = new ArrayList<Map<String, Object>>();
            int[] lastAcceptedRevision = initialRevisions.clone();
            long before = allocated();
            long cpuBefore = ProcessHandle.current().info().totalCpuDuration().map(java.time.Duration::toNanos).orElse(-1L);
            long origin = System.nanoTime() + INTERVAL;
            try {
                for (var action : executionActions) {
                    int d = action.document();
                    Target target = targets[d];
                    long due = origin + action.dueNs();
                    if (trace.controls != null && action.index() == 1) {
                        long timeout = System.nanoTime() + TIMEOUT;
                        while (trace.controls.firstCaptureNs == 0 && System.nanoTime() < timeout) LockSupport.parkNanos(100_000L);
                        if (trace.controls.firstCaptureNs == 0) throw new IllegalStateException("No first capture for overlap input");
                        due = trace.controls.firstCaptureNs + 50_000_000L;
                    }
                    var sample = new Sample(Mode.EDIT, frontend, cell.kib(), 0, action.index(), warmup, due);
                    if (trace.controls != null) sample.controlledExpectedSha256 = action.hash();
                    sample.target = target.name();
                    sample.offset = action.offset();
                    group.add(sample);
                    // Keep the current document visible until the next input slot.
                    long preparationWait = sample.scheduled - System.nanoTime();
                    if (preparationWait > 0) LockSupport.parkNanos(preparationWait);
                    String planned = new StringBuilder(expected[d]).insert(action.offset(), action.insert()).toString();
                    trace.active = sample;
                    sample.fxQueued = System.nanoTime();
                    fx(() -> {
                        sample.preparationStart = System.nanoTime();
                        if (documentTabs().getSelectionModel().getSelectedItem() != tab(target)) select(target);
                        var node = editor();
                        node.requestFocus();
                        if ((int) editorCall(node, "getCaretPosition") != action.offset()
                                || (int) editorCall(node, "getAnchor") != action.offset())
                            selectEditorRange(node, action.offset(), action.offset());
                        sample.preparationEnd = System.nanoTime();
                        sample.dispatchAttempt = System.nanoTime();
                        if (System.currentTimeMillis() >= STOP_EPOCH_MS) { sample.outcome = "session_deadline"; return null; }
                        if (!focused()) { sample.outcome = "focus_lost"; return null; }
                        if (sample.dispatchAttempt > sample.scheduled + MAX_LATENESS) { sample.outcome = "missed_slot"; return null; }
                        sample.activation = sample.dispatchAttempt;
                        visuals.pending.add(new ProtocolFrame(sample, target, planned, action.offset() + 1,
                                visuals.awt ? protocolAwtBanks.get(target.name()) : banks[d]));
                        sample.keyDispatch = System.nanoTime();
                        robot.keyType(KeyCode.W);
                        sample.keyTypeEnd = System.nanoTime();
                        Platform.requestNextPulse();
                        return null;
                    });
                    long acceptDeadline = System.nanoTime() + TIMEOUT;
                    while (sample.accepted == 0 && sample.outcome.equals("pending") && System.nanoTime() < acceptDeadline)
                        LockSupport.parkNanos(100_000);
                    if (sample.accepted != 0) {
                        expected[d] = new StringBuilder(planned);
                        String actual = sample.acceptedText;
                        actionRevisions.add(Map.of("index", action.index(), "protocolDocument", d,
                                "documentOrdinal", action.revision(), "documentId", sample.document,
                                "actualRevision", sample.revision, "actualSha256", RecoveryBenchmarkProtocol.hash(actual)));
                        if (sample.revision <= lastAcceptedRevision[d]
                                || !RecoveryBenchmarkProtocol.hash(actual).equals(action.hash())) {
                            sample.correctness = "protocol_oracle_mismatch";
                            break;
                        }
                        lastAcceptedRevision[d] = sample.revision;
                    } else {
                        sample.correctness = "protocol_sequence_incomplete";
                        break;
                    }
                    if (!List.of("ok", "pending").contains(sample.outcome)) break;
                }
                visuals.awaitResults();
                waitForAck(group);
                Thread.sleep(2000);
                for (int d = 0; d < targets.length; d++) {
                    String actual = trace.editors.get("src/" + targets[d].name()).snapshot().text();
                    if (!actual.equals(expected[d].toString())) throw new IllegalStateException("Final protocol text differs");
                    Files.writeString(scratch.resolve("protocol-final-" + d + ".txt"), actual);
                }
            } finally {
                waitForAck(group);
                long end = System.nanoTime();
                long allocation = before < 0 ? -1 : allocated() - before;
                long cpuAfter = ProcessHandle.current().info().totalCpuDuration().map(java.time.Duration::toNanos).orElse(-1L);
                visuals.close();
                if (trace.controls != null) trace.controls.disarm();
                trace.active = null;
                new ObjectMapper().writeValue(scratch.resolve("protocol-action-revisions.json").toFile(), actionRevisions);
                int attempted = group.size();
                for (int index = attempted; index < executionActions.size(); index++) {
                    var a = executionActions.get(index);
                    var skipped = new Sample(Mode.EDIT, frontend, cell.kib(), 0, index, warmup, origin + a.dueNs());
                    skipped.target = targets[a.document()].name();
                    skipped.offset = a.offset();
                    skipped.outcome = "not_attempted_after_failure";
                    skipped.correctness = "protocol_sequence_incomplete";
                    group.add(skipped);
                }
                for (Sample sample : group) sample.write(writer, -1);
                writer.flush();
                Files.writeString(scratch.resolve("protocol-cost.tsv"),
                        "originNs\tendNs\tplanned\tattempted\taccepted\tprocessCpuNs\tprocessAllocatedBytes\twarmup\n"
                        + origin + "\t" + end + "\t" + executionActions.size() + "\t" + attempted + "\t"
                        + group.stream().filter(a -> a.accepted != 0).count() + "\t"
                        + (cpuBefore < 0 || cpuAfter < 0 ? -1 : cpuAfter - cpuBefore) + "\t" + allocation + "\t" + warmup + "\n");
                flushObservations(group);
                flushPublications();
            }
            if (group.size() != executionActions.size() || group.stream().anyMatch(a -> !a.outcome.equals("ok")
                    || !a.correctness.equals("ok") || a.ack == 0))
                throw new IllegalStateException("Protocol cell failed; raw attempts retained");
        }

        private Path diagnosticDirectory(int kib, int repetition, int index) throws IOException {
            return Files.createDirectories(scratch.resolve("control-" + kib + "-" + repetition).resolve("action-" + index));
        }

        /** Capture each actual prefix, rather than assuming that every planned input was accepted. */
        private Reference[] calibratePrefixes(Target target, int[] offsets, int omitted, int repetition,
                Reference[] ideal) throws Exception {
            Node node = fx(this::editor);
            var preview = new StringBuilder(target.expected());
            var references = new Reference[offsets.length];
            int inserted = 0;
            // Use the named cell size: normalization can remove BOM/CR bytes.
            int kib = target.name().contains("-100.") ? 100 : 10;
            for (int i = 0; i < offsets.length; i++) {
                Path action = diagnosticDirectory(kib, repetition, i);
                ideal[i].expected().save(action.resolve("ideal-after.png"));
                ideal[i].other().save(action.resolve("ideal-before.png"));
                if (i == omitted) continue;
                int offset = offsets[i] + inserted++;
                Raster[] before = new Raster[1], after = new Raster[1];
                readGlyphs(node, new int[]{offset}, before);
                preview.insert(offset, 'w');
                String text = preview.toString();
                fx(() -> {
                    replaceEditorText(node, 0, editorText(node).length(), text);
                    selectEditorRange(node, 0, 0);
                    return null;
                });
                readGlyphs(node, new int[]{offset}, after);
                references[i] = new Reference(after[0], before[0]);
                before[0].save(action.resolve("real-before.png"));
                after[0].save(action.resolve("real-after.png"));
                Files.writeString(action.resolve("expected.txt"), text);
                Files.writeString(action.resolve("reference.tsv"), "offset\troi\tcontrast\tidealRealDifference\n"
                        + offset + "\t" + fx(() -> crop(node, offset, offset + 1)) + "\t"
                        + after[0].difference(before[0]) + "\t" + after[0].difference(ideal[i].expected()) + "\n");
            }
            if (!verifyEditsAndReset(target, preview.toString())) {
                throw new IllegalStateException("Diagnostic calibration text mismatch");
            }
            Thread.sleep(110);
            return references;
        }

        private void writeCalibrationGeometry(Mode mode, int kib) throws Exception {
            PixelBox roi = fx(() -> crop(editor(), 3, 25));
            Files.writeString(scratch.resolve("calibration.tsv"), mode + "\t" + kib + "\t" + roi + "\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            if (mode == Mode.REOPEN && kib == SIZES[0]) {
                saveStageCapture(scratch.resolve("window-reference.png"));
            }
        }

        private void saveStageCapture(Path path) throws Exception {
            var image = fx(() -> {
                var stage = harness.stage();
                return Raster.of(robot.getScreenCapture(null, stage.getX(), stage.getY(),
                        stage.getWidth(), stage.getHeight(), false));
            });
            image.save(path);
        }

        private void saveBank(Reference bank, int kib) throws IOException {
            Path directory = Files.createDirectories(scratch.resolve("edit-bank-" + kib));
            for (int i = 0; i < bank.positives().size(); i++) bank.positives().get(i).save(directory.resolve("positive-" + i + ".png"));
            for (int i = 0; i < bank.negatives().size(); i++) bank.negatives().get(i).save(directory.resolve("negative-" + i + ".png"));
            Files.writeString(directory.resolve("bank.tsv"), "positives\tnegatives\tminimumContrast\n"
                    + bank.positives().size() + "\t" + bank.negatives().size() + "\t" + bank.contrast() + "\n");
        }

        private void flushObservations(List<Sample> samples) throws IOException {
            Path path = scratch.resolve("captures.tsv");
            boolean header = !Files.exists(path);
            try (var writer = Files.newBufferedWriter(path, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)) {
                if (header) writer.write("actionId\tattempt\troi\tpulse\tqueued\tstart\tend\tconversionNs\tcomparisonNs\tpositiveDistance\tnegativeDistance\tcontrast\tmatched\n");
                CaptureObservation row;
                while ((row = observations.poll()) != null) {
                    var match = row.classification();
                    if (row.diagnosticFrame() != null) {
                        Sample sample = row.sample();
                        Files.writeString(sample.diagnostic.resolve("captures.tsv"), row.start() + "\t" + row.end()
                                + "\t" + row.roi() + "\t" + match.matches() + "\t"
                                + sample.idealReference.matches(row.diagnosticFrame()) + "\t"
                                + sample.realReference.matches(row.diagnosticFrame()) + "\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                    }
                    writer.write(row.sample().actionId() + "\t" + row.attempt() + "\t" + row.roi() + "\t" + row.pulse() + "\t" + row.queued() + "\t" + row.start() + "\t" + row.end()
                            + "\t" + row.conversionNs() + "\t" + row.comparisonNs() + "\t" + match.positiveDistance() + "\t"
                            + match.negativeDistance() + "\t" + match.contrast() + "\t" + match.matches() + "\n");
                }
            }
            SavedFrame frame;
            while ((frame = savedFrames.poll()) != null) frame.raster().save(frame.path());
            var tails = samples.stream().filter(s -> s.paint != 0)
                    .sorted(Comparator.comparingLong((Sample s) -> s.paint - (s.mode == Mode.EDIT ? s.keyDispatch : s.activation)).reversed())
                    .limit(3).toList();
            for (Sample sample : tails) {
                String prefix = sample.actionId().replace(':', '-') + "-";
                if (sample.positiveFrame != null) sample.positiveFrame.save(scratch.resolve(prefix + "positive.png"));
                if (sample.negativeFrame != null) sample.negativeFrame.save(scratch.resolve(prefix + "negative.png"));
            }
        }

        private void flushPublications() throws IOException {
            Path path = scratch.resolve("publications.tsv");
            boolean header = !Files.exists(path);
            Path coverage = scratch.resolve("checkpoint-revisions.tsv");
            boolean coverageHeader = !Files.exists(coverage);
            try (var writer = Files.newBufferedWriter(path, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                 var covered = Files.newBufferedWriter(coverage, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)) {
                if (header) writer.write("captureGeneration\tcapture\tpublishStart\tend\tstate\tgeneration\tdurableGeneration\tcaptureStart\n");
                if (coverageHeader) covered.write("captureGeneration\tdocument\trevision\n");
                Publication row;
                while ((row = trace.publications.poll()) != null) {
                    var c = row.checkpoint();
                    writer.write(row.generation() + "\t" + c.captured() + "\t" + row.start() + "\t" + row.end() + "\t" + row.status().state()
                            + "\t" + row.status().generation() + "\t" + row.status().durableGeneration() + "\t" + c.captureStart() + "\n");
                    for (var tab : c.layout().tabs()) covered.write(row.generation() + "\t" + tab.id() + "\t" + tab.revision() + "\n");
                }
            }
            Path focus = scratch.resolve("focus-events.tsv");
            if (!Files.exists(focus)) Files.writeString(focus, "time\tfocused\ticonified\tshowing\tactionId\n");
            String event;
            while ((event = focusEvents.poll()) != null) Files.writeString(focus, event + "\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            Map<String, Object> windowEvent;
            while ((windowEvent = focusWindows.poll()) != null) Files.writeString(scratch.resolve("focus-windows.jsonl"),
                    new ObjectMapper().writeValueAsString(windowEvent) + "\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }

        private Reference[] calibrateEdits(Target target, int[] offsets) throws Exception {
            fx(() -> { select(target); return null; });
            Raster[] unedited = new Raster[offsets.length];
            Raster[] edited = new Raster[offsets.length];
            boolean verifyAwt = System.getProperty("studio.benchmark.protocol.capture", "fx").equals("awt");
            Raster[] awtBefore = verifyAwt ? new Raster[offsets.length] : null;
            Raster[] awtAfter = verifyAwt ? new Raster[offsets.length] : null;
            var preview = new StringBuilder(target.expected());
            int[] changedOffsets = new int[offsets.length];
            for (int index = 0; index < offsets.length; index++) {
                changedOffsets[index] = offsets[index] + index;
                preview.insert(changedOffsets[index], 'w');
            }
            Node node = fx(this::editor);
            readGlyphs(node, offsets, unedited);
            if (verifyAwt) readAwtGlyphs(node, offsets, awtBefore);
            fx(() -> {
                replaceEditorText(node, 0, target.expected().length(), preview.toString());
                selectEditorRange(node, 0, 0);
                return null;
            });
            readGlyphs(node, changedOffsets, edited);
            if (verifyAwt) readAwtGlyphs(node, changedOffsets, awtAfter);
            fx(() -> {
                replaceEditorText(node, 0, preview.length(), target.expected());
                selectEditorRange(node, 0, 0);
                return null;
            });
            var references = new Reference[offsets.length];
            var awtReferences = new Reference[offsets.length];
            for (int index = 0; index < offsets.length; index++) {
                if (edited[index].difference(unedited[index]) == 0) {
                    throw new IllegalStateException("Edited glyphs had indistinguishable screen pixels at " + offsets[index]);
                }
                references[index] = new Reference(edited[index], unedited[index]);
                if (verifyAwt) {
                    edited[index].save(scratch.resolve("fx-" + target.name() + "-" + index + "-positive.png"));
                    unedited[index].save(scratch.resolve("fx-" + target.name() + "-" + index + "-negative.png"));
                    // Each native backend calibrates its own pixels; keep FX distance as diagnostic evidence.
                    var fxPositive = references[index].classify(awtAfter[index]);
                    var fxNegative = references[index].classify(awtBefore[index]);
                    awtReferences[index] = new Reference(awtAfter[index], awtBefore[index]);
                    var ref = awtReferences[index];
                    var positive = ref.classify(awtAfter[index]);
                    var negative = ref.classify(awtBefore[index]);
                    Files.writeString(scratch.resolve("awt-calibration.tsv"), target.name() + "\t" + index
                            + "\t" + awtAfter[index].width() + "\t" + awtAfter[index].height()
                            + "\t" + positive + "\t" + negative + "\tFX:" + fxPositive + "\tFX:" + fxNegative + "\n",
                            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                    if (index == 0) {
                        awtAfter[index].save(scratch.resolve("awt-" + target.name() + "-positive.png"));
                        awtBefore[index].save(scratch.resolve("awt-" + target.name() + "-negative.png"));
                    }
                    if (!positive.matches() || negative.matches())
                        throw new IllegalStateException("AWT capture failed FX reference positive/negative control at " + index);
                }
            }
            if (verifyAwt) {
                var bank = Reference.editBank(awtReferences);
                protocolAwtBanks.put(target.name(), bank);
                for (int i = 0; i < offsets.length; i++) {
                    if (!bank.matches(awtAfter[i]) || bank.matches(awtBefore[i]))
                        throw new IllegalStateException("AWT bank failed positive/negative control at " + i);
                }
            }
            edited[0].save(output.resolve("reference-" + label + "-" + frontend + "-edit-"
                    + target.name() + "-changed.png"));
            unedited[0].save(output.resolve("reference-" + label + "-" + frontend + "-edit-"
                    + target.name() + "-original.png"));
            return references;
        }

        private void readAwtGlyphs(Node node, int[] offsets, Raster[] glyphs) throws Exception {
            var capture = new java.awt.Robot();
            for (int i = 0; i < offsets.length; i++) {
                int offset = offsets[i];
                PixelBox box = fx(() -> {
                    if (!focused()) throw new IllegalStateException("Focus lost during AWT calibration");
                    return crop(node, offset, offset + 1);
                });
                var multi = capture.createMultiResolutionScreenCapture(new java.awt.Rectangle(
                        (int) box.x(), (int) box.y(), box.width(), box.height()));
                glyphs[i] = Raster.of((BufferedImage) multi.getResolutionVariants().getLast());
            }
        }

        private void readGlyphs(Node node, int[] offsets, Raster[] glyphs) throws Exception {
            Thread.sleep(110);
            fx(() -> {
                for (int index = 0; index < offsets.length; index++) {
                    glyphs[index] = Objects.requireNonNull(raster(crop(node, offsets[index], offsets[index] + 1)),
                            "Visible benchmark glyph");
                }
                return null;
            });
        }

        private void waitForAck(List<Sample> samples) {
            long deadline = System.nanoTime() + TIMEOUT;
            while (samples.stream().anyMatch(sample -> sample.accepted != 0 && sample.ack == 0)
                    && System.nanoTime() < deadline) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            for (Sample sample : samples) {
                if (sample.accepted != 0 && sample.ack == 0) {
                    trace.edits.remove(sample);
                    sample.ackOutcome = "timeout";
                }
            }
        }

        private boolean verifyEditsAndReset(Target target, String expected) throws Exception {
            return fx(() -> {
                Node node = editor();
                String actual = editorText(node);
                if (!actual.equals(expected)) System.err.println("Exact edit sequence differs for " + target.name());
                replaceEditorText(node, 0, actual.length(), target.expected());
                selectEditorRange(node, 0, 0);
                return actual.equals(expected);
            });
        }

        void cold(BufferedWriter writer, int kib, int index) throws Exception {
            String filename = name(Mode.COLD, kib, false, frontend);
            String expected = normalized(input(filename, kib * 1024, false, false));
            var first = new Target(filename, expected, files, true);
            String referenceLabel = System.getProperty("studio.benchmark.referenceLabel", "warm");
            Raster reference = Raster.load(output.resolve("reference-" + referenceLabel + "-" + frontend + "-REOPEN-" + kib + "-a.png"));
            Raster fallback = Raster.load(output.resolve("reference-" + referenceLabel + "-" + frontend + "-REOPEN-" + kib + "-b.png"));
            selectDocumentLeaf(first.tree(), first.name());
            var sample = new Sample(Mode.COLD, frontend, kib, index, 0, false, System.nanoTime());
            sample.target = first.name();
            watch(sample, first, first.expected(), 3, 25, new Reference(reference, fallback),
                    () -> enterSource(first.tree()));
            sample.write(writer, -1);
            writer.flush();
            flushObservations(List.of(sample));
            writer.flush();
            System.out.printf("cold fork %d %s %d KiB: %s%n", index, frontend, kib, sample.outcome);
        }

        @Override
        public void close() throws Exception {
            try {
                if (focusDiagnostic != null) {
                    String diagnostic;
                    try { diagnostic = focusDiagnostic.get(4, TimeUnit.SECONDS); }
                    catch (Exception failure) { diagnostic = "unavailable=" + failure.getClass().getName(); }
                    Files.writeString(scratch.resolve("focus-diagnostic.txt"), diagnostic);
                }
                // Preserve an interrupted checkpoint before teardown changes the recovery layout.
                try {
                    if (Files.exists(checkpointPath())) {
                        Files.copy(checkpointPath(), scratch.resolve("pre-teardown-checkpoint.bin"));
                        Files.writeString(scratch.resolve("pre-teardown-checkpoint.txt"),
                                "Best-effort file snapshot before cleanup; concurrent publication may have advanced it.\n"
                                        + "Not independently matched to an ACK generation and not a substitute for recovery readback.\n");
                    }
                } catch (IOException snapshotFailure) {
                    System.err.println("Could not preserve pre-teardown checkpoint: " + snapshotFailure);
                }
                discardDocumentsForTeardown(harness);
                harness.close();
                flushPublications();
                if (acknowledgedCheckpoint != null) verifyRecoveryReadback();
            } finally {
                try {
                    sessions.close();
                } finally {
                    harness.worker().shutdownNow();
                    operations.shutdownNow();
                }
            }
        }
    }

    private static int[] editOffsets(String text, int limit) {
        return java.util.stream.IntStream.range(0, text.length()).filter(index -> text.charAt(index) == '.')
                .limit(limit).toArray();
    }
}
