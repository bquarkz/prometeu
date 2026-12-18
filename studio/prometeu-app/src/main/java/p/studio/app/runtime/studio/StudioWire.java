package p.studio.app.runtime.studio;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import p.studio.runtime.play.PlayProtocol.Envelope;

/** Length-prefixed Studio Play protobuf transport. */
public final class StudioWire {
    private StudioWire() {}

    public static final int CONTROL_LIMIT = 65536, FRAME_LIMIT = 16 * 1024 * 1024;
    public static final int FRAME_METADATA_BYTES = 512, RGBA8 = 1;

    public static ByteBuffer little(int length) {
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
    }

    public static final class Reader {
        private final DataInputStream input;
        private long sequence;

        public Reader(InputStream input) {
            this.input = new DataInputStream(input);
        }

        public Envelope receive(boolean video) throws IOException {
            int length = Integer.reverseBytes(input.readInt());
            int limit = video ? FRAME_LIMIT : CONTROL_LIMIT;
            if (length <= 0 || length > limit)
                throw new IOException("Invalid Studio envelope length");
            InputStream bounded =
                    new InputStream() {
                        private int remaining = length;

                        @Override
                        public int read() throws IOException {
                            if (remaining == 0) return -1;
                            int value = input.read();
                            if (value < 0) throw new EOFException("Truncated Studio envelope");
                            remaining--;
                            return value;
                        }

                        @Override
                        public int read(byte[] bytes, int offset, int count) throws IOException {
                            if (count == 0) return 0;
                            if (remaining == 0) return -1;
                            int read = input.read(bytes, offset, Math.min(count, remaining));
                            if (read < 0) throw new EOFException("Truncated Studio envelope");
                            remaining -= read;
                            return read;
                        }
                    };
            Envelope envelope = Envelope.parseFrom(bounded);
            if (envelope.hasLogPage() && length > 16 * 1024)
                throw new IOException("Log page exceeds limit");
            if (envelope.getVersion() != 1
                    || envelope.getPayloadCase() == Envelope.PayloadCase.PAYLOAD_NOT_SET
                    || envelope.getSequence() == 0
                    || Long.compareUnsigned(envelope.getSequence(), sequence) <= 0)
                throw new IOException("Invalid Studio envelope version, payload or sequence");
            sequence = envelope.getSequence();
            return envelope;
        }

        public Envelope receive() throws IOException {
            return receive(false);
        }
    }

    public static final class Writer {
        private final OutputStream output;
        private long sequence;

        public Writer(OutputStream output) {
            this.output = output;
        }

        public synchronized void send(Envelope.Builder builder) throws IOException {
            if (++sequence == 0) throw new IOException("Studio sequence exhausted");
            Envelope envelope = builder.setVersion(1).setSequence(sequence).build();
            int length = envelope.getSerializedSize();
            if (length > CONTROL_LIMIT)
                throw new IOException("Studio control envelope exceeds limit");
            new DataOutputStream(output).writeInt(Integer.reverseBytes(length));
            envelope.writeTo(output);
            output.flush();
        }
    }

    public static int frameBytes(int width, int height, int stride) throws IOException {
        if (width <= 0 || height <= 0 || stride != width)
            throw new IOException("Invalid Studio frame dimensions/stride");
        final long bytes;
        try {
            bytes = Math.multiplyExact(Math.multiplyExact((long) width, height), 4);
        } catch (ArithmeticException e) {
            throw new IOException("Studio frame dimensions overflow", e);
        }
        if (bytes > FRAME_LIMIT - FRAME_METADATA_BYTES)
            throw new IOException("Studio frame exceeds limit");
        return (int) bytes;
    }

    public static String text(byte[] bytes, int offset) throws IOException {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IOException("Invalid Studio UTF-8", e);
        }
    }
}
