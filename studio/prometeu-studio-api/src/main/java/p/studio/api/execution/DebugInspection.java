package p.studio.api.execution;

import java.util.List;
import java.util.Objects;

/** Read-only observations from one paused Play generation. */
public final class DebugInspection {
    private DebugInspection() {}

    public enum Step {
        INTO,
        OVER,
        OUT
    }

    public record Span(long fileId, long start, long end) {
        public Span {
            if (fileId < 0 || start < 0 || end < start)
                throw new IllegalArgumentException("Invalid span");
        }
    }

    public record Frame(
            long index,
            long function,
            String name,
            boolean nameTruncated,
            long pc,
            int slots,
            Span span,
            ExecutionDiagnostic.Excerpt source) {
        public Frame(
                long index,
                long function,
                String name,
                boolean nameTruncated,
                long pc,
                int slots,
                Span span) {
            this(index, function, name, nameTruncated, pc, slots, span, null);
        }

        public Frame {
            if (index < 0 || function < 0 || pc < 0 || slots < 0)
                throw new IllegalArgumentException("Invalid frame");
        }
    }

    public record Frames(int start, int requested, int limit, long total, List<Frame> values) {
        public Frames {
            if (start < 0 || requested < 1 || limit < 1 || total < 0)
                throw new IllegalArgumentException("Invalid frame page");
            values = List.copyOf(Objects.requireNonNull(values));
        }
    }

    public record Value(
            String type, String value, boolean truncated, String name, boolean editable) {
        public Value(String type, String value, boolean truncated) {
            this(type, value, truncated, null, false);
        }

        public Value(String type, String value, boolean truncated, String name) {
            this(type, value, truncated, name, false);
        }

        public Value {
            Objects.requireNonNull(type);
            Objects.requireNonNull(value);
        }
    }

    public record Memory(
            String domain, long frame, int start, int requested, int limit, List<Value> values) {
        public Memory {
            if (!"globals".equals(domain) && !"locals".equals(domain))
                throw new IllegalArgumentException("Invalid memory domain");
            if (frame < 0 || start < 0 || requested < 1 || limit < 1)
                throw new IllegalArgumentException("Invalid memory page");
            values = List.copyOf(Objects.requireNonNull(values));
        }
    }
}
