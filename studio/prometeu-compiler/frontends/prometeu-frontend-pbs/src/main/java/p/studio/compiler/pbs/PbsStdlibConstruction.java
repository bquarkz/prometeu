package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.utilities.structures.ReadOnlyList;

/** Trusted declaration identity survives aliases/reexports; same-module admission is explicit. */
public final class PbsStdlibConstruction {
    private PbsStdlibConstruction() {}

    public static boolean factoryOnly(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && PbsSdkCollections.attribute(s.attributes(), "StdlibFactoryOnly") != null;
    }

    public static boolean allowed(
            PbsAst.TopDecl declaration,
            PbsAst.File file,
            ReadOnlyList<PbsAst.TopDecl> supplemental) {
        if (!factoryOnly(declaration)) return true;
        if (file.topDecls().stream().anyMatch(d -> d.span().equals(declaration.span())))
            return true;
        return supplemental.stream()
                .anyMatch(d ->
                        d instanceof PbsAst.TypeBindingDecl binding
                                && binding.sameModule()
                                && binding.span().getFileId().equals(file.span().getFileId())
                                && binding.declaration().span().equals(declaration.span()));
    }
}
