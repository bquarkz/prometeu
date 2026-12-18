package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;

import com.google.protobuf.ByteString;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import p.studio.api.execution.ExecutionFrame;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;
import p.studio.runtime.play.PlayProtocol;

/** Native process fixture shared with the real-window test. */
public class StudioPlayProcessTest {
    public static final class Native implements AutoCloseable {
        final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final List<RuntimeLogEntry> structured = new CopyOnWriteArrayList<>();
        final List<p.studio.api.execution.RuntimeDiagnostic> faults = new CopyOnWriteArrayList<>();
        PlayProtocol.Envelope startup;
        Process process;
        Socket control, video;
        StudioRuntimeConnection connection;

        Native() throws Exception {
            this(java.nio.file.Path.of(System.getProperty("studio.test.studioCartridge")), null);
            assertNotNull(connection);
        }

        Native(java.nio.file.Path cartridge, String expectedDigest) throws Exception {
            this(cartridge, expectedDigest, ignored -> {});
        }

        public Native(
                java.nio.file.Path cartridge,
                String expectedDigest,
                java.util.function.Consumer<RuntimeLogEntry> beforeAdmission)
                throws Exception {
            try (ServerSocket c = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
                    ServerSocket v = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
                process =
                        new ProcessBuilder(
                                        System.getProperty("studio.test.studioHost"),
                                        "--studio",
                                        "--run",
                                        cartridge.toString())
                                .start();
                StudioRuntimeGateway.drain(
                        process.getInputStream(), false, e -> logs.add(e.message()), io);
                StudioRuntimeGateway.drain(
                        process.getErrorStream(), true, e -> logs.add(e.message()), io);
                String digest =
                        expectedDigest == null
                                ? p.studio.api.execution.ExecutionSources.digest(
                                        java.nio.file.Files.readAllBytes(
                                                cartridge.resolve("program.pbx")))
                                : expectedDigest;
                byte[] session = new byte[16], token = new byte[32];
                Arrays.fill(session, (byte) 3);
                Arrays.fill(token, (byte) 7);
                try (var input = process.getOutputStream()) {
                    var bootstrap =
                            PlayProtocol.Bootstrap.newBuilder()
                                    .setSession(ByteString.copyFrom(session))
                                    .setToken(ByteString.copyFrom(token))
                                    .setControlPort(c.getLocalPort())
                                    .setVideoPort(v.getLocalPort())
                                    .setDisposable(true)
                                    .setProgramSha256(
                                            ByteString.copyFrom(HexFormat.of().parseHex(digest)));
                    new Writer(input)
                            .send(PlayProtocol.Envelope.newBuilder().setBootstrap(bootstrap));
                }
                c.setSoTimeout(10000);
                v.setSoTimeout(10000);
                control = c.accept();
                video = v.accept();
                control.setSoTimeout(10000);
                video.setSoTimeout(10000);
                Reader cr = new Reader(control.getInputStream()),
                        vr = new Reader(video.getInputStream());
                assertTrue(cr.receive().hasHello());
                assertTrue(vr.receive().hasHello());
                var ready = cr.receive();
                startup = ready;
                if (ready.hasFault()) {
                    faults.add(
                            StudioFaults.decode(
                                    ready.getFault().getValue().toByteArray(), session, digest));
                    return;
                }
                if (ready.hasError()) {
                    faults.add(
                            StudioFaults.decodeHost(
                                    ready.getError().getValue().toByteArray(), session, digest));
                    return;
                }
                assertTrue(ready.hasReady());
                var info = ready.getReady();
                int width = info.getWidth(), height = info.getHeight();
                control.setSoTimeout(0);
                video.setSoTimeout(0);
                assertArrayEquals(
                        HexFormat.of().parseHex(digest), info.getProgramSha256().toByteArray());
                connection =
                        new StudioRuntimeConnection(
                                process,
                                control,
                                video,
                                cr,
                                vr,
                                session,
                                width,
                                height,
                                digest,
                                info.getRuntimeVersion(),
                                faults::add,
                                e -> {
                                    beforeAdmission.accept(e);
                                    structured.add(e);
                                    logs.add(e.message());
                                },
                                io);
            } catch (Throwable failure) {
                close();
                throw failure;
            }
        }

        public p.studio.core.runtime.RuntimeConnection connection() {
            if (connection == null)
                throw new IllegalStateException("Runtime did not become ready: " + faults);
            return connection;
        }

        ExecutionFrame image() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline) {
                ExecutionFrame frame = connection.acquireLatestFrame();
                if (frame != null) return frame;
                Thread.sleep(5);
            }
            fail("No complete image: " + logs);
            return null;
        }

        @Override
        public void close() {
            if (process != null && process.isAlive()) process.destroyForcibly();
            StudioRuntimeGateway.close(control);
            StudioRuntimeGateway.close(video);
            if (process != null)
                try {
                    process.waitFor(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            if (connection != null)
                try {
                    connection.completion().get(3, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            io.shutdownNow();
        }
    }
}
