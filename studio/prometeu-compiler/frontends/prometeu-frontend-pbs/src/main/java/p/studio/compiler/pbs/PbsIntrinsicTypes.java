package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;

/** Type surfaces provided by the frontend rather than an imported module. */
public final class PbsIntrinsicTypes {
    private PbsIntrinsicTypes() {}

    public static boolean isAddressable(PbsAst.TypeRef type) {
        return type != null
                && type.kind() == PbsAst.TypeRefKind.SIMPLE
                && "Addressable".equals(type.name())
                && type.arguments().isEmpty();
    }
}
