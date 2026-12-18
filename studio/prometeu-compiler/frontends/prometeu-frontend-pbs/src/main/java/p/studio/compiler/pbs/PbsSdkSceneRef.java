package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;

/** Identity of the SDK's opaque native scene reference. */
public final class PbsSdkSceneRef {
    private PbsSdkSceneRef() {}

    public static boolean isReference(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkSceneRef") != null;
    }
}
