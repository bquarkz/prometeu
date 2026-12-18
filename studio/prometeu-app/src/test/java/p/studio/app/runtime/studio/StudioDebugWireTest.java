package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class StudioDebugWireTest {
    @Test
    void writesOnlyWellFormedPrimitiveValues() {
        var write = StudioDebugWire.write(7, true, 2, 3, "int32", "-1");
        assertEquals(7, write.getEpoch());
        assertEquals(-1, write.getWrite().getInt32Value());
        assertEquals(3, write.getWrite().getSlot());
        assertThrows(
                IllegalArgumentException.class,
                () -> StudioDebugWire.write(1, true, 0, 0, "float64", "NaN"));
        assertThrows(
                IllegalArgumentException.class,
                () -> StudioDebugWire.write(1, true, 0, 0, "boolean", "yes"));
        assertThrows(
                IllegalArgumentException.class,
                () -> StudioDebugWire.write(1, true, 0, 0, "string", "x"));
    }

    @Test
    void localsRequestUsesTypedFieldsAndBounds() {
        var request = StudioDebugWire.locals(7, 2, 12, 128);
        assertEquals(7, request.getEpoch());
        assertEquals(2, request.getLocals().getFrame());
        assertEquals(12, request.getLocals().getStart());
        assertEquals(128, request.getLocals().getCount());
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.locals(0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.locals(1, 0, 0, 129));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.mappings(1, -1, 1));
    }
}
