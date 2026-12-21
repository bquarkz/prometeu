package p.studio.compiler.pbs;

import java.util.HashMap;
import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** ROM type names in asset documents are canonical. Import aliases belong to their source file. */
public final class PbsRomModels {
    private final Map<String, PbsAst.RomDecl> declarations = new HashMap<>();
    private final Map<FileId, Map<String, PbsAst.RomDecl>> bindings = new HashMap<>();

    public PbsRomModels(PbsAst.File ast, ReadOnlyList<PbsAst.TopDecl> supplemental) {
        this(ast, supplemental, () -> {});
    }

    public PbsRomModels(
            PbsAst.File ast, ReadOnlyList<PbsAst.TopDecl> supplemental, Runnable check) {
        for (var declaration : supplemental) {
            check.run();
            if (declaration instanceof PbsAst.TypeBindingDecl binding
                    && binding.declaration() instanceof PbsAst.RomDecl rom) {
                declarations.put(rom.name(), rom);
                bindings.computeIfAbsent(binding.span().getFileId(), ignored -> new HashMap<>())
                        .put(binding.name(), rom);
            } else if (declaration instanceof PbsAst.RomDecl rom) {
                declarations.put(rom.name(), rom);
            }
        }
        for (var declaration : ast.topDecls()) {
            check.run();
            if (declaration instanceof PbsAst.RomDecl rom) declarations.put(rom.name(), rom);
        }
    }

    /** A table key is a lexical ROM type name, including a local import alias. */
    public PbsAst.TypeRef tableKey(PbsAst.Expression expression) {
        if (!(expression instanceof PbsAst.IdentifierExpr id)) return null;
        var type = PbsAst.TypeRef.simple(id.name(), id.span());
        return resolve(type) == null ? null : type;
    }

    public PbsAst.RomDecl declared(String name) {
        return declarations.get(name);
    }

    public PbsAst.RomDecl resolve(PbsAst.TypeRef type) {
        if (type == null || type.kind() != PbsAst.TypeRefKind.SIMPLE || !type.arguments().isEmpty())
            return null;
        var local = bindings.get(type.span().getFileId());
        return local == null
                ? declared(type.name())
                : local.getOrDefault(type.name(), declared(type.name()));
    }
}
