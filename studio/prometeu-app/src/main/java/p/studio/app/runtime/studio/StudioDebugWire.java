package p.studio.app.runtime.studio;

import java.util.Objects;
import p.studio.api.execution.DebugInspection.Step;
import p.studio.runtime.play.PlayProtocol.*;

/** Typed debugger requests on the authenticated Play control channel. */
final class StudioDebugWire {
    private StudioDebugWire() {}

    static DebugRequest mappings(long e, long s, int c) {
        return base(e).setMappings(page(s, c)).build();
    }

    static DebugRequest globals(long e, long s, int c) {
        return base(e).setGlobals(page(s, c)).build();
    }

    static DebugRequest breakpoints(long e, long s, int c) {
        return base(e).setBreakpoints(page(s, c)).build();
    }

    static DebugRequest frames(long e, long s, int c) {
        return base(e).setFrames(page(s, c)).build();
    }

    static DebugRequest stepFrame(long e) {
        return base(e).setStepFrame(Empty.getDefaultInstance()).build();
    }

    static DebugRequest stepSource(long e, Step step) {
        int mode =
                switch (Objects.requireNonNull(step)) {
                    case INTO -> 1;
                    case OVER -> 2;
                    case OUT -> 3;
                };
        return base(e).setStepSource(mode).build();
    }

    static DebugRequest breakpoint(long e, long pc, boolean enabled) {
        return base(e).setBreakpoint(
                        DebugBreakpointRequest.newBuilder().setPc(index(pc)).setEnabled(enabled))
                .build();
    }

    static DebugRequest locals(long e, long frame, long start, int count) {
        return base(e).setLocals(
                        DebugLocalsRequest.newBuilder()
                                .setFrame(index(frame))
                                .setStart(index(start))
                                .setCount(pageSize(count)))
                .build();
    }

    static DebugRequest write(
            long e, boolean local, long frame, long slot, String type, String value) {
        var w =
                DebugWriteRequest.newBuilder()
                        .setLocal(local)
                        .setFrame(index(frame))
                        .setSlot(index(slot));
        switch (type) {
            case "int32" -> w.setInt32Value(Integer.parseInt(value.strip()));
            case "int64" -> w.setInt64Value(Long.parseLong(value.strip()));
            case "float64" -> {
                double n = Double.parseDouble(value.strip());
                if (!Double.isFinite(n)) throw new IllegalArgumentException("Invalid float");
                w.setFloat64Value(n);
            }
            case "boolean" -> {
                if (!"true".equals(value) && !"false".equals(value))
                    throw new IllegalArgumentException("Invalid boolean");
                w.setBooleanValue(Boolean.parseBoolean(value));
            }
            default -> throw new IllegalArgumentException("Unsupported primitive");
        }
        return base(e).setWrite(w).build();
    }

    private static DebugRequest.Builder base(long e) {
        if (e == 0) throw new IllegalArgumentException("Invalid debug epoch");
        return DebugRequest.newBuilder().setEpoch(e);
    }

    private static DebugPageRequest page(long s, int c) {
        return DebugPageRequest.newBuilder().setStart(index(s)).setCount(pageSize(c)).build();
    }

    private static int index(long v) {
        if (v < 0 || v > 0xffff_ffffL) throw new IllegalArgumentException("Invalid debug index");
        return (int) v;
    }

    private static int pageSize(int c) {
        if (c < 1 || c > 128) throw new IllegalArgumentException("Invalid debug page size");
        return c;
    }
}
