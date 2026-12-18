package p.studio.core.execution;

import java.util.ArrayList;
import p.studio.api.execution.DebugInspection;
import p.studio.core.runtime.RuntimeConnection;

/** Validates bounded observations before presenting them to Studio. */
final class DebugInspectionDecoder {
    private static long integer(long n, long max) {
        if (n < 0 || n > max) throw new IllegalStateException("Invalid inspection field");
        return n;
    }

    static DebugInspection.Frames frames(
            RuntimeConnection.DebugReply reply, int start, int requested) {
        if (!(reply instanceof RuntimeConnection.Frames x))
            throw new IllegalStateException("Invalid frame response");
        long total = integer(x.total(), Integer.MAX_VALUE);
        int limit = (int) integer(x.limit(), 128);
        if (x.start() != start
                || limit < 1
                || start > total
                || x.values().size() > Math.min(limit, requested)
                || x.values().size() > total - start)
            throw new IllegalStateException("Invalid frame page");
        var out = new ArrayList<DebugInspection.Frame>();
        for (var f : x.values()) {
            long index = integer(f.index(), Integer.MAX_VALUE),
                    function = integer(f.function(), 0xffff_ffffL),
                    pc = integer(f.pc(), 0xffff_ffffL);
            int slots = (int) integer(f.slots(), 131070);
            if (index != start + out.size()
                    || (f.name() == null && f.nameTruncated())
                    || (f.name() != null && f.name().codePointCount(0, f.name().length()) > 128))
                throw new IllegalStateException("Invalid frame");
            DebugInspection.Span span = null;
            if (f.span() != null) {
                var s = f.span();
                long file = integer(s.file(), 0xffff_ffffL),
                        from = integer(s.start(), 0xffff_ffffL),
                        to = integer(s.end(), 0xffff_ffffL);
                if (to < from) throw new IllegalStateException("Invalid span");
                span = new DebugInspection.Span(file, from, to);
            }
            out.add(
                    new DebugInspection.Frame(
                            index, function, f.name(), f.nameTruncated(), pc, slots, span));
        }
        return new DebugInspection.Frames(start, requested, limit, total, out);
    }

    static DebugInspection.Memory memory(
            RuntimeConnection.DebugReply reply,
            boolean globals,
            long frame,
            int start,
            int requested) {
        if (!(reply instanceof RuntimeConnection.Values x))
            throw new IllegalStateException("Invalid memory response");
        int limit = (int) integer(x.limit(), 128);
        if (x.start() != start
                || x.requested() != requested
                || limit < 1
                || x.values().size() > Math.min(limit, requested)
                || (globals ? x.frame() != null : (x.frame() == null || x.frame() != frame)))
            throw new IllegalStateException("Invalid memory page");
        var out = new ArrayList<DebugInspection.Value>();
        for (var v : x.values()) {
            if (v.type() == null
                    || v.type().length() > 64
                    || v.value() == null
                    || v.value().length() > 2048)
                throw new IllegalStateException("Invalid memory value");
            out.add(new DebugInspection.Value(v.type(), v.value(), v.truncated()));
        }
        return new DebugInspection.Memory(
                globals ? "globals" : "locals", frame, start, requested, limit, out);
    }

    static void written(RuntimeConnection.DebugReply reply, boolean local, long frame, int slot) {
        if (!(reply instanceof RuntimeConnection.Written x)
                || x.local() != local
                || x.frame() != frame
                || x.slot() != slot)
            throw new IllegalStateException("Invalid debug write confirmation");
    }
}
