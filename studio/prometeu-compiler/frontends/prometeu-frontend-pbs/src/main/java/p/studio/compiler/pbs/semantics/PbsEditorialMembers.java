package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locations;
import static p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.topDeclName;
import static p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import p.studio.compiler.pbs.PbsDocumentationTextBlockNormalizer;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.ScopeState;
import p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.TopDeclSymbol;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialMembers {
    private final PbsAst.File ast;
    private final PbsEditorialDeclarationLocations declarationLocations;
    private final PbsEditorialSourceDeclarations sourceDeclarations;
    private final Model model;
    private final PbsEditorialPresentation presentation;
    private final Runnable check;

    PbsEditorialMembers(
            PbsAst.File ast,
            PbsEditorialDeclarationLocations declarationLocations,
            PbsEditorialSourceDeclarations sourceDeclarations,
            Model model,
            PbsEditorialPresentation presentation,
            Runnable check) {
        this.ast = ast;
        this.declarationLocations = declarationLocations;
        this.sourceDeclarations = sourceDeclarations;
        this.model = model;
        this.presentation = presentation;
        this.check = check;
    }

    private PbsEditorialSignature declaredMethodSignature(final PbsAst.FunctionDecl method) {
        return presentation.signatureFromFunction(
                method.name(),
                method.parameters(),
                method.returnKind(),
                method.returnType(),
                method.resultErrorType());
    }

    List<PbsEditorialCompletionCandidate> baseCompletions(final ScopeState scopeState) {
        final var previous = scopeState.implementation().previousImplementation();
        if (previous == null) return List.of();
        return declaredMethodCompletions(previous.methods(), previous.ownerName());
    }

    private List<PbsEditorialCompletionCandidate> declaredMethodCompletions(
            Iterable<PbsAst.FunctionDecl> methods, String origin) {
        var signaturesByName = new LinkedHashMap<String, List<PbsEditorialSignature>>();
        for (var method : methods) {
            check.run();
            var signature =
                    declaredMethodSignature(method)
                            .withDocumentation(
                                    presentation.documentationFromAttributes(method.attributes()));
            signaturesByName
                    .computeIfAbsent(method.name(), ignored -> new ArrayList<>())
                    .add(signature);
        }
        return signaturesByName.entrySet().stream()
                .map(entry ->
                        presentation.callableCompletion(
                                entry.getKey(),
                                PbsEditorialSymbolKind.METHOD,
                                origin,
                                entry.getValue()))
                .toList();
    }

    Optional<PbsEditorialResolvedSymbol> baseMemberHover(
            final String name, final ScopeState scopeState) {
        final var previous = scopeState.implementation().previousImplementation();
        if (previous == null) return Optional.empty();
        final var methods =
                previous.methods().stream()
                        .filter(method -> method.name().equals(name))
                        .toList();
        if (methods.isEmpty()) return Optional.empty();
        final var signatures = methods.stream().map(this::declaredMethodSignature).toList();
        return Optional.of(
                new PbsEditorialResolvedSymbol(
                        name,
                        PbsEditorialSymbolKind.METHOD,
                        signatures.getFirst().label(),
                        previous.ownerName(),
                        signatures,
                        presentation.documentationFromAttributes(methods.getFirst().attributes())));
    }

    List<PbsEditorialCompletionCandidate> memberCompletions(
            final TypeView receiverType) {
        return memberCompletions(receiverType, false);
    }

    private String memberOrigin(TypeView receiver, Span declaration) {
        if (declaration == null) return receiver.name();
        var symbol = sourceDeclarations.resolveTopDeclSymbol(receiver.name());
        if (symbol != null
                && symbol.decl() instanceof PbsAst.StructDecl s
                && s.composition() != null)
            return s.composition().memberOrigins().getOrDefault(declaration, receiver.name());
        return receiver.name();
    }

    private boolean privateHelper(TypeView receiver, String name) {
        var symbol = sourceDeclarations.topLevelSymbols().get(receiver.name());
        if (symbol == null) symbol = sourceDeclarations.importedSymbols().get(receiver.name());
        if (symbol == null) symbol = sourceDeclarations.supplementalSymbols().get(receiver.name());
        return symbol != null
                && symbol.decl() instanceof PbsAst.StructDecl owner
                && owner.methods().stream()
                        .anyMatch(m -> m.name().equals(name) && PbsMixins.privateMethod(m));
    }

    boolean visibleMember(TypeView receiverType, String name, boolean ownFields) {
        if (receiverType == null || receiverType.kind() == Kind.UNKNOWN) return false;
        if (receiverType.kind() != Kind.STRUCT) return true;
        if (model.isSdkPrivateMember(receiverType, name)) return false;
        if (!ownFields && privateHelper(receiverType, name)) return false;
        var symbolic = symbolicStruct(receiverType);
        if (symbolic != null) {
            var field =
                    symbolic.fields().stream().filter(f -> f.name().equals(name)).findFirst();
            if (field.isPresent()) return ownFields || field.get().isPublic();
        }
        var owner = model.structInfo(receiverType);
        var field = owner == null ? null : owner.fields().get(name);
        return field == null || ownFields || field.isPublic();
    }

    List<PbsEditorialCompletionCandidate> memberCompletions(
            final TypeView receiverType, boolean ownFields) {
        if (receiverType == null) {
            return List.of();
        }
        final Map<String, PbsEditorialCompletionCandidate> completions = new LinkedHashMap<>();
        var symbolic = symbolicStruct(receiverType);
        if (symbolic != null) {
            for (var field : symbolic.fields())
                if (ownFields || field.isPublic())
                    completions.put(
                            field.name(),
                            new PbsEditorialCompletionCandidate(
                                    field.name(),
                                    PbsEditorialSymbolKind.FIELD,
                                    field.typeRef().surface(),
                                    symbolic.name()));
            var visibleMethods =
                    symbolic.methods().stream()
                            .filter(method ->
                                    PbsSdkCollections.attribute(
                                                            method.attributes(), "SdkPrivate")
                                                    == null
                                            && (ownFields || !PbsMixins.privateMethod(method)))
                            .toList();
            for (var method : declaredMethodCompletions(visibleMethods, symbolic.name()))
                completions.put(method.label(), method);
            return List.copyOf(completions.values());
        }
        if (receiverType.kind() == Kind.ARRAY) {
            return List.of(
                    new PbsEditorialCompletionCandidate(
                            "length", PbsEditorialSymbolKind.FIELD, "long", "array"),
                    presentation.intrinsicMethodCompletion(
                            "clear", "array", List.of("index: int | long"), TypeView.unit()));
        }
        if (receiverType.kind() == Kind.OPTIONAL) {
            return List.of(
                    presentation.intrinsicMethodCompletion(
                            "hasSome", "optional", List.of(), TypeView.bool()),
                    presentation.intrinsicMethodCompletion(
                            "hasNone", "optional", List.of(), TypeView.bool()));
        }
        if (receiverType.kind() == Kind.STRUCT) {
            final StructInfo structInfo = model.structInfo(receiverType);
            if (structInfo != null) {
                for (final var field : structInfo.fields().entrySet()) {
                    if (model.isSdkPrivateMember(receiverType, field.getKey())
                            || !ownFields && !field.getValue().isPublic()) continue;
                    completions.put(
                            field.getKey(),
                            new PbsEditorialCompletionCandidate(
                                    field.getKey(),
                                    PbsEditorialSymbolKind.FIELD,
                                    presentation.formatType(field.getValue().type()),
                                    receiverType.name()));
                }
                for (final var method : structInfo.methods().entrySet()) {
                    if (model.isSdkPrivateMember(receiverType, method.getKey())
                            || !ownFields && privateHelper(receiverType, method.getKey()))
                        continue;
                    completions.put(
                            method.getKey(),
                            presentation.callableCompletion(
                                    method.getKey(),
                                    PbsEditorialSymbolKind.METHOD,
                                    receiverType.name(),
                                    presentation.signaturesFromCallables(method.getValue())));
                }
            }
        } else if (receiverType.kind() == Kind.SERVICE
                || receiverType.kind() == Kind.CONTRACT) {
            var prefix = receiverType.name() + ".";
            model.serviceConstants.forEach((name, constant) -> {
                if (name.startsWith(prefix)
                        && !model.isSdkPrivateMember(receiverType, constant.name()))
                    completions.put(
                            constant.name(),
                            new PbsEditorialCompletionCandidate(
                                    constant.name(),
                                    PbsEditorialSymbolKind.CONST,
                                    presentation.formatType(model.constTypes.get(name)),
                                    receiverType.name(),
                                    Model.documentationFromAttributes(constant.attributes())));
            });
            final Map<String, List<CallableSymbol>> methods =
                    receiverType.kind() == Kind.SERVICE
                            ? Optional.ofNullable(model.services.get(receiverType.name()))
                                    .map(ServiceInfo::methods)
                                    .orElse(Map.of())
                            : Optional.ofNullable(model.contractInfo(receiverType))
                                    .map(ContractInfo::methods)
                                    .orElse(Map.of());
            for (final var method : methods.entrySet()) {
                if (model.isSdkPrivateMember(receiverType, method.getKey())) continue;
                completions.put(
                        method.getKey(),
                        presentation.callableCompletion(
                                method.getKey(),
                                PbsEditorialSymbolKind.METHOD,
                                receiverType.name(),
                                presentation.signaturesFromCallables(method.getValue())));
            }
        }
        return List.copyOf(completions.values());
    }

    private PbsAst.StructDecl symbolicStruct(TypeView receiver) {
        if (receiver == null || receiver.kind() != Kind.STRUCT) return null;
        return ast.topDecls().stream()
                .filter(d ->
                        d instanceof PbsAst.StructDecl s
                                && !s.typeParameters().isEmpty()
                                && s.name().equals(receiver.name()))
                .map(d -> (PbsAst.StructDecl) d)
                .findFirst()
                .orElse(null);
    }

    Optional<PbsEditorialResolvedSymbol> memberDeclarationHover(
            String name, int offset) {
        final var declaration = declarationLocations.declarationAt(offset);
        if (declaration == null) return Optional.empty();
        for (final var owner : ast.topDecls()) {
            if (!owner.span().contains(offset)) continue;
            if (owner instanceof PbsAst.FunctionDecl function
                    && function.name().equals(name)
                    && function.span().getStart() == declaration.getStart()
                    && function.span().getEnd() == declaration.getEnd()) {
                final var symbol = new TopDeclSymbol(name, function, "current module");
                return Optional.of(presentation.symbolFromTopDecl(symbol, presentation.signaturesForTopDecl(function)));
            }
            final ReadOnlyList<PbsAst.FunctionSignature> signatures =
                    switch (owner) {
                        case PbsAst.HostDecl host -> host.signatures();
                        case PbsAst.ContractDecl contract -> contract.signatures();
                        case PbsAst.BuiltinTypeDecl builtin -> builtin.signatures();
                        default -> ReadOnlyList.empty();
                    };
            for (final var signature : signatures) {
                if (!signature.name().equals(name) || !signature.span().contains(offset))
                    continue;
                final var label =
                        presentation.signatureFromFunction(
                                name,
                                signature.parameters(),
                                signature.returnKind(),
                                signature.returnType(),
                                signature.resultErrorType());
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                name,
                                PbsEditorialSymbolKind.METHOD,
                                label.label(),
                                topDeclName(owner),
                                List.of(label),
                                presentation.documentationFromAttributes(signature.attributes()),
                                PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                        signature.attributes()),
                                signature.span()));
            }
            final ReadOnlyList<PbsAst.FunctionDecl> methods =
                    switch (owner) {
                        case PbsAst.StructDecl struct -> struct.methods();
                        case PbsAst.ServiceDecl service -> service.methods();
                        default -> ReadOnlyList.empty();
                    };
            for (final var method : methods) {
                if (!method.name().equals(name) || !method.span().contains(offset)) continue;
                final var label =
                        presentation.signatureFromFunction(
                                name,
                                method.parameters(),
                                method.returnKind(),
                                method.returnType(),
                                method.resultErrorType());
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                name,
                                PbsEditorialSymbolKind.METHOD,
                                label.label(),
                                topDeclName(owner),
                                List.of(label),
                                presentation.documentationFromAttributes(method.attributes()),
                                PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                        method.attributes()),
                                method.span()));
            }
        }
        return Optional.empty();
    }

    Optional<PbsEditorialResolvedSymbol> resolveMemberHover(
            final TypeView receiverType, final String memberName) {
        if (receiverType == null) {
            return Optional.empty();
        }
        if (receiverType.kind() == Kind.ROM) {
            var rom = model.romModels.declared(receiverType.name());
            if (rom == null) return Optional.empty();
            var fields =
                    rom.fields().stream().filter(f -> f.name().equals(memberName)).toList();
            if (fields.size() != 1) return Optional.empty();
            var field = fields.getFirst();
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            memberName,
                            PbsEditorialSymbolKind.FIELD,
                            field.typeRef().surface(),
                            rom.name(),
                            List.of(),
                            "",
                            "",
                            field.span()));
        }
        var symbolic = symbolicStruct(receiverType);
        if (symbolic != null) {
            var field =
                    symbolic.fields().stream()
                            .filter(f -> f.name().equals(memberName))
                            .findFirst();
            if (field.isPresent())
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.FIELD,
                                field.get().typeRef().surface(),
                                symbolic.name(),
                                List.of(),
                                "",
                                "",
                                field.get().span()));
            var methods =
                    presentation.signaturesForTopDecl(symbolic).stream()
                            .filter(s -> s.label().startsWith(memberName + "("))
                            .toList();
            if (!methods.isEmpty())
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.METHOD,
                                methods.getFirst().label(),
                                symbolic.name(),
                                methods,
                                "",
                                "",
                                symbolic.methods().stream()
                                        .filter(method -> method.name().equals(memberName))
                                        .map(PbsAst.FunctionDecl::span)
                                        .findFirst()
                                        .orElse(null)));
        }
        if (receiverType.kind() == Kind.ARRAY || receiverType.kind() == Kind.OPTIONAL) {
            return memberCompletions(receiverType).stream()
                    .filter(item -> item.label().equals(memberName))
                    .findFirst()
                    .map(item ->
                            new PbsEditorialResolvedSymbol(
                                    item.label(),
                                    item.kind(),
                                    item.detail(),
                                    item.origin(),
                                    List.of(),
                                    ""));
        }
        if (receiverType.kind() == Kind.TYPE_REF
                && model.knownBuiltinTypeNames.contains(receiverType.name())) {
            final StructInfo builtin = model.structInfo(receiverType);
            final List<CallableSymbol> methods =
                    builtin == null ? null : builtin.methods().get(memberName);
            if (methods != null && !methods.isEmpty())
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.METHOD,
                                presentation.formatCallableDetails(methods),
                                receiverType.name(),
                                presentation.signaturesFromCallables(methods),
                                presentation.documentationFromCallables(methods),
                                methods.getFirst().documentationCode(),
                                methods.getFirst().span()));
        }
        if (receiverType.kind() == Kind.STRUCT) {
            final StructInfo structInfo = model.structInfo(receiverType);
            if (structInfo == null) {
                return Optional.empty();
            }
            final StructFieldInfo field = structInfo.fields().get(memberName);
            if (field != null) {
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.FIELD,
                                presentation.formatType(field.type()),
                                memberOrigin(
                                        receiverType,
                                        structFieldSpan(receiverType.name(), memberName)),
                                List.of(),
                                "",
                                "",
                                structFieldSpan(receiverType.name(), memberName)));
            }
            final List<CallableSymbol> methods = structInfo.methods().get(memberName);
            if (methods != null && !methods.isEmpty()) {
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.METHOD,
                                presentation.formatCallableDetails(methods),
                                memberOrigin(receiverType, methods.getFirst().span()),
                                presentation.signaturesFromCallables(methods),
                                presentation.documentationFromCallables(methods),
                                methods.getFirst().documentationCode(),
                                methods.getFirst().span()));
            }
        }
        if (receiverType.kind() == Kind.SERVICE || receiverType.kind() == Kind.CONTRACT) {
            var key = receiverType.name() + "." + memberName;
            var constant = model.serviceConstants.get(key);
            if (constant != null)
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.CONST,
                                presentation.formatType(model.constTypes.get(key)),
                                receiverType.name(),
                                List.of(),
                                Model.documentationFromAttributes(constant.attributes()),
                                "",
                                constant.span()));
            final Map<String, List<CallableSymbol>> methods =
                    receiverType.kind() == Kind.SERVICE
                            ? Optional.ofNullable(model.services.get(receiverType.name()))
                                    .map(ServiceInfo::methods)
                                    .orElse(Map.of())
                            : Optional.ofNullable(model.contractInfo(receiverType))
                                    .map(ContractInfo::methods)
                                    .orElse(Map.of());
            final List<CallableSymbol> signatures = methods.get(memberName);
            if (signatures != null && !signatures.isEmpty()) {
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.METHOD,
                                presentation.formatCallableDetails(signatures),
                                receiverType.name(),
                                presentation.signaturesFromCallables(signatures),
                                presentation.documentationFromCallables(signatures),
                                signatures.getFirst().documentationCode(),
                                signatures.getFirst().span()));
            }
        }
        return Optional.empty();
    }

    List<PbsEditorialLocation> resolveMemberDefinition(
            final TypeView receiverType, final String memberName) {
        if (receiverType == null) {
            return List.of();
        }
        if (receiverType.kind() == Kind.STRUCT) {
            final Span fieldSpan = structFieldSpan(receiverType.name(), memberName);
            if (fieldSpan != null) {
                return locations(fieldSpan);
            }
            final StructInfo structInfo = model.structInfo(receiverType);
            if (structInfo == null) {
                return List.of();
            }
            return callableLocations(structInfo.methods().get(memberName));
        }
        if (receiverType.kind() == Kind.SERVICE || receiverType.kind() == Kind.CONTRACT) {
            var constant = model.serviceConstants.get(receiverType.name() + "." + memberName);
            if (constant != null) return locations(constant.span());
            final Map<String, List<CallableSymbol>> methods =
                    receiverType.kind() == Kind.SERVICE
                            ? Optional.ofNullable(model.services.get(receiverType.name()))
                                    .map(ServiceInfo::methods)
                                    .orElse(Map.of())
                            : Optional.ofNullable(model.contractInfo(receiverType))
                                    .map(ContractInfo::methods)
                                    .orElse(Map.of());
            return callableLocations(methods.get(memberName));
        }
        return List.of();
    }

    private List<PbsEditorialLocation> callableLocations(final List<CallableSymbol> callables) {
        if (callables == null || callables.isEmpty()) {
            return List.of();
        }
        final ArrayList<Span> spans = new ArrayList<>();
        for (final var callable : callables) {
            spans.add(callable.span());
        }
        return locations(spans.toArray(Span[]::new));
    }

    private Span structFieldSpan(final String typeName, final String fieldName) {
        final TopDeclSymbol typeSymbol = sourceDeclarations.resolveTopDeclSymbol(typeName);
        if (typeSymbol == null) {
            return null;
        }
        if (typeSymbol.decl() instanceof PbsAst.StructDecl structDecl) {
            for (final var field : structDecl.fields()) {
                if (fieldName.equals(field.name())) {
                    return field.span();
                }
            }
        }
        if (typeSymbol.decl() instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            for (final var field : builtinTypeDecl.fields()) {
                if (fieldName.equals(field.name())) {
                    return field.span();
                }
            }
        }
        return null;
    }

    List<PbsEditorialSignature> resolveMemberSignatures(
            final TypeView receiverType, String memberName, boolean[] incomplete) {
        if (receiverType == null || receiverType.kind() == Kind.UNKNOWN) return List.of();
        if (receiverType.name() != null && model.sourceBindings != null) {
            var declarations =
                    model
                            .sourceBindings
                            .declarations()
                            .getOrDefault(receiverType.name(), List.of())
                            .stream()
                            .filter(decl -> decl instanceof PbsAst.StructDecl)
                            .map(decl -> (PbsAst.StructDecl) decl)
                            .toList();
            if (declarations.size() > 1) {
                incomplete[0] = true;
                return declarations.stream()
                        .flatMap(decl -> decl.methods().stream())
                        .filter(method -> method.name().equals(memberName))
                        .filter(method ->
                                PbsSdkCollections.attribute(method.attributes(), "SdkPrivate")
                                                == null
                                        && !PbsMixins.privateMethod(method))
                        .map(method ->
                                presentation.signatureFromFunction(
                                                method.name(),
                                                method.parameters(),
                                                method.returnKind(),
                                                method.returnType(),
                                                method.resultErrorType())
                                        .withDocumentation(
                                                presentation.documentationFromAttributes(
                                                        method.attributes()))
                                        .withResource(
                                                PbsDocumentationTextBlockNormalizer
                                                        .codeFromAttributes(
                                                                method.attributes()),
                                                method.span()))
                        .distinct()
                        .toList();
            }
        }
        if (!visibleMember(receiverType, memberName, false)) return List.of();
        if (receiverType.kind() == Kind.ARRAY || receiverType.kind() == Kind.OPTIONAL)
            return memberCompletions(receiverType, false).stream()
                    .filter(member -> member.label().equals(memberName))
                    .flatMap(member -> member.signatures().stream())
                    .toList();
        return resolveMemberHover(receiverType, memberName)
                .map(PbsEditorialResolvedSymbol::signatures)
                .orElse(List.of());
    }
}
