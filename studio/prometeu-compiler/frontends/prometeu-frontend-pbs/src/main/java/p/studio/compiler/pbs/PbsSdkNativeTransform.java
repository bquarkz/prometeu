package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;

/** Trusted opt-in representation of Core's native-backed transform. */
public final class PbsSdkNativeTransform {
    private PbsSdkNativeTransform() {}

    public static boolean isTransform(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkNativeTransform") != null;
    }

    public static boolean isArena(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkNativeArena") != null;
    }

    public static boolean isLiveScene(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkNativeLiveScene") != null;
    }

    public static boolean isLiveBehaviour(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkNativeLiveBehaviour")
                        != null;
    }
}
