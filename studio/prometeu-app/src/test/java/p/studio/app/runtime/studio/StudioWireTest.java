package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;

import com.google.protobuf.ByteString;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;
import p.studio.runtime.play.PlayProtocol.*;

class StudioWireTest {
    @Test
    void fragmentedReadsAndSequenceValidation() throws Exception {
        var out = new ByteArrayOutputStream();
        new Writer(out)
                .send(Envelope.newBuilder().setRequest(42).setPause(Empty.getDefaultInstance()));
        byte[] bytes = out.toByteArray();
        InputStream fragmented =
                new FilterInputStream(new ByteArrayInputStream(bytes)) {
                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        return super.read(b, off, Math.min(len, 3));
                    }
                };
        var message = new Reader(fragmented).receive();
        assertTrue(message.hasPause());
        assertEquals(42, message.getRequest());
        assertThrows(
                EOFException.class,
                () -> new Reader(new ByteArrayInputStream(bytes, 0, bytes.length - 1)).receive());
        out.write(bytes);
        var reader = new Reader(new ByteArrayInputStream(out.toByteArray()));
        reader.receive();
        assertThrows(IOException.class, reader::receive);
    }

    @Test
    void rejectsOversizeBeforeReadingPayloadAndInvalidFrames() throws Exception {
        byte[] huge = {(byte) 255, (byte) 255, (byte) 255, 127};
        assertThrows(IOException.class, () -> new Reader(new ByteArrayInputStream(huge)).receive());
        assertThrows(
                IOException.class,
                () -> frameBytes(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertThrows(IOException.class, () -> frameBytes(640, 360, 641));
        assertEquals(921600, frameBytes(640, 360, 640));
        int maxWidth = (FRAME_LIMIT - FRAME_METADATA_BYTES) / 4;
        assertEquals(FRAME_LIMIT - FRAME_METADATA_BYTES, frameBytes(maxWidth, 1, maxWidth));
        assertThrows(IOException.class, () -> frameBytes(maxWidth + 1, 1, maxWidth + 1));
    }

    @Test
    void rejectsWrongVersionAndMissingPayload() throws Exception {
        for (var envelope :
                new Envelope[] {
                    Envelope.newBuilder()
                            .setVersion(2)
                            .setSequence(1)
                            .setPing(Empty.getDefaultInstance())
                            .build(),
                    Envelope.newBuilder().setVersion(1).setSequence(1).build()
                }) {
            var out = new ByteArrayOutputStream();
            var data = envelope.toByteArray();
            new DataOutputStream(out).writeInt(Integer.reverseBytes(data.length));
            out.write(data);
            assertThrows(
                    IOException.class,
                    () -> new Reader(new ByteArrayInputStream(out.toByteArray())).receive());
        }
    }

    @Test
    void logPageHasItsOwnEnvelopeLimit() throws Exception {
        var out = new ByteArrayOutputStream();
        new Writer(out)
                .send(
                        Envelope.newBuilder()
                                .setLogPage(
                                        Bytes.newBuilder()
                                                .setValue(
                                                        ByteString.copyFrom(new byte[16 * 1024]))));
        assertThrows(
                IOException.class,
                () -> new Reader(new ByteArrayInputStream(out.toByteArray())).receive());
    }

    @Test
    void blankNativeLinesDoNotStopBoundedLogDrain() {
        var logs = new ArrayList<RuntimeLogEntry>();
        String output = "\n  \r\nready\n" + "x".repeat(9000) + "\nlast";
        StudioRuntimeGateway.drain(
                        new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)),
                        false,
                        logs::add,
                        Runnable::run)
                .join();
        assertEquals(3, logs.size());
        assertEquals("ready", logs.getFirst().message());
        assertEquals(1025, logs.get(1).message().length());
        assertEquals(Boolean.TRUE, logs.get(1).event().properties().get("truncated").value());
        assertEquals("last", logs.getLast().message());
    }
}
