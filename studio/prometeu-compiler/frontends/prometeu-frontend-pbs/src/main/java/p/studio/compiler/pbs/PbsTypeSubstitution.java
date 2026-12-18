package p.studio.compiler.pbs;

import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.utilities.structures.ReadOnlyList;

/** Resolves Self consistently in source signatures and executable metadata. */
public final class PbsTypeSubstitution {
    private PbsTypeSubstitution() {}

    public static PbsAst.TypeRef replaceSelf(PbsAst.TypeRef type, String owner) {
        if (type == null) return null;
        if (type.kind() == PbsAst.TypeRefKind.SELF)
            return PbsAst.TypeRef.simple(owner, type.span());
        if (type.kind() == PbsAst.TypeRefKind.FN)
            return PbsAst.TypeRef.function(
                    ReadOnlyList.wrap(
                            type.fields().stream()
                                    .map(f ->
                                            new PbsAst.NamedTypeField(
                                                    null,
                                                    replaceSelf(f.typeRef(), owner),
                                                    f.span()))
                                    .toList()),
                    replaceSelf(type.inner(), owner),
                    type.span());
        if (type.kind() == PbsAst.TypeRefKind.NAMED_TUPLE) {
            return PbsAst.TypeRef.namedTuple(
                    ReadOnlyList.wrap(
                            type.fields().stream()
                                    .map(field ->
                                            new PbsAst.NamedTypeField(
                                                    field.label(),
                                                    replaceSelf(field.typeRef(), owner),
                                                    field.span()))
                                    .toList()),
                    type.span());
        }
        if (type.inner() != null) {
            return new PbsAst.TypeRef(
                    type.kind(),
                    type.name(),
                    type.fields(),
                    replaceSelf(type.inner(), owner),
                    ReadOnlyList.wrap(
                            type.arguments().stream().map(t -> replaceSelf(t, owner)).toList()),
                    type.span());
        }
        if (!type.arguments().isEmpty())
            return new PbsAst.TypeRef(
                    type.kind(),
                    type.name(),
                    type.fields(),
                    null,
                    ReadOnlyList.wrap(
                            type.arguments().stream().map(t -> replaceSelf(t, owner)).toList()),
                    type.span());
        return type;
    }

    public static PbsAst.TypeRef substitute(
            PbsAst.TypeRef type, Map<String, PbsAst.TypeRef> bindings) {
        if (type == null) return null;
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE
                && type.arguments().isEmpty()
                && bindings.containsKey(type.name())) return bindings.get(type.name());
        return new PbsAst.TypeRef(
                type.kind(),
                type.name(),
                ReadOnlyList.wrap(
                        type.fields().stream()
                                .map(f ->
                                        new PbsAst.NamedTypeField(
                                                f.label(),
                                                substitute(f.typeRef(), bindings),
                                                f.span()))
                                .toList()),
                substitute(type.inner(), bindings),
                ReadOnlyList.wrap(
                        type.arguments().stream().map(t -> substitute(t, bindings)).toList()),
                type.span());
    }

    public static PbsAst.FunctionSignature substitute(
            PbsAst.FunctionSignature signature, Map<String, PbsAst.TypeRef> bindings) {
        return new PbsAst.FunctionSignature(
                signature.name(),
                ReadOnlyList.wrap(
                        signature.parameters().stream()
                                .map(p ->
                                        new PbsAst.Parameter(
                                                p.name(),
                                                substitute(p.typeRef(), bindings),
                                                p.span()))
                                .toList()),
                signature.returnKind(),
                substitute(signature.returnType(), bindings),
                substitute(signature.resultErrorType(), bindings),
                signature.attributes(),
                signature.span());
    }

    public static PbsAst.FunctionDecl forOwner(PbsAst.FunctionDecl function, String owner) {
        var parameters =
                ReadOnlyList.wrap(
                        function.parameters().stream()
                                .map(parameter ->
                                        new PbsAst.Parameter(
                                                parameter.name(),
                                                replaceSelf(parameter.typeRef(), owner),
                                                parameter.span()))
                                .toList());
        return new PbsAst.FunctionDecl(
                function.name(),
                parameters,
                function.returnKind(),
                replaceSelf(function.returnType(), owner),
                replaceSelf(function.resultErrorType(), owner),
                function.attributes(),
                function.lifecycleMarker(),
                function.body(),
                function.span());
    }
}
