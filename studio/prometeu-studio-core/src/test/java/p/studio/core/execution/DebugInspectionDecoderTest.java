package p.studio.core.execution;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DebugInspectionDecoderTest {
    private static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}

    @Test void acceptsBoundedFrameAndMemoryPagesAndRejectsMismatchedContext() {
        String frame="{\"start\":0,\"limit\":16,\"total\":1,\"frames\":[{\"index\":0,\"function\":2,\"name\":\"foo\",\"nameTruncated\":false,\"pc\":4,\"slots\":1,\"span\":{\"file\":3,\"start\":1,\"end\":2}}]}";
        var frames=DebugInspectionDecoder.frames(bytes(frame),0,16);
        assertEquals(1,frames.values().size());assertEquals(3,frames.values().getFirst().span().fileId());
        assertThrows(IllegalStateException.class,()->DebugInspectionDecoder.frames(bytes(frame),1,16));
        assertThrows(IllegalStateException.class,()->DebugInspectionDecoder.frames(bytes(frame.replace("\"index\":0","\"index\":1")),0,16));
        String memory="{\"start\":0,\"requested\":1,\"limit\":16,\"frame\":2,\"values\":[{\"type\":\"int32\",\"value\":\"7\",\"truncated\":false}]}";
        assertEquals("7",DebugInspectionDecoder.memory(bytes(memory),false,2,0,1).values().getFirst().value());
        assertThrows(IllegalStateException.class,()->DebugInspectionDecoder.memory(bytes(memory),false,1,0,1));
    }
}
