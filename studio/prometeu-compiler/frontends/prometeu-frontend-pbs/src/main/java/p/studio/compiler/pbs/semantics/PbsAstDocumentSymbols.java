package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsAstDocumentSymbols {
    private static final PbsSourceTypeFormatter SOURCE_TYPES = new PbsSourceTypeFormatter();

    private PbsAstDocumentSymbols() {}

    static List<PbsEditorialDocumentSymbol> list(final PbsAst.File ast) {
        return list(ast, () -> {});
    }

    static List<PbsEditorialDocumentSymbol> list(final PbsAst.File ast, Runnable check) {
        check.run();
        if (ast == null || ast.topDecls() == null) {
            return List.of();
        }
        final ArrayList<PbsEditorialDocumentSymbol> symbols = new ArrayList<>();
        for (final PbsAst.TopDecl topDecl : ast.topDecls()) {
            check.run();
            symbolFor(topDecl, check).ifPresent(symbols::add);
        }
        return List.copyOf(symbols);
    }

    private static Optional<PbsEditorialDocumentSymbol> symbolFor(
            final PbsAst.TopDecl topDecl, Runnable check) {
        check.run();
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            if (!functionDecl.typeParameters().isEmpty())
                return namedSymbol(
                        functionDecl.name(),
                        PbsEditorialSymbolKind.FUNCTION,
                        parameterDetail(functionDecl.typeParameters())
                                + callableDetail(
                                        functionDecl.parameters(),
                                        functionDecl.returnKind(),
                                        functionDecl.returnType(),
                                        functionDecl.resultErrorType()),
                        functionDecl.span(),
                        List.of());
            return callableSymbol(
                    functionDecl.name(),
                    PbsEditorialSymbolKind.FUNCTION,
                    functionDecl.parameters(),
                    functionDecl.returnKind(),
                    functionDecl.returnType(),
                    functionDecl.resultErrorType(),
                    functionDecl.span());
        }
        if (topDecl instanceof PbsAst.RomDecl romDecl) {
            var fields = new ArrayList<PbsEditorialDocumentSymbol>();
            for (var field : romDecl.fields()) {
                check.run();
                namedSymbol(
                                field.name(),
                                PbsEditorialSymbolKind.FIELD,
                                formatTypeRef(field.typeRef()),
                                field.span(),
                                List.of())
                        .ifPresent(fields::add);
            }
            return namedSymbol(
                    romDecl.name(), PbsEditorialSymbolKind.STRUCT, "", romDecl.span(), fields);
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return structSymbol(structDecl, check);
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            var members = new ArrayList<>(methodSymbols(serviceDecl.methods(), check));
            for (var constant : serviceDecl.constants())
                symbolFor(constant, check).ifPresent(members::add);
            return namedSymbol(
                    serviceDecl.name(),
                    PbsEditorialSymbolKind.SERVICE,
                    "",
                    serviceDecl.span(),
                    List.copyOf(members));
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return namedSymbol(
                    contractDecl.name(),
                    PbsEditorialSymbolKind.CONTRACT,
                    "",
                    contractDecl.span(),
                    signatureSymbols(contractDecl.signatures(), check));
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return namedSymbol(
                    hostDecl.name(),
                    PbsEditorialSymbolKind.HOST,
                    "",
                    hostDecl.span(),
                    signatureSymbols(hostDecl.signatures(), check));
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return builtinTypeSymbol(builtinTypeDecl, check);
        }
        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return enumSymbol(enumDecl, check);
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return errorSymbol(errorDecl, check);
        }

        if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
            return namedSymbol(
                    globalDecl.name(),
                    PbsEditorialSymbolKind.GLOBAL,
                    formatTypeRef(globalDecl.explicitType()),
                    globalDecl.span(),
                    List.of());
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl) {
            return namedSymbol(
                    constDecl.name(),
                    PbsEditorialSymbolKind.CONST,
                    formatTypeRef(constDecl.explicitType()),
                    constDecl.span(),
                    List.of());
        }
        if (topDecl instanceof PbsAst.ImplementsDecl implementsDecl) {
            return namedSymbol(
                    implementsDecl.contractName(),
                    PbsEditorialSymbolKind.CONTRACT,
                    implementsDecl.ownerName() == null ? "" : implementsDecl.ownerName(),
                    implementsDecl.span(),
                    methodSymbols(implementsDecl.methods(), check));
        }
        return Optional.empty();
    }

    private static Optional<PbsEditorialDocumentSymbol> structSymbol(
            final PbsAst.StructDecl structDecl, Runnable check) {
        final ArrayList<PbsEditorialDocumentSymbol> children = new ArrayList<>();
        for (final PbsAst.StructField field : structDecl.fields()) {
            check.run();
            namedSymbol(
                            field.name(),
                            PbsEditorialSymbolKind.FIELD,
                            formatTypeRef(field.typeRef()),
                            field.span(),
                            List.of(),
                            field.isMutable())
                    .ifPresent(children::add);
        }
        for (final PbsAst.CtorDecl ctorDecl : structDecl.ctors()) {
            check.run();
            namedSymbol(
                            ctorDecl.name(),
                            PbsEditorialSymbolKind.CONSTRUCTOR,
                            ctorDetail(ctorDecl.parameters()),
                            ctorDecl.span(),
                            List.of())
                    .ifPresent(children::add);
        }
        children.addAll(methodSymbols(structDecl.methods(), check));
        return namedSymbol(
                structDecl.name(),
                PbsEditorialSymbolKind.STRUCT,
                parameterDetail(structDecl.typeParameters()),
                structDecl.span(),
                children);
    }

    private static String parameterDetail(ReadOnlyList<PbsAst.TypeParameter> parameters) {
        return parameters.isEmpty()
                ? ""
                : "<"
                        + parameters.stream()
                                .map(PbsAst.TypeParameter::name)
                                .collect(Collectors.joining(", "))
                        + ">";
    }

    private static Optional<PbsEditorialDocumentSymbol> builtinTypeSymbol(
            final PbsAst.BuiltinTypeDecl builtinTypeDecl, Runnable check) {
        final ArrayList<PbsEditorialDocumentSymbol> children = new ArrayList<>();
        for (final PbsAst.BuiltinFieldDecl field : builtinTypeDecl.fields()) {
            check.run();
            namedSymbol(
                            field.name(),
                            PbsEditorialSymbolKind.FIELD,
                            formatTypeRef(field.typeRef()),
                            field.span(),
                            List.of())
                    .ifPresent(children::add);
        }
        children.addAll(signatureSymbols(builtinTypeDecl.signatures(), check));
        return namedSymbol(
                builtinTypeDecl.name(),
                PbsEditorialSymbolKind.BUILTIN_TYPE,
                "",
                builtinTypeDecl.span(),
                children);
    }

    private static Optional<PbsEditorialDocumentSymbol> enumSymbol(
            final PbsAst.EnumDecl enumDecl, Runnable check) {
        final ArrayList<PbsEditorialDocumentSymbol> children = new ArrayList<>();
        for (final PbsAst.EnumCase enumCase : enumDecl.cases()) {
            check.run();
            final String detail =
                    enumCase.explicitValue() == null
                            ? ""
                            : String.valueOf(enumCase.explicitValue());
            namedSymbol(
                            enumCase.name(),
                            PbsEditorialSymbolKind.ENUM,
                            detail,
                            enumCase.span(),
                            List.of())
                    .ifPresent(children::add);
        }
        return namedSymbol(
                enumDecl.name(), PbsEditorialSymbolKind.ENUM, "", enumDecl.span(), children);
    }

    private static Optional<PbsEditorialDocumentSymbol> errorSymbol(
            final PbsAst.ErrorDecl errorDecl, Runnable check) {
        final ArrayList<PbsEditorialDocumentSymbol> children = new ArrayList<>();
        for (final String label : errorDecl.cases()) {
            check.run();
            namedSymbol(label, PbsEditorialSymbolKind.ERROR, "", errorDecl.span(), List.of())
                    .ifPresent(children::add);
        }
        return namedSymbol(
                errorDecl.name(), PbsEditorialSymbolKind.ERROR, "", errorDecl.span(), children);
    }

    private static List<PbsEditorialDocumentSymbol> methodSymbols(
            final ReadOnlyList<PbsAst.FunctionDecl> methods, Runnable check) {
        if (methods == null || methods.isEmpty()) {
            return List.of();
        }
        final ArrayList<PbsEditorialDocumentSymbol> symbols = new ArrayList<>();
        for (final PbsAst.FunctionDecl method : methods) {
            check.run();
            callableSymbol(
                            method.name(),
                            PbsEditorialSymbolKind.METHOD,
                            method.parameters(),
                            method.returnKind(),
                            method.returnType(),
                            method.resultErrorType(),
                            method.span())
                    .ifPresent(symbols::add);
        }
        return symbols;
    }

    private static List<PbsEditorialDocumentSymbol> signatureSymbols(
            final ReadOnlyList<PbsAst.FunctionSignature> signatures, Runnable check) {
        if (signatures == null || signatures.isEmpty()) {
            return List.of();
        }
        final ArrayList<PbsEditorialDocumentSymbol> symbols = new ArrayList<>();
        for (final PbsAst.FunctionSignature signature : signatures) {
            check.run();
            callableSymbol(
                            signature.name(),
                            PbsEditorialSymbolKind.METHOD,
                            signature.parameters(),
                            signature.returnKind(),
                            signature.returnType(),
                            signature.resultErrorType(),
                            signature.span())
                    .ifPresent(symbols::add);
        }
        return symbols;
    }

    private static Optional<PbsEditorialDocumentSymbol> callableSymbol(
            final String name,
            final PbsEditorialSymbolKind kind,
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType,
            final Span span) {
        return namedSymbol(
                name,
                kind,
                callableDetail(parameters, returnKind, returnType, resultErrorType),
                span,
                List.of());
    }

    private static Optional<PbsEditorialDocumentSymbol> namedSymbol(
            final String name,
            final PbsEditorialSymbolKind kind,
            final String detail,
            final Span span,
            final List<PbsEditorialDocumentSymbol> children) {
        return namedSymbol(name, kind, detail, span, children, false);
    }

    private static Optional<PbsEditorialDocumentSymbol> namedSymbol(
            String name,
            PbsEditorialSymbolKind kind,
            String detail,
            Span span,
            List<PbsEditorialDocumentSymbol> children,
            boolean mutable) {
        if (name == null || name.isBlank() || span == null || span.isNone()) {
            return Optional.empty();
        }
        return Optional.of(
                new PbsEditorialDocumentSymbol(name, kind, detail, span, children, mutable));
    }

    private static String callableDetail(
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType) {
        return "("
                + formatParameters(parameters)
                + ") -> "
                + formatReturn(returnKind, returnType, resultErrorType);
    }

    private static String ctorDetail(final ReadOnlyList<PbsAst.Parameter> parameters) {
        return "(" + formatParameters(parameters) + ")";
    }

    private static String formatParameters(final ReadOnlyList<PbsAst.Parameter> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return "";
        }
        final ArrayList<String> parts = new ArrayList<>(parameters.size());
        for (final PbsAst.Parameter parameter : parameters) {
            parts.add(parameter.name() + ": " + formatTypeRef(parameter.typeRef()));
        }
        return String.join(", ", parts);
    }

    private static String formatReturn(
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType) {
        return SOURCE_TYPES.formatReturn(returnKind, returnType, resultErrorType);
    }

    private static String formatTypeRef(final PbsAst.TypeRef typeRef) {
        return SOURCE_TYPES.format(typeRef);
    }
}
