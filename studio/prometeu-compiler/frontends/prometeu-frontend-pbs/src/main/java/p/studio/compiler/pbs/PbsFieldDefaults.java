package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst;

/** Rules for zero-argument positional construction of composed structs. */
public final class PbsFieldDefaults {
    private PbsFieldDefaults() {}

    public static boolean canConstructWithoutArguments(PbsAst.StructDecl declaration) {
        return declaration.fields().stream()
                .allMatch(field ->
                        field.isPublic() && field.isMutable() && field.defaultValue() != null);
    }
}
