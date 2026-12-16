package p.studio.app.runtime.studio;

import org.junit.jupiter.api.Test;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDebugWireTest {
    @Test void writesOnlyWellFormedPrimitiveValues() {
        assertArrayEquals(HexFormat.of().parseHex("09070000000000000001020000000300000001ffffffff00000000"),
                StudioDebugWire.write(7,true,2,3,"int32","-1"));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.write(1,true,0,0,"float64","NaN"));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.write(1,true,0,0,"boolean","yes"));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.write(1,true,0,0,"string","x"));
    }
    @Test void localsRequestUsesTheSharedLittleEndianLayoutAndBounds() {
        assertArrayEquals(HexFormat.of().parseHex("050700000000000000020000000c0000008000"),
                StudioDebugWire.locals(7, 2, 12, 128));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.locals(0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.locals(1, 0, 0, 129));
        assertThrows(IllegalArgumentException.class, () -> StudioDebugWire.mappings(1, -1, 1));
    }
}
