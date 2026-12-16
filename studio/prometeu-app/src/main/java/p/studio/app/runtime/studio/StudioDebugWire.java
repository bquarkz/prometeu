package p.studio.app.runtime.studio;

import java.nio.ByteBuffer;
import static p.studio.app.runtime.studio.StudioWire.little;

/** Payloads for debugger operations on the authenticated Play control channel. */
final class StudioDebugWire {
    private StudioDebugWire() { }

    static byte[] mappings(long epoch, long start, int count) { return page(1, epoch, start, count); }
    static byte[] globals(long epoch, long start, int count) { return page(4, epoch, start, count); }
    static byte[] breakpoints(long epoch, long start, int count) { return page(8, epoch, start, count); }
    static byte[] frames(long epoch, long start, int count) { return page(3, epoch, start, count); }
    static byte[] stepFrame(long epoch) { return prefix(6, epoch, 9).array(); }
    static byte[] stepSource(long epoch,p.studio.api.execution.DebugInspection.Step step) {
        int mode=switch(java.util.Objects.requireNonNull(step)){case INTO->1;case OVER->2;case OUT->3;};
        return prefix(7,epoch,10).put((byte)mode).array();
    }
    static byte[] breakpoint(long epoch, long pc, boolean enabled) {
        return prefix(2, epoch, 14).putInt(index(pc)).put((byte)(enabled ? 1 : 0)).array();
    }
    static byte[] locals(long epoch, long frame, long start, int count) {
        return prefix(5, epoch, 19).putInt(index(frame)).putInt(index(start)).putShort(pageSize(count)).array();
    }
    static byte[] write(long epoch, boolean local, long frame, long slot, String type, String value) {
        int kind; long bits;
        switch (type) {
            case "int32" -> { kind=1; bits=Integer.toUnsignedLong(Integer.parseInt(value.strip())); }
            case "int64" -> { kind=2; bits=Long.parseLong(value.strip()); }
            case "float64" -> { kind=3; double number=Double.parseDouble(value.strip()); if(!Double.isFinite(number))throw new IllegalArgumentException("Invalid float"); bits=Double.doubleToRawLongBits(number); }
            case "boolean" -> { kind=4; if(!"true".equals(value)&&!"false".equals(value))throw new IllegalArgumentException("Invalid boolean"); bits=Boolean.parseBoolean(value)?1:0; }
            default -> throw new IllegalArgumentException("Unsupported primitive");
        }
        return prefix(9,epoch,27).put((byte)(local?1:0)).putInt(index(frame)).putInt(index(slot)).put((byte)kind).putLong(bits).array();
    }
    private static byte[] page(int kind, long epoch, long start, int count) {
        return prefix(kind, epoch, 15).putInt(index(start)).putShort(pageSize(count)).array();
    }
    private static ByteBuffer prefix(int kind, long epoch, int length) {
        if (epoch == 0) throw new IllegalArgumentException("Invalid debug epoch");
        return little(length).put((byte)kind).putLong(epoch);
    }
    private static int index(long value) {
        if (value < 0 || value > 0xffff_ffffL) throw new IllegalArgumentException("Invalid debug index");
        return (int)value;
    }
    private static short pageSize(int count) {
        if (count < 1 || count > 128) throw new IllegalArgumentException("Invalid debug page size");
        return (short)count;
    }
}
