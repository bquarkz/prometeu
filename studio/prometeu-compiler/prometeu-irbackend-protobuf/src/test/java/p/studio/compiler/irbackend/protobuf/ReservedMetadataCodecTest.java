package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class ReservedMetadataCodecTest {
    @Test
    void preservesAllReservedSurfacesAndOptionalZero() {
        var span = new Span(new FileId(7), 3, 5);
        var host =
                new IRReservedMetadata.HostMethodBinding(
                        "owner",
                        "src",
                        "abi",
                        "func",
                        4,
                        0,
                        0,
                        true,
                        ReadOnlyList.from("cap"),
                        span);
        var hostAbsent =
                new IRReservedMetadata.HostMethodBinding(
                        "owner",
                        "other",
                        "abi",
                        "func",
                        0,
                        0,
                        null,
                        false,
                        ReadOnlyList.empty(),
                        Span.none());
        var field = new IRReservedMetadata.BuiltinFieldSurface("x", "int", 1, span);
        var intrinsic =
                new IRReservedMetadata.IntrinsicSurface("call", "target.call", 2, 1, 0, span);
        var type =
                new IRReservedMetadata.BuiltinTypeSurface(
                        "source",
                        "target",
                        1,
                        ReadOnlyList.from(field),
                        ReadOnlyList.from(intrinsic),
                        span);
        var constant =
                new IRReservedMetadata.BuiltinConstSurface("source", "target", "name", 3, span);
        var value =
                new IRReservedMetadata(
                        ReadOnlyList.from(host, hostAbsent),
                        ReadOnlyList.from(type),
                        ReadOnlyList.from(constant),
                        ReadOnlyList.from("other"));
        var wire = ReservedMetadataCodec.encode(value);
        var actual = ReservedMetadataCodec.decode(wire);
        assertEquals(wire, ReservedMetadataCodec.encode(actual));
        assertTrue(wire.getHostBindings(0).hasAssetParam());
        assertFalse(wire.getHostBindings(1).hasAssetParam());
    }
}
