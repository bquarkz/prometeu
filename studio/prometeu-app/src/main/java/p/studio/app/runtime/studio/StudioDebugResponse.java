package p.studio.app.runtime.studio;

import java.io.IOException;
import java.util.ArrayList;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.runtime.play.PlayProtocol.DebugResponse;
import p.studio.runtime.play.PlayProtocol.DebugSpan;

/** Converts transport messages to debugger observations owned by core. */
final class StudioDebugResponse {
    private StudioDebugResponse() {}

    private static long u(int n) {
        return Integer.toUnsignedLong(n);
    }

    private static RuntimeConnection.Span span(DebugSpan s) {
        return new RuntimeConnection.Span(u(s.getFile()), u(s.getStart()), u(s.getEnd()));
    }

    static RuntimeConnection.DebugReply decode(DebugResponse r) throws IOException {
        return switch (r.getResultCase()) {
            case MAPPINGS -> {
                var x = r.getMappings();
                var values = new ArrayList<RuntimeConnection.Mapping>();
                for (var m : x.getMappingsList()) {
                    if (!m.hasSpan()) throw new IOException("Missing mapping span");
                    values.add(new RuntimeConnection.Mapping(u(m.getPc()), span(m.getSpan())));
                }
                yield new RuntimeConnection.Mappings(u(x.getStart()), u(x.getLimit()), values);
            }
            case BREAKPOINTS -> {
                var x = r.getBreakpoints();
                yield new RuntimeConnection.Breakpoints(
                        u(x.getStart()),
                        u(x.getLimit()),
                        u(x.getTotal()),
                        x.getBreakpointsList().stream().map(StudioDebugResponse::u).toList());
            }
            case BREAKPOINT -> {
                var x = r.getBreakpoint();
                yield new RuntimeConnection.Breakpoint(u(x.getPc()), x.getEnabled());
            }
            case FRAMES -> {
                var x = r.getFrames();
                var values =
                        x.getFramesList().stream()
                                .map(f ->
                                        new RuntimeConnection.Frame(
                                                u(f.getIndex()),
                                                u(f.getFunction()),
                                                f.hasName() ? f.getName() : null,
                                                f.getNameTruncated(),
                                                u(f.getPc()),
                                                u(f.getSlots()),
                                                f.hasSpan() ? span(f.getSpan()) : null))
                                .toList();
                yield new RuntimeConnection.Frames(
                        u(x.getStart()), u(x.getTotal()), u(x.getLimit()), values);
            }
            case VALUES -> {
                var x = r.getValues();
                var values =
                        x.getValuesList().stream()
                                .map(v ->
                                        new RuntimeConnection.Value(
                                                v.getType(), v.getValue(), v.getTruncated()))
                                .toList();
                yield new RuntimeConnection.Values(
                        u(x.getStart()),
                        u(x.getRequested()),
                        u(x.getLimit()),
                        x.hasFrame() ? u(x.getFrame()) : null,
                        values);
            }
            case WRITTEN -> {
                var x = r.getWritten();
                yield new RuntimeConnection.Written(x.getLocal(), u(x.getFrame()), u(x.getSlot()));
            }
            case ACCEPTED -> new RuntimeConnection.Accepted();
            default -> throw new IOException("Missing debug response result");
        };
    }
}
