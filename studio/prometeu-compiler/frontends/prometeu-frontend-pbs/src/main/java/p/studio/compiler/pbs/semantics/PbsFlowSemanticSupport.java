package p.studio.compiler.pbs.semantics;

import java.util.*;
import java.util.IdentityHashMap;
import java.util.function.BiConsumer;
import lombok.experimental.UtilityClass;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsDocumentationTextBlockNormalizer;
import p.studio.compiler.pbs.PbsInstantiationBudget;
import p.studio.compiler.pbs.PbsRomModels;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.PbsSdkSceneRef;
import p.studio.compiler.pbs.PbsTypeSubstitution;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

@UtilityClass
final class PbsFlowSemanticSupport {
    record ExprResult(
            TypeView type,
            List<CallableSymbol> callables,
            boolean methodTarget,
            boolean discardableResult) {
        static ExprResult type(final TypeView type) {
            return type(type, false);
        }

        private static ExprResult type(final TypeView type, final boolean discardableResult) {
            if (type.kind() == Kind.FN)
                return new ExprResult(
                        type,
                        List.of(
                                new CallableSymbol(
                                        "Fn",
                                        List.of(),
                                        type.functionInputs(),
                                        type.functionOutput(),
                                        Span.none(),
                                        null,
                                        "",
                                        false)),
                        false,
                        discardableResult);
            return new ExprResult(type, List.of(), false, discardableResult);
        }

        static ExprResult callables(
                final List<CallableSymbol> callables, final boolean methodTarget) {
            return new ExprResult(TypeView.unknown(), List.copyOf(callables), methodTarget, false);
        }
    }

    enum ExprUse {
        VALUE,
        CALL_TARGET,
        APPLY_TARGET,
        ASSIGN_TARGET
    }

    enum Kind {
        UNKNOWN,
        UNIT,
        INT,
        LONG,
        FLOAT,
        BOOL,
        STR,
        STRUCT,
        SERVICE,
        CONTRACT,
        FN,
        ENUM,
        ERROR,
        OPTIONAL,
        ARRAY,
        ROM_ARRAY,
        ROM_MAP,
        ROM_TABLE,
        RESULT,
        TUPLE,
        TYPE_REF,
        ROM,
        ADDRESSABLE,
        ASSET_NAMESPACE
    }

    record TupleField(String label, TypeView type) {}

    record TypeView(
            Kind kind,
            String name,
            List<TupleField> tupleFields,
            TypeView inner,
            TypeView errorType,
            List<TypeView> functionInputs,
            TypeView functionOutput,
            String nominalIdentity,
            PbsAst.TypeRef sourceType,
            Set<String> implementers) {
        TypeView(
                Kind kind,
                String name,
                List<TupleField> tupleFields,
                TypeView inner,
                TypeView errorType,
                List<TypeView> functionInputs,
                TypeView functionOutput) {
            this(
                    kind,
                    name,
                    tupleFields,
                    inner,
                    errorType,
                    functionInputs,
                    functionOutput,
                    null,
                    null,
                    Set.of());
        }

        static TypeView romTable() {
            return new TypeView(
                    Kind.ROM_TABLE, "rom_table", List.of(), null, null, List.of(), null);
        }

        static TypeView rom(String name) {
            return new TypeView(Kind.ROM, name, List.of(), null, null, List.of(), null);
        }

        static TypeView unknown() {
            return new TypeView(Kind.UNKNOWN, null, List.of(), null, null, List.of(), null);
        }

        static TypeView unit() {
            return new TypeView(Kind.UNIT, "unit", List.of(), null, null, List.of(), null);
        }

        static TypeView intType() {
            return new TypeView(Kind.INT, "int", List.of(), null, null, List.of(), null);
        }

        static TypeView longType() {
            return new TypeView(Kind.LONG, "long", List.of(), null, null, List.of(), null);
        }

        static TypeView floatType() {
            return new TypeView(Kind.FLOAT, "float", List.of(), null, null, List.of(), null);
        }

        static TypeView bool() {
            return new TypeView(Kind.BOOL, "bool", List.of(), null, null, List.of(), null);
        }

        static TypeView str() {
            return new TypeView(Kind.STR, "str", List.of(), null, null, List.of(), null);
        }

        static TypeView struct(final String name) {
            return new TypeView(Kind.STRUCT, name, List.of(), null, null, List.of(), null);
        }

        static TypeView service(final String name) {
            return new TypeView(Kind.SERVICE, name, List.of(), null, null, List.of(), null);
        }

        static TypeView contract(final String name) {
            return new TypeView(Kind.CONTRACT, name, List.of(), null, null, List.of(), null);
        }

        static TypeView function(
                final String name, final List<TypeView> inputTypes, final TypeView outputType) {
            return new TypeView(
                    Kind.FN, name, List.of(), null, null, List.copyOf(inputTypes), outputType);
        }

        static TypeView enumType(final String name) {
            return new TypeView(Kind.ENUM, name, List.of(), null, null, List.of(), null);
        }

        static TypeView error(final String name) {
            return new TypeView(Kind.ERROR, name, List.of(), null, null, List.of(), null);
        }

        static TypeView romArray(final TypeView inner) {
            return new TypeView(
                    Kind.ROM_ARRAY, "rom_array", List.of(), inner, null, List.of(), null);
        }

        static TypeView romMap(final TypeView inner) {
            return new TypeView(Kind.ROM_MAP, "rom_map", List.of(), inner, null, List.of(), null);
        }

        static TypeView array(final TypeView inner) {
            return new TypeView(Kind.ARRAY, "array", List.of(), inner, null, List.of(), null);
        }

        static TypeView optional(final TypeView inner) {
            return new TypeView(Kind.OPTIONAL, "optional", List.of(), inner, null, List.of(), null);
        }

        static TypeView result(final TypeView error, final TypeView payload) {
            return new TypeView(Kind.RESULT, "result", List.of(), payload, error, List.of(), null);
        }

        static TypeView tuple(final List<TupleField> fields) {
            return new TypeView(
                    Kind.TUPLE, "tuple", List.copyOf(fields), null, null, List.of(), null);
        }

        static TypeView typeRef(final String name) {
            return new TypeView(Kind.TYPE_REF, name, List.of(), null, null, List.of(), null);
        }

        static TypeView addressable(final String address) {
            return new TypeView(Kind.ADDRESSABLE, address, List.of(), null, null, List.of(), null);
        }

        static TypeView assetNamespace(final String path) {
            return new TypeView(Kind.ASSET_NAMESPACE, path, List.of(), null, null, List.of(), null);
        }
    }

    record CallableSymbol(
            String name,
            List<CallableParameter> parameters,
            List<TypeView> inputTypes,
            TypeView outputType,
            Span span,
            String documentation,
            String documentationCode,
            boolean discardableResult) {
        ExprResult callResult() {
            return ExprResult.type(outputType, discardableResult);
        }
    }

    record CallableParameter(String name, int order, TypeView type, Span span) {}

    record StructInfo(
            Map<String, StructFieldInfo> fields, Map<String, List<CallableSymbol>> methods) {}

    record StructFieldInfo(TypeView type, boolean isPublic, boolean isMutable) {}

    record ServiceInfo(Map<String, List<CallableSymbol>> methods) {}

    record ContractInfo(Map<String, List<CallableSymbol>> methods) {}

    static final class Model {
        BiConsumer<Span, Span> callableSelection;
        BiConsumer<Span, java.util.List<Span>> callableAmbiguity;
        PbsSourceBindings sourceBindings;
        java.util.Set<PbsRejectedTypeOccurrence> rejectedTypes = java.util.Set.of();
        FileId authoredFileId;

        void applySourceBindings(PbsSourceBindings bindings, PbsAst.File ast) {
            sourceBindings = bindings;
            authoredFileId = ast.span().getFileId();
            if (bindings == null) return;
            bindings.declarations()
                    .forEach((name, declarations) -> {
                        var functions =
                                declarations.stream()
                                        .filter(PbsAst.FunctionDecl.class::isInstance)
                                        .map(PbsAst.FunctionDecl.class::cast)
                                        .toList();
                        if (!functions.isEmpty()) {
                            var candidates = new java.util.ArrayList<CallableSymbol>();
                            var seen = new java.util.HashSet<Span>();
                            for (var function : functions) {
                                for (var callable :
                                        topLevelCallables.getOrDefault(
                                                function.name(), java.util.List.of()))
                                    if (callable.span().equals(function.span())
                                            && seen.add(callable.span())) candidates.add(callable);
                            }
                            if (!candidates.isEmpty()) topLevelCallables.put(name, candidates);
                        }
                        if (declarations.size() != 1) return;
                        var declaration = declarations.getFirst();
                        if (declaration instanceof PbsAst.GlobalDecl global
                                && global.explicitType() != null)
                            globalTypes.put(name, typeFrom(global.explicitType()));
                        if (declaration instanceof PbsAst.ConstDecl constant
                                && constant.explicitType() != null)
                            constTypes.put(name, typeFrom(constant.explicitType()));
                        if (declaration instanceof PbsAst.ServiceDecl
                                || declaration instanceof PbsAst.HostDecl
                                || declaration instanceof PbsAst.EnumDecl
                                || declaration instanceof PbsAst.ErrorDecl
                                || declaration instanceof PbsAst.BuiltinTypeDecl
                                || declaration instanceof PbsAst.StructDecl) {
                            var binding = new PbsAst.TypeBindingDecl(name, declaration, ast.span());
                            registerKnownTopDecl(binding);
                            ingestTopDecl(binding);
                        }
                    });
        }

        private Model(PbsRomModels romModels) {
            this.romModels = romModels;
        }

        PbsContractTypes contractTypes;

        boolean isSdkIndexedCollection(TypeView type) {
            return type != null
                    && PbsSdkCollections.isIndexedCollection(
                            contractTypes.declaration(
                                    type.sourceType() == null
                                            ? PbsAst.TypeRef.simple(type.name(), Span.none())
                                            : type.sourceType()));
        }

        boolean isSdkMap(TypeView type) {
            return type != null
                    && PbsSdkCollections.isMap(
                            contractTypes.declaration(
                                    type.sourceType() == null
                                            ? PbsAst.TypeRef.simple(type.name(), Span.none())
                                            : type.sourceType()));
        }

        boolean isSdkCollection(TypeView type) {
            return type != null
                    && PbsSdkCollections.isCollection(
                            contractTypes.declaration(
                                    type.sourceType() == null
                                            ? PbsAst.TypeRef.simple(type.name(), Span.none())
                                            : type.sourceType()));
        }

        boolean isSdkPrivateMember(TypeView type, String member) {
            if (type == null) return false;
            var declaration =
                    contractTypes.declaration(
                            type.sourceType() == null
                                    ? PbsAst.TypeRef.simple(type.name(), Span.none())
                                    : type.sourceType());
            if (declaration instanceof PbsAst.StructDecl owner)
                return owner.methods().stream()
                        .anyMatch(m ->
                                m.name().equals(member)
                                        && PbsSdkCollections.attribute(m.attributes(), "SdkPrivate")
                                                != null);
            if (declaration instanceof PbsAst.BuiltinTypeDecl owner)
                return owner.fields().stream()
                                .anyMatch(f ->
                                        f.name().equals(member)
                                                && PbsSdkCollections.attribute(
                                                                f.attributes(), "SdkPrivate")
                                                        != null)
                        || owner.signatures().stream()
                                .anyMatch(m ->
                                        m.name().equals(member)
                                                && PbsSdkCollections.attribute(
                                                                m.attributes(), "SdkPrivate")
                                                        != null);
            if (declaration instanceof PbsAst.ServiceDecl owner)
                return owner.methods().stream()
                                .anyMatch(m ->
                                        m.name().equals(member)
                                                && PbsSdkCollections.attribute(
                                                                m.attributes(), "SdkPrivate")
                                                        != null)
                        || owner.constants().stream()
                                .anyMatch(c ->
                                        c.name().equals(member)
                                                && PbsSdkCollections.attribute(
                                                                c.attributes(), "SdkPrivate")
                                                        != null);
            if (declaration instanceof PbsAst.ContractDecl owner)
                return owner.signatures().stream()
                        .anyMatch(m ->
                                m.name().equals(member)
                                        && PbsSdkCollections.attribute(m.attributes(), "SdkPrivate")
                                                != null);
            if (declaration instanceof PbsAst.HostDecl owner)
                return owner.signatures().stream()
                        .anyMatch(m ->
                                m.name().equals(member)
                                        && PbsSdkCollections.attribute(m.attributes(), "SdkPrivate")
                                                != null);
            return false;
        }

        final Set<Span> allowedFactoryOrigins = new HashSet<>();
        final Map<String, List<CallableSymbol>> topLevelCallables = new HashMap<>();
        final Map<String, StructInfo> structs = new HashMap<>();
        final Map<PbsAst.TopDecl, StructInfo> structsByDeclaration = new IdentityHashMap<>();

        StructInfo structInfo(TypeView type) {
            if (type == null) return null;
            if (type.sourceType() != null) {
                var declaration = contractTypes.declaration(type.sourceType());
                if (declaration != null) return structsByDeclaration.get(declaration);
            }
            return structs.get(type.name());
        }

        final Map<String, ServiceInfo> services = new HashMap<>();
        final Map<String, ContractInfo> contracts = new HashMap<>();
        final Map<String, Set<String>> enums = new HashMap<>();
        final Map<String, Set<String>> errors = new HashMap<>();
        final Map<String, TypeView> constTypes = new HashMap<>();
        final Map<String, PbsAst.ConstDecl> serviceConstants = new HashMap<>();
        final Map<String, TypeView> globalTypes = new HashMap<>();
        final Map<String, TypeView> serviceSingletons = new HashMap<>();
        final Set<String> knownBuiltinTypeNames = new HashSet<>();
        final Set<String> knownStructNames = new HashSet<>();
        final Set<String> knownServiceNames = new HashSet<>();
        final Set<String> knownContractNames = new HashSet<>();
        final Set<String> knownEnumNames = new HashSet<>();
        final Set<String> knownErrorNames = new HashSet<>();
        final PbsRomModels romModels;
        final Map<String, String> romAssets = new HashMap<>();
        final java.util.Set<String> integerAssetMembers = new java.util.HashSet<>();
        final Map<String, Integer> assetIdByAddress = new HashMap<>();
        final Set<String> assetNamespacePrefixes = new HashSet<>();

        static Model from(final PbsAst.File ast) {
            return from(
                    ast, ReadOnlyList.empty(), FESurfaceContext.empty(), DiagnosticSink.empty());
        }

        static Model from(
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final FESurfaceContext feSurfaceContext,
                final DiagnosticSink diagnostics) {
            return from(ast, supplementalTopDecls, feSurfaceContext, diagnostics, true, () -> {});
        }

        static Model from(
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final FESurfaceContext feSurfaceContext,
                final DiagnosticSink diagnostics,
                Runnable check) {
            return from(ast, supplementalTopDecls, feSurfaceContext, diagnostics, true, check);
        }

        static Model forMixinDefaults(
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final DiagnosticSink diagnostics) {
            return from(
                    ast,
                    supplementalTopDecls,
                    FESurfaceContext.empty(),
                    diagnostics,
                    false,
                    () -> {});
        }

        private static Model from(
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final FESurfaceContext feSurfaceContext,
                final DiagnosticSink diagnostics,
                final boolean validateContracts,
                final Runnable check) {
            check.run();
            final var model = new Model(new PbsRomModels(ast, supplementalTopDecls, check));
            model.contractTypes =
                    new PbsContractTypes(
                            ast,
                            supplementalTopDecls,
                            diagnostics,
                            new PbsInstantiationBudget(diagnostics),
                            check);
            if (validateContracts) model.contractTypes.validate(ast);
            for (var declaration : ast.topDecls())
                model.allowedFactoryOrigins.add(declaration.span());
            for (var declaration : supplementalTopDecls)
                if (declaration instanceof PbsAst.TypeBindingDecl binding
                        && binding.sameModule()
                        && binding.span().getFileId().equals(ast.span().getFileId()))
                    model.allowedFactoryOrigins.add(binding.declaration().span());
            for (final var topDecl : ast.topDecls()) {
                check.run();
                model.registerKnownTopDecl(topDecl);
            }
            for (final var topDecl : supplementalTopDecls) {
                check.run();
                model.registerKnownTopDecl(topDecl);
            }
            for (final var topDecl : ast.topDecls()) {
                check.run();
                model.ingestTopDecl(topDecl);
            }
            for (final var topDecl : supplementalTopDecls) {
                check.run();
                model.ingestTopDecl(topDecl);
            }
            for (var imported : ast.imports())
                for (var item : imported.items()) {
                    if (item.alias() == null
                            || item.alias().isBlank()
                            || !model.services.containsKey(item.name())) continue;
                    model.services.putIfAbsent(item.alias(), model.services.get(item.name()));
                    model.serviceSingletons.put(
                            item.alias(),
                            model.withIdentity(
                                    TypeView.service(item.alias()),
                                    PbsAst.TypeRef.simple(item.alias(), item.span())));
                }
            model.ingestAssetSurface(feSurfaceContext, diagnostics);
            return model;
        }

        ContractInfo contractInfo(TypeView type) {
            return contracts.get(
                    type.nominalIdentity() == null ? type.name() : type.nominalIdentity());
        }

        TypeView withIdentity(TypeView type, PbsAst.TypeRef reference) {
            if (contractTypes.declaration(reference) == null) return type;
            return new TypeView(
                    type.kind(),
                    type.name(),
                    type.tupleFields(),
                    type.inner(),
                    type.errorType(),
                    type.functionInputs(),
                    type.functionOutput(),
                    contractTypes.key(reference),
                    reference,
                    type.implementers());
        }

        boolean isGenericStruct(TypeView type) {
            return type.kind() == Kind.STRUCT
                    && type.sourceType() != null
                    && PbsContractTypes.applicationOrigin(
                                    contractTypes.declaration(type.sourceType()))
                            != null;
        }

        TypeView contractView(PbsAst.TypeRef reference) {
            var instance = contractTypes.resolve(reference);
            if (instance == null) return TypeView.unknown();
            if (!contracts.containsKey(instance.key())) {
                var methods = new HashMap<String, List<CallableSymbol>>();
                contracts.put(instance.key(), new ContractInfo(methods));
                for (var signature : instance.declaration().signatures())
                    methods.computeIfAbsent(signature.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType(),
                                            signature.span(),
                                            signature.attributes()));
            }
            return new TypeView(
                    Kind.CONTRACT,
                    contractTypes.display(reference),
                    List.of(),
                    null,
                    null,
                    List.of(),
                    null,
                    instance.key(),
                    reference,
                    contractTypes.implementers(reference));
        }

        boolean isOpaqueBuiltin(TypeView type) {
            if (type != null
                    && type.sourceType() != null
                    && PbsSdkSceneRef.isReference(contractTypes.declaration(type.sourceType())))
                return true;
            if (type == null || !knownBuiltinTypeNames.contains(type.name())) return false;
            if (type.sourceType() != null
                    && !(contractTypes.declaration(type.sourceType())
                            instanceof PbsAst.BuiltinTypeDecl)) return false;
            var declaration = structInfo(type);
            return declaration != null && declaration.fields().isEmpty();
        }

        private void registerKnownTopDecl(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.TypeBindingDecl binding) {
                registerKnownTopDecl(binding.declaration());
                if (binding.declaration() instanceof PbsAst.ContractDecl)
                    knownContractNames.add(binding.name());
                if (binding.declaration() instanceof PbsAst.StructDecl
                        || binding.declaration() instanceof PbsAst.BuiltinTypeDecl)
                    knownStructNames.add(binding.name());
                if (binding.declaration() instanceof PbsAst.BuiltinTypeDecl)
                    knownBuiltinTypeNames.add(binding.name());
                if (binding.declaration() instanceof PbsAst.ServiceDecl)
                    knownServiceNames.add(binding.name());
                if (binding.declaration() instanceof PbsAst.EnumDecl)
                    knownEnumNames.add(binding.name());
                if (binding.declaration() instanceof PbsAst.ErrorDecl)
                    knownErrorNames.add(binding.name());
                return;
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                knownStructNames.add(structDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                knownBuiltinTypeNames.add(builtinTypeDecl.name());
                knownStructNames.add(builtinTypeDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                knownServiceNames.add(serviceDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                knownServiceNames.add(hostDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                knownContractNames.add(contractDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                knownEnumNames.add(enumDecl.name());
                return;
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                knownErrorNames.add(errorDecl.name());
                return;
            }
        }

        private void ingestTopDecl(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.TypeBindingDecl binding) {
                ingestTopDecl(binding.declaration());
                if (binding.declaration() instanceof PbsAst.StructDecl s)
                    structs.put(binding.name(), structs.get(s.name()));
                if (binding.declaration() instanceof PbsAst.BuiltinTypeDecl b)
                    structs.put(binding.name(), structs.get(b.name()));
                if (binding.declaration() instanceof PbsAst.EnumDecl e)
                    enums.put(binding.name(), enums.get(e.name()));
                if (binding.declaration() instanceof PbsAst.ErrorDecl e)
                    errors.put(binding.name(), errors.get(e.name()));
                if (binding.declaration() instanceof PbsAst.ServiceDecl s) {
                    services.put(binding.name(), services.get(s.name()));
                    serviceSingletons.put(
                            binding.name(),
                            withIdentity(
                                    TypeView.service(binding.name()),
                                    PbsAst.TypeRef.simple(binding.name(), binding.span())));
                    for (var constant : s.constants()) {
                        var original = s.name() + "." + constant.name();
                        var alias = binding.name() + "." + constant.name();
                        constTypes.put(alias, constTypes.get(original));
                        serviceConstants.put(alias, constant);
                    }
                }
                if (binding.declaration() instanceof PbsAst.HostDecl h) {
                    services.put(binding.name(), services.get(h.name()));
                    serviceSingletons.put(binding.name(), TypeView.service(binding.name()));
                }
                return;
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                final var fields = new HashMap<String, StructFieldInfo>();
                for (final var field : structDecl.fields()) {
                    fields.put(
                            field.name(),
                            new StructFieldInfo(
                                    typeFrom(field.typeRef()),
                                    field.isPublic(),
                                    field.isMutable()));
                }
                final var methods = new HashMap<String, List<CallableSymbol>>();
                for (final var declaredMethod : structDecl.methods()) {
                    var method = PbsTypeSubstitution.forOwner(declaredMethod, structDecl.name());
                    methods.computeIfAbsent(method.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            method.name(),
                                            method.parameters(),
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType(),
                                            method.span(),
                                            method.attributes()));
                }
                var info = new StructInfo(fields, methods);
                structsByDeclaration.put(structDecl, info);
                structs.put(structDecl.name(), info);
                return;
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                final var fields = new HashMap<String, StructFieldInfo>();
                for (final var field : builtinTypeDecl.fields()) {
                    fields.put(
                            field.name(),
                            new StructFieldInfo(typeFrom(field.typeRef()), true, false));
                }
                final var methods = new HashMap<String, List<CallableSymbol>>();
                for (final var signature : builtinTypeDecl.signatures()) {
                    methods.computeIfAbsent(signature.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType(),
                                            signature.span(),
                                            signature.attributes()));
                }
                var info = new StructInfo(fields, methods);
                structsByDeclaration.put(builtinTypeDecl, info);
                structs.put(builtinTypeDecl.name(), info);
                return;
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                final var methods = new HashMap<String, List<CallableSymbol>>();
                for (final var declaredMethod : serviceDecl.methods()) {
                    var method = PbsTypeSubstitution.forOwner(declaredMethod, serviceDecl.name());
                    methods.computeIfAbsent(method.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            method.name(),
                                            method.parameters(),
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType(),
                                            method.span(),
                                            method.attributes()));
                }
                for (var constant : serviceDecl.constants()) {
                    var key = serviceDecl.name() + "." + constant.name();
                    constTypes.put(key, typeFrom(constant.explicitType()));
                    serviceConstants.put(key, constant);
                }
                services.put(serviceDecl.name(), new ServiceInfo(methods));
                serviceSingletons.put(
                        serviceDecl.name(),
                        withIdentity(
                                TypeView.service(serviceDecl.name()),
                                PbsAst.TypeRef.simple(serviceDecl.name(), serviceDecl.span())));
                return;
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                final var methods = new HashMap<String, List<CallableSymbol>>();
                for (final var signature : hostDecl.signatures()) {
                    methods.computeIfAbsent(signature.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType(),
                                            signature.span(),
                                            signature.attributes()));
                }
                // Host owners are value singletons with callable members, same access shape as
                // services.
                services.put(hostDecl.name(), new ServiceInfo(methods));
                serviceSingletons.put(hostDecl.name(), TypeView.service(hostDecl.name()));
                return;
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                if (!contractDecl.typeParameters().isEmpty()) return;
                final var methods = new HashMap<String, List<CallableSymbol>>();
                for (final var signature : contractDecl.signatures()) {
                    methods.computeIfAbsent(signature.name(), ignored -> new ArrayList<>())
                            .add(
                                    callableFrom(
                                            signature.name(),
                                            signature.parameters(),
                                            signature.returnKind(),
                                            signature.returnType(),
                                            signature.resultErrorType(),
                                            signature.span(),
                                            signature.attributes()));
                }
                contracts.put(contractDecl.name(), new ContractInfo(methods));
                return;
            }
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                topLevelCallables
                        .computeIfAbsent(functionDecl.name(), ignored -> new ArrayList<>())
                        .add(
                                callableFrom(
                                        functionDecl.name(),
                                        functionDecl.parameters(),
                                        functionDecl.returnKind(),
                                        functionDecl.returnType(),
                                        functionDecl.resultErrorType(),
                                        functionDecl.span(),
                                        functionDecl.attributes()));
                return;
            }

            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                final var cases = new HashSet<String>();
                for (final var enumCase : enumDecl.cases()) {
                    cases.add(enumCase.name());
                }
                enums.put(enumDecl.name(), cases);
                return;
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                errors.put(errorDecl.name(), new HashSet<>(errorDecl.cases().asList()));
                return;
            }
            if (topDecl instanceof PbsAst.ConstDecl constDecl && constDecl.explicitType() != null) {
                constTypes.put(constDecl.name(), typeFrom(constDecl.explicitType()));
                return;
            }
            if (topDecl instanceof PbsAst.GlobalDecl globalDecl
                    && globalDecl.explicitType() != null) {
                globalTypes.put(globalDecl.name(), typeFrom(globalDecl.explicitType()));
            }
        }

        private void ingestAssetSurface(
                final FESurfaceContext feSurfaceContext, final DiagnosticSink diagnostics) {
            final var effectiveSurfaceContext =
                    feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext;
            for (final var addressable : effectiveSurfaceContext.assets()) {
                if (addressable == null
                        || addressable.address().isBlank()
                        || !addressable.visibleToSource()) {
                    continue;
                }
                for (String address : addressable.sourceAddresses()) {
                    if (addressable.romModel() != null) {
                        romAssets.put(address, addressable.romModel());
                    }
                    assetIdByAddress.put(address, addressable.assetId());
                    registerAssetNamespaces(address);
                    for (String member : addressable.integerMembers().keySet())
                        integerAssetMembers.add(address + "/" + member);
                }
            }
            for (final var address : assetIdByAddress.keySet()) {
                for (final var prefix : namespacePrefixesOf(address)) {
                    if (assetIdByAddress.containsKey(prefix)) {
                        Diagnostics.error(
                                diagnostics,
                                PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                                "Asset surface collision: '%s' cannot be both terminal and namespace prefix"
                                        .formatted(prefix),
                                astSyntheticSpan());
                    }
                }
            }
        }

        boolean hasAssetNamespaceRoot() {
            return assetNamespacePrefixes.contains("assets")
                    || assetIdByAddress.containsKey("assets");
        }

        boolean isAssetNamespace(final String path) {
            return assetNamespacePrefixes.contains(path);
        }

        Integer resolveAssetId(final String address) {
            return assetIdByAddress.get(address);
        }

        private void registerAssetNamespaces(final String address) {
            for (final var prefix : namespacePrefixesOf(address)) {
                assetNamespacePrefixes.add(prefix);
            }
        }

        private List<String> namespacePrefixesOf(final String address) {
            final var segments = address.split("\\.");
            final var prefixes = new ArrayList<String>();
            if (segments.length <= 1) {
                return prefixes;
            }
            final var builder = new StringBuilder();
            for (int i = 0; i < segments.length - 1; i++) {
                if (segments[i] == null || segments[i].isBlank()) {
                    break;
                }
                if (builder.length() > 0) {
                    builder.append('.');
                }
                builder.append(segments[i]);
                prefixes.add(builder.toString());
            }
            return prefixes;
        }

        private Span astSyntheticSpan() {
            return Span.none();
        }

        private CallableSymbol callableFrom(
                final String name,
                final ReadOnlyList<PbsAst.Parameter> parameters,
                final PbsAst.ReturnKind returnKind,
                final PbsAst.TypeRef returnType,
                final PbsAst.TypeRef resultErrorType,
                final Span span,
                final ReadOnlyList<PbsAst.Attribute> attributes) {
            final var input = new ArrayList<TypeView>(parameters.size());
            final var semanticParameters = new ArrayList<CallableParameter>(parameters.size());
            for (int index = 0; index < parameters.size(); index += 1) {
                final var parameter = parameters.get(index);
                final var type = typeFrom(parameter.typeRef());
                input.add(type);
                semanticParameters.add(
                        new CallableParameter(parameter.name(), index, type, parameter.span()));
            }
            return new CallableSymbol(
                    name,
                    semanticParameters,
                    input,
                    callableReturn(returnKind, returnType, resultErrorType),
                    span,
                    documentationFromAttributes(attributes),
                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(attributes),
                    attributes.stream()
                            .anyMatch(a ->
                                    a.trustedSdkOrigin() && a.name().equals("DiscardableResult")));
        }

        static String documentationFromAttributes(final ReadOnlyList<PbsAst.Attribute> attributes) {
            return PbsDocumentationTextBlockNormalizer.fromAttributes(attributes);
        }

        private TypeView callableReturn(
                final PbsAst.ReturnKind returnKind,
                final PbsAst.TypeRef returnType,
                final PbsAst.TypeRef resultErrorType) {
            return switch (returnKind) {
                case INFERRED_UNIT, EXPLICIT_UNIT -> TypeView.unit();
                case PLAIN -> collapse(typeFrom(returnType));
                case RESULT ->
                        TypeView.result(typeFrom(resultErrorType), collapse(typeFrom(returnType)));
            };
        }

        private TypeView collapse(final TypeView type) {
            if (type.kind() == Kind.TUPLE && type.tupleFields().size() == 1) {
                return type.tupleFields().getFirst().type();
            }
            return type;
        }

        TypeView typeFrom(final PbsAst.TypeRef typeRef) {
            if (typeRef == null) {
                return TypeView.unit();
            }
            return switch (typeRef.kind()) {
                case UNIT -> TypeView.unit();
                case SELF, ERROR -> TypeView.unknown();
                case SIMPLE -> {
                    if (contractTypes.isContract(typeRef)) yield contractView(typeRef);
                    if ("long".equals(typeRef.name())) {
                        yield TypeView.longType();
                    }
                    if ("int".equals(typeRef.name())) {
                        yield TypeView.intType();
                    }
                    if ("float".equals(typeRef.name())) {
                        yield TypeView.floatType();
                    }
                    if ("bool".equals(typeRef.name())) {
                        yield TypeView.bool();
                    }
                    if ("str".equals(typeRef.name())) {
                        yield TypeView.str();
                    }
                    var rom = romModels.resolve(typeRef);
                    if (rom != null) yield TypeView.rom(rom.name());
                    if ("Addressable".equals(typeRef.name())) {
                        yield TypeView.addressable(typeRef.name());
                    }
                    if (structs.containsKey(typeRef.name())
                            || knownStructNames.contains(typeRef.name())) {
                        yield withIdentity(TypeView.struct(typeRef.name()), typeRef);
                    }
                    if (services.containsKey(typeRef.name())
                            || knownServiceNames.contains(typeRef.name())) {
                        yield withIdentity(TypeView.service(typeRef.name()), typeRef);
                    }
                    if (contracts.containsKey(typeRef.name())
                            || knownContractNames.contains(typeRef.name())) {
                        yield contractView(typeRef);
                    }
                    if (enums.containsKey(typeRef.name())
                            || knownEnumNames.contains(typeRef.name())) {
                        yield withIdentity(TypeView.enumType(typeRef.name()), typeRef);
                    }
                    if (errors.containsKey(typeRef.name())
                            || knownErrorNames.contains(typeRef.name())) {
                        yield withIdentity(TypeView.error(typeRef.name()), typeRef);
                    }
                    yield TypeView.unknown();
                }
                case FN ->
                        TypeView.function(
                                "Fn",
                                typeRef.fields().stream().map(f -> typeFrom(f.typeRef())).toList(),
                                collapse(typeFrom(typeRef.inner())));
                case ARRAY -> TypeView.array(typeFrom(typeRef.inner()));
                case ROM_ARRAY -> TypeView.romArray(typeFrom(typeRef.inner()));
                case ROM_TABLE -> TypeView.romTable();
                case ROM_MAP -> TypeView.romMap(typeFrom(typeRef.inner()));
                case OPTIONAL -> TypeView.optional(typeFrom(typeRef.inner()));
                case GROUP -> typeFrom(typeRef.inner());
                case NAMED_TUPLE -> {
                    final var fields = new ArrayList<TupleField>(typeRef.fields().size());
                    for (final var field : typeRef.fields()) {
                        fields.add(new TupleField(field.label(), typeFrom(field.typeRef())));
                    }
                    yield TypeView.tuple(fields);
                }
            };
        }
    }

    static final class Scope {
        private final Map<String, LocalSymbol> names = new HashMap<>();
        boolean rejectUnknown;

        record LocalSymbol(TypeView type, boolean mutable, boolean parameter) {}

        Scope copy() {
            final var scope = new Scope();
            scope.names.putAll(names);
            scope.rejectUnknown = rejectUnknown;
            return scope;
        }

        void bind(final String name, final TypeView type) {
            bind(name, type, true);
        }

        void bind(final String name, final TypeView type, final boolean mutable) {
            names.put(name, new LocalSymbol(type, mutable, false));
        }

        void bindParameter(final String name, final TypeView type) {
            names.put(name, new LocalSymbol(type, true, true));
        }

        TypeView resolve(final String name) {
            final var symbol = names.get(name);
            return symbol == null ? null : symbol.type();
        }

        boolean isMutable(final String name) {
            final var symbol = names.get(name);
            return symbol != null && symbol.mutable();
        }

        Map<String, LocalSymbol> entries() {
            return Map.copyOf(names);
        }
    }
}
