package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import p.studio.compiler.pbs.PbsDocumentationTextBlockNormalizer;
import p.studio.compiler.pbs.PbsFieldDefaults;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.TopDeclSymbol;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.CallableSymbol;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Model;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialPresentation {
    private final PbsAst.File ast;
    private final ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls;
    private final Model model;
    private final PbsFlowTypeOps typeOps;
    private final UnaryOperator<PbsAst.TypeRef> expandAlias;
    private final PbsSourceTypeFormatter typeFormatter;

    PbsEditorialPresentation(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls,
            Model model,
            PbsFlowTypeOps typeOps,
            UnaryOperator<PbsAst.TypeRef> expandAlias) {
        this.ast = ast;
        this.editorialSupplementalTopDecls = editorialSupplementalTopDecls;
        this.model = model;
        this.typeOps = typeOps;
        this.expandAlias = expandAlias;
        this.typeFormatter = new PbsSourceTypeFormatter(model.contractTypes);
    }

    PbsEditorialResolvedSymbol symbolFromTopDecl(
            final TopDeclSymbol topDeclSymbol, final List<PbsEditorialSignature> signatures) {
        final PbsEditorialSymbolKind kind = symbolKind(topDeclSymbol.decl());
        final String detail =
                PbsMixins.isMixin(topDeclSymbol.decl())
                        ? "mixin " + topDeclSymbol.localName()
                        : signatures.isEmpty()
                                ? kind.name().toLowerCase(Locale.ROOT).replace('_', ' ')
                                : signatures.getFirst().label();
        return new PbsEditorialResolvedSymbol(
                topDeclSymbol.localName(),
                kind,
                detail,
                topDeclSymbol.origin(),
                signatures,
                documentationFromTopDecl(topDeclSymbol.decl()),
                PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                        attributesOf(topDeclSymbol.decl())),
                topDeclSymbol.decl().span());
    }

    PbsEditorialResolvedSymbol constructorSymbolFromTopDecl(
            final TopDeclSymbol topDeclSymbol, final List<PbsEditorialSignature> signatures) {
        final String detail =
                signatures.isEmpty() ? "constructor" : signatures.getFirst().label();
        return new PbsEditorialResolvedSymbol(
                topDeclSymbol.localName(),
                PbsEditorialSymbolKind.CONSTRUCTOR,
                detail,
                topDeclSymbol.origin(),
                signatures,
                documentationFromTopDecl(topDeclSymbol.decl()),
                PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                        attributesOf(topDeclSymbol.decl())),
                topDeclSymbol.decl().span());
    }

    String documentationFromCallables(final List<CallableSymbol> callables) {
        for (final var callable : callables) {
            if (!callable.documentation().isBlank()) {
                return callable.documentation();
            }
        }
        return "";
    }

    String documentationFromTopDecl(final PbsAst.TopDecl topDecl) {
        return documentationFromAttributes(attributesOf(topDecl));
    }

    private ReadOnlyList<PbsAst.Attribute> attributesOf(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            return functionDecl.attributes();
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return structDecl.attributes();
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return builtinTypeDecl.attributes();
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            return serviceDecl.attributes();
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return hostDecl.attributes();
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return contractDecl.attributes();
        }

        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return enumDecl.attributes();
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return errorDecl.attributes();
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl) {
            return constDecl.attributes();
        }
        return ReadOnlyList.empty();
    }

    String documentationFromAttributes(
            final ReadOnlyList<PbsAst.Attribute> attributes) {
        return PbsDocumentationTextBlockNormalizer.fromAttributes(attributes);
    }

    PbsEditorialCompletionCandidate callableCompletion(
            String label,
            PbsEditorialSymbolKind kind,
            String origin,
            List<PbsEditorialSignature> signatures) {
        var first = signatures.getFirst();
        return new PbsEditorialCompletionCandidate(
                label,
                kind,
                first.label(),
                origin,
                kind == PbsEditorialSymbolKind.METHOD
                        ? signatures.stream()
                                .map(PbsEditorialSignature::documentation)
                                .filter(documentation -> !documentation.isBlank())
                                .findFirst()
                                .orElse("")
                        : first.documentation(),
                signatures.stream()
                        .anyMatch(signature -> !signature.parameterLabels().isEmpty()),
                signatures);
    }

    PbsEditorialCompletionCandidate completionFromTopDecl(
            final TopDeclSymbol topDeclSymbol) {
        final List<PbsEditorialSignature> signatures =
                signaturesForTopDecl(topDeclSymbol.decl());
        final String detail =
                signatures.isEmpty()
                        ? symbolKind(topDeclSymbol.decl())
                                .name()
                                .toLowerCase(Locale.ROOT)
                                .replace('_', ' ')
                        : signatures.getFirst().label();
        return new PbsEditorialCompletionCandidate(
                topDeclSymbol.localName(),
                symbolKind(topDeclSymbol.decl()),
                detail,
                topDeclSymbol.origin(),
                documentationFromTopDecl(topDeclSymbol.decl()),
                signatures.isEmpty()
                        ? null
                        : signatures.stream()
                                .anyMatch(signature -> !signature.parameterLabels().isEmpty()),
                topDeclSymbol.decl() instanceof PbsAst.FunctionDecl ? signatures : List.of());
    }

    List<PbsEditorialSignature> signaturesForTopDecl(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            var name =
                    functionDecl.applicationOrigin() == null
                            ? functionDecl.name()
                            : functionDecl.applicationOrigin().display();
            return List.of(
                    signatureFromFunction(
                                    name,
                                    functionDecl.parameters(),
                                    functionDecl.returnKind(),
                                    functionDecl.returnType(),
                                    functionDecl.resultErrorType())
                            .withDocumentation(
                                    documentationFromAttributes(functionDecl.attributes()))
                            .withResource(
                                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                            functionDecl.attributes()),
                                    functionDecl.span()));
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl)
            return structDecl.methods().stream()
                    .filter(method ->
                            PbsSdkCollections.attribute(method.attributes(), "SdkPrivate")
                                    == null)
                    .map(method ->
                            signatureFromFunction(
                                            method.name(),
                                            method.parameters(),
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType())
                                    .withDocumentation(
                                            documentationFromAttributes(method.attributes()))
                                    .withResource(
                                            PbsDocumentationTextBlockNormalizer
                                                    .codeFromAttributes(method.attributes()),
                                            method.span()))
                    .toList();

        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            return serviceDecl.methods().stream()
                    .map(method ->
                            signatureFromFunction(
                                            method.name(),
                                            method.parameters(),
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType())
                                    .withDocumentation(
                                            documentationFromAttributes(method.attributes()))
                                    .withResource(
                                            PbsDocumentationTextBlockNormalizer
                                                    .codeFromAttributes(method.attributes()),
                                            method.span()))
                    .toList();
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return hostDecl.signatures().stream()
                    .map(signature ->
                            signatureFromFunction(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType())
                                    .withDocumentation(
                                            documentationFromAttributes(signature.attributes()))
                                    .withResource(
                                            PbsDocumentationTextBlockNormalizer
                                                    .codeFromAttributes(signature.attributes()),
                                            signature.span()))
                    .toList();
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return contractDecl.signatures().stream()
                    .map(signature ->
                            signatureFromFunction(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType())
                                    .withDocumentation(
                                            documentationFromAttributes(signature.attributes()))
                                    .withResource(
                                            PbsDocumentationTextBlockNormalizer
                                                    .codeFromAttributes(signature.attributes()),
                                            signature.span()))
                    .toList();
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return builtinTypeDecl.signatures().stream()
                    .map(signature ->
                            signatureFromFunction(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType())
                                    .withDocumentation(
                                            documentationFromAttributes(signature.attributes()))
                                    .withResource(
                                            PbsDocumentationTextBlockNormalizer
                                                    .codeFromAttributes(signature.attributes()),
                                            signature.span()))
                    .toList();
        }
        return List.of();
    }

    List<PbsEditorialSignature> constructorSignaturesForTopDecl(
            final PbsAst.TopDecl topDecl) {
        if (PbsMixins.isMixin(topDecl)) return List.of();
        if (!PbsStdlibConstruction.allowed(topDecl, ast, editorialSupplementalTopDecls))
            return List.of();
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            var display =
                    structDecl.applicationOrigin() == null
                            ? structDecl.name()
                            : structDecl.applicationOrigin().display();
            if (!structDecl.ctors().isEmpty()
                    && structDecl.attributes().stream()
                            .anyMatch(PbsAst.Attribute::trustedSdkOrigin)) {
                return structDecl.ctors().stream()
                        .map(ctor ->
                                withConstructorDocumentation(
                                        signatureFromCtor(display, ctor), structDecl))
                        .toList();
            }
            var fields =
                    structDecl.fields().stream()
                            .map(field ->
                                    field.name()
                                            + ": "
                                            + formatTypeRef(
                                                    expandAlias.apply(field.typeRef())))
                            .toList();
            var signatures = new ArrayList<PbsEditorialSignature>();
            if (!fields.isEmpty()
                    && PbsFieldDefaults.canConstructWithoutArguments(structDecl)) {
                signatures.add(
                        withConstructorDocumentation(
                                new PbsEditorialSignature(
                                        display, display + "()", List.of(), "unit"),
                                structDecl));
            }
            signatures.add(
                    withConstructorDocumentation(
                            new PbsEditorialSignature(
                                            display,
                                            display + "(" + String.join(", ", fields) + ")",
                                            fields,
                                            "unit")
                                    .withParameterTypes(
                                            structDecl.fields().stream()
                                                    .map(field ->
                                                            signatureParameterType(
                                                                    field.typeRef()))
                                                    .toList()),
                            structDecl));
            return List.copyOf(signatures);
        }
        return List.of();
    }

    PbsEditorialSignature withConstructorDocumentation(
            PbsEditorialSignature signature, PbsAst.StructDecl owner) {
        return signature
                .withDocumentation(documentationFromAttributes(owner.attributes()))
                .withResource(
                        PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                owner.attributes()),
                        owner.span());
    }

    List<PbsEditorialSignature> signaturesFromCallables(
            final List<CallableSymbol> callables) {
        if (callables == null || callables.isEmpty()) {
            return List.of();
        }
        final ArrayList<PbsEditorialSignature> signatures = new ArrayList<>(callables.size());
        for (final var callable : callables) {
            final ArrayList<String> parameterLabels =
                    new ArrayList<>(callable.parameters().size());
            for (final var parameter : callable.parameters()) {
                if (parameter.name() == null || parameter.name().isBlank()) {
                    parameterLabels.add(formatType(parameter.type()));
                } else {
                    parameterLabels.add(parameter.name() + ": " + formatType(parameter.type()));
                }
            }
            final String label =
                    callable.name()
                            + "("
                            + String.join(", ", parameterLabels)
                            + ") -> "
                            + formatType(callable.outputType());
            signatures.add(
                    new PbsEditorialSignature(
                                    callable.name(),
                                    label,
                                    parameterLabels,
                                    formatType(callable.outputType()),
                                    callable.documentation())
                            .withParameterTypes(callable.inputTypes())
                            .withReturnType(callable.outputType())
                            .withResource(callable.documentationCode(), callable.span()));
        }
        return List.copyOf(signatures);
    }

    PbsEditorialSignature signatureFromFunction(
            final String callableName,
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType) {
        final ArrayList<String> parameterLabels = new ArrayList<>(parameters.size());
        for (final var parameter : parameters) {
            parameterLabels.add(
                    parameter.name()
                            + ": "
                            + formatTypeRef(expandAlias.apply(parameter.typeRef())));
        }
        final String returnLabel =
                formatReturnType(
                        returnKind,
                        expandAlias.apply(returnType),
                        expandAlias.apply(resultErrorType));
        return new PbsEditorialSignature(
                        callableName,
                        callableName
                                + "("
                                + String.join(", ", parameterLabels)
                                + ") -> "
                                + returnLabel,
                        parameterLabels,
                        returnLabel)
                .withParameterTypes(
                        parameters.stream()
                                .map(parameter -> signatureParameterType(parameter.typeRef()))
                                .toList())
                .withReturnType(
                        typeOps.callableReturnType(
                                returnKind,
                                expandAlias.apply(returnType),
                                expandAlias.apply(resultErrorType),
                                model));
    }

    private TypeView signatureParameterType(PbsAst.TypeRef type) {
        return typeOps.typeFromTypeRef(expandAlias.apply(type), model, null);
    }

    PbsEditorialSignature signatureFromCtor(
            final String ownerTypeName, final PbsAst.CtorDecl ctorDecl) {
        final ArrayList<String> parameterLabels = new ArrayList<>(ctorDecl.parameters().size());
        for (final var parameter : ctorDecl.parameters()) {
            parameterLabels.add(
                    parameter.name()
                            + ": "
                            + formatTypeRef(expandAlias.apply(parameter.typeRef())));
        }
        return new PbsEditorialSignature(
                        ownerTypeName,
                        ownerTypeName + "(" + String.join(", ", parameterLabels) + ")",
                        parameterLabels,
                        "unit")
                .withParameterTypes(
                        ctorDecl.parameters().stream()
                                .map(parameter -> signatureParameterType(parameter.typeRef()))
                                .toList());
    }

    String formatCallableDetails(final List<CallableSymbol> callables) {
        if (callables == null || callables.isEmpty()) {
            return "";
        }
        return signaturesFromCallables(callables).getFirst().label();
    }

    String formatType(final TypeView type) {
        final String formatted = typeFormatter.format(type);
        return formatted == null ? "unknown" : formatted;
    }

    private String formatTypeRef(final PbsAst.TypeRef typeRef) {
        return typeFormatter.format(typeRef);
    }

    private String formatReturnType(
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType) {
        return typeFormatter.formatReturn(returnKind, returnType, resultErrorType);
    }

    PbsEditorialSignature signatureFromFnValue(String name, TypeView type) {
        var parameters = type.functionInputs().stream().map(this::formatType).toList();
        var output = formatType(type.functionOutput());
        var label = name + "(" + String.join(", ", parameters) + ") -> " + output;
        return new PbsEditorialSignature(name, label, parameters, output)
                .withParameterTypes(type.functionInputs());
    }

    PbsEditorialCompletionCandidate intrinsicMethodCompletion(
            String name, String origin, List<String> parameters, TypeView returnType) {
        var output = formatType(returnType);
        var label = name + "(" + String.join(", ", parameters) + ") -> " + output;
        return callableCompletion(
                name,
                PbsEditorialSymbolKind.METHOD,
                origin,
                List.of(
                        new PbsEditorialSignature(name, label, parameters, output)
                                .withReturnType(returnType)));
    }

    PbsEditorialSymbolKind symbolKind(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.RomDecl) {
            return PbsEditorialSymbolKind.STRUCT;
        }
        if (topDecl instanceof PbsAst.FunctionDecl) {
            return PbsEditorialSymbolKind.FUNCTION;
        }
        if (topDecl instanceof PbsAst.StructDecl) {
            return PbsEditorialSymbolKind.STRUCT;
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl) {
            return PbsEditorialSymbolKind.BUILTIN_TYPE;
        }
        if (topDecl instanceof PbsAst.ServiceDecl) {
            return PbsEditorialSymbolKind.SERVICE;
        }
        if (topDecl instanceof PbsAst.HostDecl) {
            return PbsEditorialSymbolKind.HOST;
        }
        if (topDecl instanceof PbsAst.ContractDecl) {
            return PbsEditorialSymbolKind.CONTRACT;
        }

        if (topDecl instanceof PbsAst.EnumDecl) {
            return PbsEditorialSymbolKind.ENUM;
        }
        if (topDecl instanceof PbsAst.ErrorDecl) {
            return PbsEditorialSymbolKind.ERROR;
        }
        if (topDecl instanceof PbsAst.GlobalDecl) {
            return PbsEditorialSymbolKind.GLOBAL;
        }
        if (topDecl instanceof PbsAst.ConstDecl) {
            return PbsEditorialSymbolKind.CONST;
        }
        throw new IllegalArgumentException(
                "Unsupported top declaration: " + topDecl.getClass().getSimpleName());
    }
}
