package p.studio.app.runtime.studio;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import p.studio.app.runtime.studio.StudioWire.Reader;
import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;

class StudioWireTest {
    @Test void blankNativeLinesDoNotStopBoundedLogDrain() {
        var logs=new java.util.ArrayList<p.studio.api.runtime.RuntimeLogEntry>();
        String output="\n  \r\nready\n"+"x".repeat(9000)+"\nlast";
        StudioRuntimeGateway.drain(new ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8)),false,logs::add,Runnable::run).join();
        assertEquals(3,logs.size());assertEquals("ready",logs.getFirst().message());
        assertEquals(1025,logs.get(1).message().length());
        assertEquals(Boolean.TRUE, logs.get(1).event().properties().get("truncated").value());assertEquals("last",logs.getLast().message());
    }
    private byte[] fixture(String name) throws IOException {
        try (InputStream resource = StudioWireTest.class.getResourceAsStream("/studio-protocol/fixtures/" + name)) {
            assertNotNull(resource, "Missing protocol fixture: " + name);
            String hex = new String(resource.readAllBytes(), StandardCharsets.US_ASCII);
            return HexFormat.of().parseHex(hex.replaceAll("\\s+", ""));
        }
    }
    @Test void headerMatchesSharedRustFixture() throws Exception {
        assertArrayEquals(fixture("pause.hex"),new Header(PAUSE,0,1,42).encode());
        assertEquals(42,Header.decode(fixture("pause.hex")).request());
    }
    @Test void v1IsRejectedWithTheRequiredVersionBeforeAnyCommand() throws Exception {
        byte[] header=fixture("pause.hex");header[4]=1;
        var failure=assertThrows(IOException.class,()->Header.decode(header));
        assertTrue(failure.getMessage().contains("required 4.0"));
    }
    @Test void fragmentedReadsWorkButTruncationAndReplayFail() throws Exception {
        byte[] bytes=fixture("pause.hex");
        InputStream fragmented=new FilterInputStream(new ByteArrayInputStream(bytes)) {
            @Override public int read(byte[] b,int off,int len)throws IOException {return super.read(b,off,Math.min(len,3));}
        };
        assertEquals(PAUSE,new Reader(fragmented).receive().header().kind());
        assertThrows(EOFException.class,()->new Reader(new ByteArrayInputStream(bytes,0,31)).receive());
        var twice=new ByteArrayOutputStream();twice.write(bytes);twice.write(bytes);
        var reader=new Reader(new ByteArrayInputStream(twice.toByteArray()));reader.receive();
        assertThrows(IOException.class,reader::receive);
    }
    @Test void validatesBeforeAllocatingPayload() throws Exception {
        for(int offset:new int[]{0,4,6,8,10}) {byte[] bad=fixture("pause.hex");bad[offset]=(byte)255;
            assertThrows(IOException.class,()->Header.decode(bad));}
        byte[] huge=fixture("pause.hex");java.util.Arrays.fill(huge,12,16,(byte)255);
        assertThrows(IOException.class,()->Header.decode(huge));
        assertThrows(IOException.class,()->frameBytes(Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE));
        assertThrows(IOException.class,()->frameBytes(640,360,641));
        assertEquals(921600,frameBytes(640,360,640));
        assertThrows(IOException.class,()->text(new byte[]{(byte)0xff},0));
    }
    @Test void rgbaPayloadMatchesSharedFixture() throws Exception {
        byte[] bytes=fixture("rgba.hex");
        var reader=new Reader(new ByteArrayInputStream(bytes));var h=reader.nextHeader();
        assertEquals(FRAME,h.kind());assertEquals(56,h.length());
        byte[] metadata=new byte[48];reader.readFully(metadata,0,48);
        var b=java.nio.ByteBuffer.wrap(metadata).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.position(16);assertEquals(1,b.getLong());assertEquals(7,b.getLong());
        int width=b.getInt(),height=b.getInt(),stride=b.getInt();assertEquals(RGBA8,b.getInt());
        byte[] pixels=new byte[frameBytes(width,height,stride)];reader.readFully(pixels,0,pixels.length);
        assertArrayEquals(HexFormat.of().parseHex("ff0000ff0000ff80"),pixels);
    }
}
