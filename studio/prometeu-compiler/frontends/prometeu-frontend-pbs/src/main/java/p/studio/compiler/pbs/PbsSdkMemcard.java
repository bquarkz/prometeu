package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;

/** Source identity of the installed SDK byte carrier; spelling alone grants no native layout. */
public final class PbsSdkMemcard {
    private PbsSdkMemcard() {}

    public static boolean isBuffer(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl struct
                && PbsSdkCollections.attribute(struct.attributes(), "SdkMemcardBuffer") != null;
    }
}
