package p.studio.compiler.source.tables;

import java.util.Objects;
import p.studio.compiler.source.identifiers.TypeSurfaceId;
import p.studio.utilities.structures.ReadOnlyList;

public record CallableShapeRef(
        ReadOnlyList<TypeSurfaceId> parameterTypeSurfaces, TypeSurfaceId outputTypeSurface) {
    public CallableShapeRef {
        parameterTypeSurfaces =
                parameterTypeSurfaces == null ? ReadOnlyList.empty() : parameterTypeSurfaces;
        outputTypeSurface = Objects.requireNonNull(outputTypeSurface, "outputTypeSurface");
    }
}
