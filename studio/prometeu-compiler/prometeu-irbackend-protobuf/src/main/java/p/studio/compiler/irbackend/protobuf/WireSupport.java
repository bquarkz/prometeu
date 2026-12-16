package p.studio.compiler.irbackend.protobuf;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;

final class WireSupport {
    private WireSupport() {}

    static IRBackendWire.Span span(Span source) {
        var span = source == null ? Span.none() : source;
        require(span.getFileId() != null, "invalid span file id");
        require(
                span.getFileId().getId() != -1 || span.getFileId().isNone(),
                "noncanonical absent file id");
        var wire =
                IRBackendWire.Span.newBuilder()
                        .setFileId(span.getFileId().getId())
                        .setStart(span.getStart())
                        .setEnd(span.getEnd())
                        .build();
        decodeSpan(wire);
        return wire;
    }

    static Span decodeSpan(IRBackendWire.Span source) {
        require(source.hasFileId() && source.hasStart() && source.hasEnd(), "missing span field");
        if (source.getFileId() == -1) {
            require(source.getStart() == 0 && source.getEnd() == 0, "invalid absent span");
            return Span.none();
        }
        require(
                source.getFileId() >= 0
                        && source.getStart() >= 0
                        && source.getEnd() >= source.getStart(),
                "invalid source span");
        return new Span(new FileId(source.getFileId()), source.getStart(), source.getEnd());
    }

    static ModuleId module(int id) {
        require(id >= -1, "invalid module id");
        return id == -1 ? ModuleId.none() : new ModuleId(id);
    }

    static FileId file(int id) {
        require(id >= -1, "invalid file id");
        return id == -1 ? FileId.none() : new FileId(id);
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
