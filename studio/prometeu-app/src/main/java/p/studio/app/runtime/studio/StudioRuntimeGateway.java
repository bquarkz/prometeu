package p.studio.app.runtime.studio;

import static p.studio.app.runtime.studio.StudioWire.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.ByteString;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import p.studio.api.execution.ExecutionLogSeverity;
import p.studio.api.execution.LogValue;
import p.studio.api.execution.PlayOptions;
import p.studio.api.project.*;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;
import p.studio.core.project.ProjectCartridgeConfiguration;
import p.studio.core.runtime.*;
import p.studio.runtime.play.PlayProtocol.*;

/** Owns a direct child runtime and two private loopback channels. */
public final class StudioRuntimeGateway implements RuntimeGateway {
    private final ObjectMapper mapper;

    public StudioRuntimeGateway(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    public Optional<InstalledSourceIdentity> resolveInstalledSource(
            ProjectReference project,
            p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef reference,
            java.util.function.BooleanSupplier cancelled) {
        if (reference.kind()
                        != p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind
                                .INSTALLED
                || cancelled.getAsBoolean()) return Optional.empty();
        try {
            var selection =
                    new p.studio.app.compiler.CompilerProjectBundledSources(project)
                            .installedSelection(
                                    reference.value(),
                                    () -> {
                                        if (cancelled.getAsBoolean())
                                            throw new CancellationException();
                                    });
            if (selection.isEmpty()) return Optional.empty();
            var member = selection.orElseThrow();
            var context =
                    new p.studio.lsp.messages.LspProjectContext(
                            project.rootPath().toString(),
                            project.languageId(),
                            project.rootPath());
            var exact =
                    new p.studio.lsp.services.compiler.CompilerLanguageServiceBridge()
                            .viewerBundledSource(
                                    context, member.family(), member.module(), member.member());
            if (cancelled.getAsBoolean()) throw new CancellationException();
            return exact.map(view ->
                    new InstalledSourceIdentity(view.source().path(), view.source().revision()));
        } catch (IOException | RuntimeException unavailable) {
            if (unavailable instanceof CancellationException cancelledFailure)
                throw cancelledFailure;
            return Optional.empty();
        }
    }

    @Override
    public boolean interactive() {
        return true;
    }

    @Override
    public RuntimeConnection start(
            ProjectReference project, ProjectLocalStudioSetup setup, Consumer<RuntimeLogEntry> logs)
            throws Exception {
        return start(project, setup, logs, PlayOptions.PERSISTENT);
    }

    @Override
    public RuntimeConnection start(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options)
            throws Exception {
        return start(
                project,
                setup,
                logs,
                options,
                UUID.randomUUID().toString().replace("-", ""),
                p.studio.api.execution.ExecutionSources.EMPTY,
                ignored -> {});
    }

    @Override
    public RuntimeConnection start(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options,
            String runId,
            p.studio.api.execution.ExecutionSources sources,
            Consumer<p.studio.api.execution.RuntimeDiagnostic> diagnostics)
            throws Exception {
        return startCartridge(
                project.rootPath().resolve("build"),
                project,
                setup,
                logs,
                options,
                runId,
                sources,
                diagnostics);
    }

    @Override
    public RuntimeConnection startCartridge(
            Path cartridge,
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options,
            String runId,
            p.studio.api.execution.ExecutionSources sources,
            Consumer<p.studio.api.execution.RuntimeDiagnostic> diagnostics)
            throws Exception {
        new p.studio.app.assets.ManagedAssetGuard(mapper)
                .require(project.rootPath(), cartridge, setup);
        String expected =
                p.studio.api.execution.ExecutionSources.digest(
                        Files.readAllBytes(cartridge.resolve("program.pbx")));
        if (!sources.programSha256().isEmpty() && !expected.equals(sources.programSha256()))
            throw new IOException("Prepared program changed after source capture");
        if (!runId.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid Play session identity");
        Path executable = executable(setup);
        List<String> command =
                new ArrayList<>(
                        List.of(executable.toString(), "--studio", "--run", cartridge.toString()));
        if (project.memcardSlots() != null && !options.disposableSave()) {
            Path image = ProjectCartridgeConfiguration.selectedImage(project, setup);
            if (!Files.isRegularFile(image))
                throw new IOException(
                        "Select an existing development save or an explicitly disposable session");
            command.add("--memcard");
            command.add(image.toString());
        }
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        byte[] session = HexFormat.of().parseHex(runId), token = new byte[32];
        SecureRandom random = new SecureRandom();
        random.nextBytes(token);
        Process process = null;
        Socket control = null, video = null;
        ExecutorService io =
                Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("studio-play-io-", 0).factory());
        try (ServerSocket controls = new ServerSocket(0, 4, loopback);
                ServerSocket videos = new ServerSocket(0, 4, loopback)) {
            var launcher = new ProcessBuilder(command).directory(project.rootPath().toFile());
            launcher.environment().put("PROMETEU_STUDIO_FRAME_PROFILE", "1");
            launcher.environment().put("PROMETEU_STUDIO_AUDIO_PROFILE", "1");
            process = launcher.start();
            drain(process.getInputStream(), false, logs, io);
            drain(process.getErrorStream(), true, logs, io);
            var bootstrap =
                    Bootstrap.newBuilder()
                            .setSession(ByteString.copyFrom(session))
                            .setToken(ByteString.copyFrom(token))
                            .setControlPort(controls.getLocalPort())
                            .setVideoPort(videos.getLocalPort())
                            .setDisposable(options.disposableSave())
                            .setProgramSha256(
                                    ByteString.copyFrom(HexFormat.of().parseHex(expected)));
            try (OutputStream input = process.getOutputStream()) {
                new Writer(input).send(Envelope.newBuilder().setBootstrap(bootstrap));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            Accepted c = accept(controls, session, token, 1, process, deadline);
            control = c.socket();
            Accepted v = accept(videos, session, token, 2, process, deadline);
            video = v.socket();
            control.setSoTimeout(remaining(deadline));
            Envelope ready = c.reader().receive();
            if (ready.hasFault() && ready.getRequest() == 0) {
                var fault =
                        StudioFaults.decode(
                                ready.getFault().getValue().toByteArray(), session, expected);
                diagnostics.accept(fault);
                throw new IOException(fault.message());
            }
            if (ready.hasError() && ready.getRequest() == 0) {
                var fault =
                        StudioFaults.decodeHost(
                                ready.getError().getValue().toByteArray(), session, expected);
                diagnostics.accept(fault);
                throw new IOException(fault.message());
            }
            if (!ready.hasReady() || ready.getRequest() != 0)
                throw new IOException("Interactive runtime did not become ready");
            var fields = ready.getReady();
            int width = fields.getWidth(),
                    height = fields.getHeight(),
                    fps = fields.getFps(),
                    format = fields.getFormat();
            if (!java.security.MessageDigest.isEqual(
                    fields.getProgramSha256().toByteArray(), HexFormat.of().parseHex(expected)))
                throw new IOException("Loaded program does not match prepared compilation");
            frameBytes(width, height, width);
            if (fps != 60 || format != RGBA8)
                throw new IOException("Unsupported interactive display format");
            if (!fields.getStructuredLogs())
                throw new IOException(
                        "Interactive runtime lacks the structured_logs_v1 capability");
            String version = fields.getRuntimeVersion();
            if (version.isBlank()
                    || version.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256)
                throw new IOException("Invalid interactive runtime version");
            logs.accept(
                    RuntimeLogEntry.named(
                            ExecutionLogSeverity.INFO,
                            "studio.play_connected",
                            "Studio Play protocol {major}.{minor} with runtime {runtimeVersion}",
                            Map.of(
                                    "major",
                                    new LogValue("int32", 1),
                                    "minor",
                                    new LogValue("int32", 0),
                                    "runtimeVersion",
                                    LogValue.text(version))));
            control.setSoTimeout(0);
            video.setSoTimeout(0);
            var connection =
                    new StudioRuntimeConnection(
                            process,
                            control,
                            video,
                            c.reader(),
                            v.reader(),
                            session,
                            width,
                            height,
                            expected,
                            version,
                            diagnostics,
                            logs,
                            io);
            return connection;
        } catch (Throwable failure) {
            close(control);
            close(video);
            if (process != null) {
                destroyOwnedProcess(process);
                process.waitFor(2, TimeUnit.SECONDS);
            }
            io.shutdownNow();
            throw failure;
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    private static Path executable(ProjectLocalStudioSetup setup) throws IOException {
        if (setup.prometeuRuntimePath() == null)
            throw new IOException("Select a runtime installation");
        String name =
                System.getProperty("os.name").startsWith("Windows")
                        ? "prometeu-runtime.exe"
                        : "prometeu-runtime";
        Path path = Path.of(setup.prometeuRuntimePath()).resolve(name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path) || !Files.isExecutable(path))
            throw new IOException("Interactive runtime not found: " + path);
        return path;
    }

    private record Accepted(Socket socket, Reader reader) {}

    private static Accepted accept(
            ServerSocket listener,
            byte[] session,
            byte[] token,
            int role,
            Process process,
            long deadline)
            throws IOException {
        listener.setSoTimeout(100);
        while (System.nanoTime() < deadline) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedIOException("Runtime startup cancelled");
            if (!process.isAlive())
                throw new IOException(
                        "Studio requires Play protobuf 1; runtime exited during startup with code "
                                + process.exitValue()
                                + ". Verify the selected installation.");
            Socket socket;
            try {
                socket = listener.accept();
            } catch (SocketTimeoutException wait) {
                continue;
            }
            boolean admitted = false;
            try {
                socket.setSoTimeout(Math.min(1000, remaining(deadline)));
                socket.setTcpNoDelay(true);
                Reader reader = new Reader(socket.getInputStream());
                Envelope hello = reader.receive();
                if (!hello.hasHello()
                        || hello.getRequest() != 0
                        || hello.getHello().getRole() != role
                        || !hello.getHello().getSession().equals(ByteString.copyFrom(session))
                        || !java.security.MessageDigest.isEqual(
                                token, hello.getHello().getToken().toByteArray())) continue;
                admitted = true;
                return new Accepted(socket, reader);
            } catch (IOException invalid) {
                /* Reject an unrelated/malformed peer within the startup deadline. */
            } finally {
                if (!admitted) close(socket);
            }
        }
        throw new SocketTimeoutException(
                "Studio requires Play protobuf 1; runtime handshake timed out");
    }

    private static int remaining(long deadline) throws SocketTimeoutException {
        long ms = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (ms <= 0)
            throw new SocketTimeoutException(
                    "Studio requires Play protobuf 1; runtime handshake timed out");
        return (int) Math.min(ms, Integer.MAX_VALUE);
    }

    static void destroyOwnedProcess(Process process) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (RuntimeException unavailable) {
            // Some hosts deny process enumeration. The direct child remains addressable.
        } finally {
            process.destroyForcibly();
        }
    }

    static void close(Socket socket) {
        if (socket != null)
            try {
                socket.close();
            } catch (IOException ignored) {
            }
    }

    static CompletableFuture<Void> drain(
            InputStream source, boolean error, Consumer<RuntimeLogEntry> logs, Executor executor) {
        return CompletableFuture.runAsync(
                () -> {
                    try (var reader =
                            new InputStreamReader(
                                    source, java.nio.charset.StandardCharsets.UTF_8)) {
                        StringBuilder line = new StringBuilder();
                        boolean truncated = false;
                        char[] chars = new char[2048];
                        int count;
                        while ((count = reader.read(chars)) != -1) {
                            for (int i = 0; i < count; i++) {
                                char ch = chars[i];
                                if (ch == '\n') {
                                    if (!line.toString().isBlank())
                                        processOutput(logs, error, line, truncated);
                                    line.setLength(0);
                                    truncated = false;
                                } else if (ch != '\r') {
                                    if (line.length() < 1024) line.append(ch);
                                    else truncated = true;
                                }
                            }
                        }
                        if (!line.toString().isBlank()) processOutput(logs, error, line, truncated);
                    } catch (IOException ignored) {
                        /* Process completion owns status; preserve the already drained prefix. */
                    }
                },
                executor);
    }

    private static void processOutput(
            Consumer<RuntimeLogEntry> logs, boolean stderr, StringBuilder line, boolean truncated) {
        if (!line.isEmpty() && Character.isHighSurrogate(line.charAt(line.length() - 1)))
            line.setLength(line.length() - 1);
        String captured = line + (truncated ? "…" : "");
        logs.accept(
                RuntimeLogEntry.named(
                        stderr ? ExecutionLogSeverity.ERROR : ExecutionLogSeverity.INFO,
                        "runtime.process_output",
                        "{line}",
                        Map.of(
                                "stream",
                                LogValue.text(stderr ? "stderr" : "stdout"),
                                "line",
                                new LogValue("string", captured),
                                "truncated",
                                new LogValue("boolean", truncated))));
    }
}
