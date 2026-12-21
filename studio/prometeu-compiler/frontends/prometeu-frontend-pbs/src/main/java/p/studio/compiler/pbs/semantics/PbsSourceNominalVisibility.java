package p.studio.compiler.pbs.semantics;

import java.util.HashSet;
import java.util.Set;
import p.studio.compiler.pbs.PbsIntrinsicTypes;
import p.studio.compiler.pbs.PbsPrimitiveTypes;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsTypeTraversal;
import p.studio.compiler.services.PbsTypeDependencies;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.utilities.structures.ReadOnlyList;

/** Names that are actually bound in a source file, independent of supporting type metadata. */
public final class PbsSourceNominalVisibility {
    private PbsSourceNominalVisibility() {}

    public static Set<String> visibleNames(
            PbsAst.File file, ReadOnlyList<PbsAst.TopDecl> supplemental) {
        var result = new HashSet<String>();
        for (var declaration : file.topDecls()) {
            var name = name(declaration);
            if (name != null) result.add(name);
        }
        for (var declaration : supplemental) {
            if (declaration instanceof PbsAst.TypeBindingDecl binding
                    && PbsTypeDependencies.isTypeDecl(binding.declaration())
                    && binding.span().getFileId().equals(file.span().getFileId()))
                result.add(binding.name());
        }
        return Set.copyOf(result);
    }

    public static boolean isPrimitive(String name) {
        return PbsPrimitiveTypes.contains(name);
    }

    public static void validate(
            PbsAst.File file,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            DiagnosticSink diagnostics,
            Runnable check) {
        var visible = visibleNames(file, supplemental);
        for (var declaration : file.topDecls()) {
            check.run();
            var genericNames = new HashSet<String>();
            if (declaration instanceof PbsAst.StructDecl s)
                s.typeParameters().forEach(p -> genericNames.add(p.name()));
            if (declaration instanceof PbsAst.ContractDecl c)
                c.typeParameters().forEach(p -> genericNames.add(p.name()));
            if (declaration instanceof PbsAst.FunctionDecl f)
                f.typeParameters().forEach(p -> genericNames.add(p.name()));
            if (declaration instanceof PbsAst.ImplementsDecl i)
                i.typeParameters().forEach(p -> genericNames.add(p.name()));
            PbsTypeTraversal.visit(
                    declaration,
                    type ->
                            validateType(
                                    type, declaration, genericNames, visible, diagnostics, check));
        }
    }

    private static void validateType(
            PbsAst.TypeRef type,
            PbsAst.TopDecl owner,
            Set<String> genericNames,
            Set<String> visible,
            DiagnosticSink diagnostics,
            Runnable check) {
        if (type == null) return;
        check.run();
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE
                && type.name() != null
                && !isPrimitive(type.name())
                && !PbsIntrinsicTypes.isAddressable(type)
                && !visible.contains(type.name())
                && !genericNames.contains(type.name())
                && !methodTypeParameter(owner, type)) {
            Diagnostics.error(
                    diagnostics,
                    "E_SEM_UNRESOLVED_TYPE",
                    "Type is not declared or imported: " + type.name(),
                    type.span());
        }
        for (var argument : type.arguments())
            validateType(argument, owner, genericNames, visible, diagnostics, check);
        if (type.inner() != null)
            validateType(type.inner(), owner, genericNames, visible, diagnostics, check);
        for (var field : type.fields())
            validateType(field.typeRef(), owner, genericNames, visible, diagnostics, check);
    }

    private static boolean methodTypeParameter(PbsAst.TopDecl owner, PbsAst.TypeRef type) {
        if (owner instanceof PbsAst.StructDecl s)
            return s.methods().stream().anyMatch(f -> matches(f, type));
        if (owner instanceof PbsAst.ServiceDecl s)
            return s.methods().stream().anyMatch(f -> matches(f, type));
        if (owner instanceof PbsAst.ImplementsDecl i)
            return i.methods().stream().anyMatch(f -> matches(f, type));
        return false;
    }

    private static boolean matches(PbsAst.FunctionDecl function, PbsAst.TypeRef type) {
        return function.span().getFileId().equals(type.span().getFileId())
                && function.span().contains((int) type.span().getStart())
                && function.typeParameters().stream().anyMatch(p -> p.name().equals(type.name()));
    }

    private static String name(PbsAst.TopDecl decl) {
        return switch (decl) {
            case PbsAst.RomDecl d -> d.name();
            case PbsAst.StructDecl d -> d.name();
            case PbsAst.BuiltinTypeDecl d -> d.name();
            case PbsAst.ServiceDecl d -> d.name();
            case PbsAst.HostDecl d -> d.name();
            case PbsAst.ContractDecl d -> d.name();
            case PbsAst.EnumDecl d -> d.name();
            case PbsAst.ErrorDecl d -> d.name();
            default -> null;
        };
    }
}
