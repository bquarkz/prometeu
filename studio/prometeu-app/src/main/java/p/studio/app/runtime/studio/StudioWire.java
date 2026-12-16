package p.studio.app.runtime.studio;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;

/** Studio Play v4. No JavaFX, object serialization or platform-native transport. */
public final class StudioWire {
    private StudioWire() { }
    public static final int HEADER_BYTES = 32, CONTROL_LIMIT = 65536, FRAME_LIMIT = 16 * 1024 * 1024;
    public static final int FRAME_METADATA_BYTES = 48, RGBA8 = 1;
    public static final int HELLO=1, READY=2, START=3, PAUSE=4, RESUME=5, STOP=6, RESULT=7,
            INPUT=8, FRAME=9, FRAME_RECEIVED=10, PING=11, PONG=12, ERROR=13, STOPPED=14, BOOTSTRAP=15, FAULT=16, LOG_READ=17, LOG_PAGE=18, LOG_DRAINED=19, DEBUG_REQUEST=20, DEBUG_RESPONSE=21, DEBUG_STOPPED=22, DEBUG_FRAME_STOPPED=23, DEBUG_STEP_FAILED=24, DEBUG_SOURCE_STOPPED=25;
    public static ByteBuffer little(int length) { return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN); }
    public record Header(int kind, int length, long sequence, long request) {
        public Header {
            if (kind < HELLO || kind > DEBUG_SOURCE_STOPPED || sequence == 0 || length < 0
                    || length > (kind == FRAME ? FRAME_LIMIT : kind == LOG_PAGE ? 16 * 1024 : CONTROL_LIMIT))
                throw new IllegalArgumentException("Invalid Studio message type, sequence or payload length");
        }
        public byte[] encode() {
            return little(HEADER_BYTES).putInt(0x31545350).putShort((short)4).putShort((short)0)
                    .putShort((short)kind).putShort((short)0).putInt(length).putLong(sequence).putLong(request).array();
        }
        public static Header decode(byte[] bytes) throws IOException {
            if (bytes.length != HEADER_BYTES) throw new IOException("Truncated Studio header");
            var b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt()!=0x31545350 || b.getShort()!=4 || b.getShort()!=0)
                throw new IOException("Incompatible Studio Play protocol: required 4.0, or invalid magic");
            int kind = Short.toUnsignedInt(b.getShort());
            if (b.getShort()!=0) throw new IOException("Unknown Studio protocol flags");
            long length = Integer.toUnsignedLong(b.getInt()), seq=b.getLong(), request=b.getLong();
            if (length > FRAME_LIMIT) throw new IOException("Studio payload exceeds limit");
            try { return new Header(kind, (int)length, seq, request); }
            catch (IllegalArgumentException e) { throw new IOException(e.getMessage(),e); }
        }
    }
    public record Message(Header header, byte[] payload) { }
    public static final class Reader {
        private final DataInputStream input;
        private final byte[] header = new byte[HEADER_BYTES];
        private long sequence;
        public Reader(InputStream input) { this.input = new DataInputStream(input); }
        public Header nextHeader() throws IOException {
            input.readFully(header);
            Header result = Header.decode(header);
            if (Long.compareUnsigned(result.sequence(),sequence) <= 0)
                throw new IOException("Non-monotonic Studio sequence");
            sequence = result.sequence(); return result;
        }
        public void readFully(byte[] into, int offset, int length) throws IOException { input.readFully(into,offset,length); }
        public Message receive() throws IOException {
            Header h = nextHeader();
            if (h.kind()==FRAME) throw new IOException("Video must use the bounded frame pool");
            byte[] bytes = new byte[h.length()]; input.readFully(bytes); return new Message(h,bytes);
        }
    }
    public static final class Writer {
        private final OutputStream output;
        private long sequence;
        public Writer(OutputStream output) { this.output=output; }
        public synchronized void send(int kind,long request,byte[] bytes) throws IOException {
            if (++sequence==0) throw new IOException("Studio sequence exhausted");
            try { output.write(new Header(kind,bytes.length,sequence,request).encode()); }
            catch (IllegalArgumentException e) { throw new IOException(e.getMessage(),e); }
            output.write(bytes); output.flush();
        }
    }
    public static int frameBytes(int width,int height,int stride) throws IOException {
        if (width <= 0 || height <= 0 || stride != width) throw new IOException("Invalid Studio frame dimensions/stride");
        final long bytes;
        try { bytes = Math.multiplyExact(Math.multiplyExact((long)width,height),4); }
        catch (ArithmeticException e) { throw new IOException("Studio frame dimensions overflow",e); }
        if (bytes > FRAME_LIMIT-FRAME_METADATA_BYTES) throw new IOException("Studio frame exceeds limit");
        return (int)bytes;
    }
    public static String text(byte[] bytes,int offset) throws IOException {
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes,offset,bytes.length-offset)).toString(); }
        catch (CharacterCodingException e) { throw new IOException("Invalid Studio UTF-8",e); }
    }
}
