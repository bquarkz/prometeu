package p.studio.compiler.services;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsTypeDependencies {
    private PbsTypeDependencies() {}

    public static void visit(
            PbsAst.TopDecl root,
            BiFunction<PbsAst.TopDecl, String, ? extends List<PbsAst.TopDecl>> resolve,
            Consumer<PbsAst.TopDecl> admit,
            Runnable check) {
        var pending = new ArrayDeque<PbsAst.TopDecl>();
        var visited = new HashSet<Span>();
        pending.add(root);
        while (!pending.isEmpty()) {
            check.run();
            var owner = pending.removeFirst();
            if (!visited.add(owner.span())) continue;
            var names = new ArrayDeque<String>();
            collectReferencedTypeNames(owner, names);
            while (!names.isEmpty()) {
                check.run();
                var candidates = resolve.apply(owner, names.removeFirst());
                if (candidates == null) continue;
                for (var candidate : candidates) {
                    check.run();
                    if (!isTypeDecl(candidate)) continue;
                    admit.accept(candidate);
                    pending.add(candidate);
                }
            }
        }
    }

    public static void collectReferencedTypeNames(
            final PbsAst.TopDecl topDecl, final ArrayDeque<String> sink) {
        if (topDecl instanceof PbsAst.RomDecl rom) {
            rom.fields().forEach(field -> collectReferencedTypeNames(field.typeRef(), sink));
            return;
        }
        if (topDecl instanceof PbsAst.ImplementsDecl implementation) {
            collectReferencedTypeNames(implementation.contractType(), sink);
            sink.add(implementation.ownerName());
            implementation.methods().forEach(m -> collectReferencedTypeNames(m, sink));
            return;
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            for (final var field : structDecl.fields()) {
                collectReferencedTypeNames(field.typeRef(), sink);
            }
            for (final var method : structDecl.methods()) {
                collectReferencedTypeNames(method, sink);
            }
            for (final var ctor : structDecl.ctors()) {
                for (final var parameter : ctor.parameters()) {
                    collectReferencedTypeNames(parameter.typeRef(), sink);
                }
            }
            return;
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            for (final var field : builtinTypeDecl.fields()) {
                collectReferencedTypeNames(field.typeRef(), sink);
            }
            for (final var signature : builtinTypeDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            for (final var method : serviceDecl.methods()) {
                collectReferencedTypeNames(method, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            for (final var signature : hostDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            for (final var signature : contractDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }

        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            collectReferencedTypeNames(functionDecl, sink);
            return;
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl && constDecl.explicitType() != null) {
            collectReferencedTypeNames(constDecl.explicitType(), sink);
            return;
        }
        if (topDecl instanceof PbsAst.GlobalDecl globalDecl && globalDecl.explicitType() != null) {
            collectReferencedTypeNames(globalDecl.explicitType(), sink);
        }
    }

    private static void collectReferencedTypeNames(
            final PbsAst.FunctionDecl functionDecl, final ArrayDeque<String> sink) {
        collectReferencedTypeNames(
                functionDecl.parameters(),
                functionDecl.returnType(),
                functionDecl.resultErrorType(),
                sink);
    }

    private static void collectReferencedTypeNames(
            final PbsAst.FunctionSignature functionSignature, final ArrayDeque<String> sink) {
        collectReferencedTypeNames(
                functionSignature.parameters(),
                functionSignature.returnType(),
                functionSignature.resultErrorType(),
                sink);
    }

    private static void collectReferencedTypeNames(
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType,
            final ArrayDeque<String> sink) {
        for (final var parameter : parameters) {
            collectReferencedTypeNames(parameter.typeRef(), sink);
        }
        collectReferencedTypeNames(returnType, sink);
        collectReferencedTypeNames(resultErrorType, sink);
    }

    private static void collectReferencedTypeNames(
            final PbsAst.TypeRef typeRef, final ArrayDeque<String> sink) {
        if (typeRef == null) {
            return;
        }
        for (var argument : typeRef.arguments()) collectReferencedTypeNames(argument, sink);
        switch (typeRef.kind()) {
            case SIMPLE -> {
                final var simpleName = typeRef.name();
                if (!isPrimitiveTypeName(simpleName)) {
                    sink.addLast(simpleName);
                }
            }
            case FN -> {
                collectReferencedTypeNames(typeRef.inner(), sink);
                for (var parameter : typeRef.fields())
                    collectReferencedTypeNames(parameter.typeRef(), sink);
            }
            case ARRAY, ROM_ARRAY, ROM_MAP, OPTIONAL, GROUP ->
                    collectReferencedTypeNames(typeRef.inner(), sink);
            case NAMED_TUPLE -> {
                for (final var field : typeRef.fields()) {
                    collectReferencedTypeNames(field.typeRef(), sink);
                }
            }
            case UNIT, SELF, ERROR -> {}
        }
    }

    private static boolean isPrimitiveTypeName(final String typeName) {
        return "long".equals(typeName)
                || "int".equals(typeName)
                || "float".equals(typeName)
                || "bool".equals(typeName)
                || "str".equals(typeName)
                || "unit".equals(typeName);
    }

    public static boolean isTypeDecl(final PbsAst.TopDecl topDecl) {
        return topDecl instanceof PbsAst.RomDecl
                || topDecl instanceof PbsAst.StructDecl
                || topDecl instanceof PbsAst.BuiltinTypeDecl
                || topDecl instanceof PbsAst.ServiceDecl
                || topDecl instanceof PbsAst.HostDecl
                || topDecl instanceof PbsAst.ContractDecl
                || topDecl instanceof PbsAst.EnumDecl
                || topDecl instanceof PbsAst.ErrorDecl;
    }
}
