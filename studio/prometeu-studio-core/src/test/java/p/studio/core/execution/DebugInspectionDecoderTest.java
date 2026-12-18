package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.core.runtime.RuntimeConnection;

final class DebugInspectionDecoderTest {
    @Test
    void acceptsBoundedFrameAndMemoryPagesAndRejectsMismatchedContext() {
        var frame =
                new RuntimeConnection.Frames(
                        0,
                        1,
                        16,
                        List.of(
                                new RuntimeConnection.Frame(
                                        0,
                                        2,
                                        "foo",
                                        false,
                                        4,
                                        1,
                                        new RuntimeConnection.Span(3, 1, 2))));
        var frames = DebugInspectionDecoder.frames(frame, 0, 16);
        assertEquals(1, frames.values().size());
        assertEquals(3, frames.values().getFirst().span().fileId());
        assertThrows(
                IllegalStateException.class, () -> DebugInspectionDecoder.frames(frame, 1, 16));
        var bad =
                new RuntimeConnection.Frames(
                        0,
                        1,
                        16,
                        List.of(new RuntimeConnection.Frame(1, 2, "foo", false, 4, 1, null)));
        assertThrows(IllegalStateException.class, () -> DebugInspectionDecoder.frames(bad, 0, 16));
        var memory =
                new RuntimeConnection.Values(
                        0, 1, 16, 2L, List.of(new RuntimeConnection.Value("int32", "7", false)));
        assertEquals(
                "7",
                DebugInspectionDecoder.memory(memory, false, 2, 0, 1).values().getFirst().value());
        assertThrows(
                IllegalStateException.class,
                () -> DebugInspectionDecoder.memory(memory, false, 1, 0, 1));
        assertThrows(
                IllegalStateException.class,
                () -> DebugInspectionDecoder.memory(memory, true, 0, 0, 1));
        var globals = new RuntimeConnection.Values(0, 1, 16, null, List.of());
        assertThrows(
                IllegalStateException.class,
                () -> DebugInspectionDecoder.memory(globals, false, 0, 0, 1));
        assertEquals(0, DebugInspectionDecoder.memory(globals, true, 0, 0, 1).values().size());
    }
}
