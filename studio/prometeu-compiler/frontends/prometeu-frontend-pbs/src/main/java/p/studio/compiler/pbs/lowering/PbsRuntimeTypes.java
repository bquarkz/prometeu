package p.studio.compiler.pbs.lowering;

import java.util.*;
import java.util.stream.Collectors;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.PbsRomModels;
import p.studio.compiler.pbs.PbsSdkMemcard;
import p.studio.compiler.pbs.PbsSdkSceneRef;
import p.studio.compiler.pbs.PbsServiceConstants;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

/** PBS-owned source identities and layouts; never inferred from slot widths. */
final class PbsRuntimeTypes {
    record ClosureBody(
            PbsAst.FunctionDecl function, java.util.List<PbsAst.NamedTypeField> captures) {}

    final java.util.List<ClosureBody> closureBodies = new ArrayList<>();
    final Map<String, java.util.List<PbsAst.NamedTypeField>> capturesByFunction = new HashMap<>();
    private final Span sourceScope;
    final Map<String, String> builtinNames;
    final Map<String, String> aliases = new HashMap<>();
    final Map<String, ReadOnlyList<PbsAst.BuiltinFieldDecl>> fields = new HashMap<>();
    final Map<String, PbsAst.ErrorDecl> errors = new LinkedHashMap<>();
    final Map<String, PbsAst.EnumDecl> enums = new HashMap<>();
    final Map<String, PbsAst.FunctionSignature> signatures = new HashMap<>();
    final Map<String, List<PbsAst.FunctionDecl>> functions = new HashMap<>();
    final Map<String, PbsAst.TypeRef> values = new HashMap<>();
    final Map<String, PbsAst.ConstDecl> constants = new HashMap<>();
    private final Map<String, IRRegistry.TypeDeclaration> used = new TreeMap<>();
    final Set<Span> allowedFactoryOrigins = new HashSet<>();
    final PbsRomModels romModels;
    final Map<String, PbsAst.StructDecl> structs = new LinkedHashMap<>();
    final Map<String, PbsAst.ContractDecl> contracts = new LinkedHashMap<>();
    final PbsContractTypes contractTypes;
    final Map<String, PbsAst.ServiceDecl> services = new LinkedHashMap<>();
    final List<PbsAst.ImplementsDecl> implementations = new ArrayList<>();
    final List<IRRegistry.Implementation> runtimeImplementations = new ArrayList<>();

    PbsRuntimeTypes(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            Map<String, String> builtins) {
        romModels = new PbsRomModels(ast, supplemental);
        sourceScope = ast.span();
        builtinNames = builtins;
        ast.topDecls().forEach(d -> allowedFactoryOrigins.add(d.span()));
        supplemental.forEach(d -> {
            if (d instanceof PbsAst.TypeBindingDecl b
                    && b.sameModule()
                    && b.span().getFileId().equals(ast.span().getFileId()))
                allowedFactoryOrigins.add(b.declaration().span());
        });
        contractTypes = new PbsContractTypes(ast, supplemental, DiagnosticSink.empty());
        for (var declaration : ast.topDecls())
            if (declaration instanceof PbsAst.ImplementsDecl implementation)
                implementations.add(implementation);
        var declarations = new ArrayList<>(ast.topDecls().asList());
        declarations.addAll(supplemental.asList());
        for (var decl : declarations) {
            if (decl instanceof PbsAst.TypeBindingDecl binding) decl = binding.declaration();
            if (decl instanceof PbsAst.StructDecl s) {
                structs.put(s.name(), s);
                for (var f : s.methods()) addSignature(s.name() + "." + f.name(), f);
            }
            if (decl instanceof PbsAst.ContractDecl c) contracts.put(c.name(), c);
            if (decl instanceof PbsAst.ServiceDecl s) services.put(s.name(), s);
            if (decl instanceof PbsAst.EnumDecl e) enums.put(e.name(), e);
            if (decl instanceof PbsAst.ErrorDecl e) errors.put(e.name(), e);
            if (decl instanceof PbsAst.ConstDecl c) values.put(c.name(), c.explicitType());
            if (decl instanceof PbsAst.GlobalDecl g) values.put(g.name(), g.explicitType());
            if (decl instanceof PbsAst.FunctionDecl f) {
                addSignature(f.name(), f);
                functions.computeIfAbsent(f.name(), ignored -> new ArrayList<>()).add(f);
            }
            if (decl instanceof PbsAst.ServiceDecl s)
                for (var f : s.methods()) addSignature(s.name() + "." + f.name(), f);
            if (decl instanceof PbsAst.BuiltinTypeDecl b) {
                fields.put(b.name(), b.fields());
                for (var attribute : b.attributes())
                    if (attribute.name().equals("BuiltinType"))
                        for (var argument : attribute.arguments())
                            if (argument.name().equals("name")
                                    && argument.value() instanceof PbsAst.AttributeStringValue name)
                                builtinNames.putIfAbsent(
                                        b.name(), PbsSourceNames.decodeString(name.value()));
                for (var f : b.signatures())
                    signatures.put(b.name() + "." + f.name() + "#" + f.parameters().size(), f);
            }
            if (decl instanceof PbsAst.HostDecl h)
                for (var f : h.signatures())
                    signatures.put(h.name() + "." + f.name() + "#" + f.parameters().size(), f);
        }
        constants.putAll(PbsServiceConstants.collect(ReadOnlyList.wrap(declarations)));
        constants.forEach((name, constant) -> values.put(name, constant.explicitType()));
        for (var imported : ast.imports())
            for (var item : imported.items()) {
                if (item.alias() == null || item.alias().isBlank()) continue;
                aliases.put(item.alias(), item.name());
                if (functions.containsKey(item.name()))
                    functions.put(item.alias(), functions.get(item.name()));
                if (structs.containsKey(item.name()))
                    structs.put(item.alias(), structs.get(item.name()));
                if (services.containsKey(item.name()))
                    services.put(item.alias(), services.get(item.name()));
                if (contracts.containsKey(item.name()))
                    contracts.put(item.alias(), contracts.get(item.name()));
            }
        for (var declaration : declarations)
            if (declaration instanceof PbsAst.TypeBindingDecl binding) {
                aliases.put(binding.name(), PbsGenericInstantiation.name(binding.declaration()));
                if (binding.declaration() instanceof PbsAst.StructDecl s)
                    structs.put(binding.name(), s);
                if (binding.declaration() instanceof PbsAst.BuiltinTypeDecl b)
                    fields.put(binding.name(), b.fields());
                if (binding.declaration() instanceof PbsAst.ServiceDecl s)
                    services.put(binding.name(), s);
                if (binding.declaration() instanceof PbsAst.ContractDecl c)
                    contracts.put(binding.name(), c);
            }
    }

    private void addSignature(String name, PbsAst.FunctionDecl f) {
        signatures.put(
                name + "#" + f.parameters().size(),
                new PbsAst.FunctionSignature(
                        f.name(),
                        f.parameters(),
                        f.returnKind(),
                        f.returnType(),
                        f.resultErrorType(),
                        f.attributes(),
                        f.span()));
    }

    PbsAst.TypeRef sourceType(String name) {
        return PbsAst.TypeRef.simple(name, sourceScope);
    }

    private PbsAst.TypeRef lexical(PbsAst.TypeRef type) {
        type = unwrap(type);
        return type != null && type.kind() == PbsAst.TypeRefKind.SIMPLE && type.span().isNone()
                ? sourceType(type.name())
                : type;
    }

    PbsAst.StructDecl struct(PbsAst.TypeRef type) {
        var declaration = contractTypes.declaration(lexical(type));
        return declaration instanceof PbsAst.StructDecl struct
                ? struct
                : declaration == null && type != null ? structs.get(type.name()) : null;
    }

    ReadOnlyList<PbsAst.BuiltinFieldDecl> builtinFields(PbsAst.TypeRef type) {
        if (type == null) return null;
        var declaration = contractTypes.declaration(lexical(type));
        if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) return builtin.fields();
        return declaration == null ? fields.get(type.name()) : null;
    }

    PbsAst.ServiceDecl service(PbsAst.TypeRef type) {
        var declaration = contractTypes.declaration(lexical(type));
        return declaration instanceof PbsAst.ServiceDecl service
                ? service
                : declaration == null && type != null ? services.get(type.name()) : null;
    }

    boolean isContract(PbsAst.TypeRef type) {
        return contractTypes.isContract(lexical(type));
    }

    PbsAst.ContractDecl contract(PbsAst.TypeRef type) {
        var instance = contractTypes.resolve(lexical(type));
        return instance == null ? null : instance.declaration();
    }

    String implementationCallableName(PbsAst.ImplementsDecl implementation, String method) {
        return contractTypes.implementationCallableName(implementation, method);
    }

    static PbsAst.TypeRef type(String name) {
        return PbsAst.TypeRef.simple(name, Span.none());
    }

    String canonical(PbsAst.TypeRef t) {
        if (t == null) return "void";
        if (t.kind() == PbsAst.TypeRefKind.GROUP) return canonical(t.inner());
        var declaration = contractTypes.declaration(lexical(t));
        if (declaration instanceof PbsAst.StructDecl || declaration instanceof PbsAst.ServiceDecl)
            return t.name();
        if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) {
            for (var attribute : builtin.attributes())
                if (attribute.name().equals("BuiltinType"))
                    for (var argument : attribute.arguments())
                        if (argument.name().equals("name")
                                && argument.value() instanceof PbsAst.AttributeStringValue name)
                            return PbsSourceNames.decodeString(name.value());
        }
        var name = aliases.getOrDefault(t.name(), t.name());
        return builtinNames.getOrDefault(name, name);
    }

    int slots(PbsAst.TypeRef t) {
        if (t == null || t.kind() == PbsAst.TypeRefKind.UNIT) return 0;
        if (t.kind() == PbsAst.TypeRefKind.GROUP) return slots(t.inner());
        if (t.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
            return t.fields().stream().mapToInt(f -> slots(f.typeRef())).sum();
        if (isContract(t)) return 2;
        return switch (canonical(t)) {
            case "vec2" -> 2;
            case "pixel" -> 3;
            default -> 1;
        };
    }

    static PbsAst.TypeRef unwrap(PbsAst.TypeRef t) {
        while (t != null && t.kind() == PbsAst.TypeRefKind.GROUP) t = t.inner();
        return t;
    }

    String key(PbsAst.TypeRef t) {
        t = lexical(t);
        if (t == null) return "void";
        if (t.kind() == PbsAst.TypeRefKind.FN)
            return "Fn("
                    + t.fields().stream()
                            .map(f -> key(f.typeRef()))
                            .collect(Collectors.joining(","))
                    + ")->"
                    + shapeKey(t.inner());
        if (t.kind() == PbsAst.TypeRefKind.ARRAY) return "array(" + key(t.inner()) + ")";
        if (t.kind() == PbsAst.TypeRefKind.ROM_ARRAY) return "rom_array(" + key(t.inner()) + ")";
        if (t.kind() == PbsAst.TypeRefKind.ROM_MAP) return "rom_map(str," + key(t.inner()) + ")";
        if (t.kind() == PbsAst.TypeRefKind.OPTIONAL) return "optional(" + key(t.inner()) + ")";
        if (t.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
            return "tuple("
                    + t.fields().stream()
                            .map(f -> key(f.typeRef()))
                            .reduce((a, b) -> a + "," + b)
                            .orElse("")
                    + ")";
        if (contractTypes.declaration(t) instanceof PbsAst.StructDecl s)
            return nominalKey("struct", s.span())
                    + (s.applicationOrigin() == null ? "" : ":" + s.applicationOrigin().key());
        if (contractTypes.declaration(t) instanceof PbsAst.ServiceDecl s)
            return nominalKey("struct", s.span());
        if (isContract(t)) {
            var nominal = nominalKey("contract", contractTypes.template(t).span());
            var origin = contractTypes.template(t).applicationOrigin();
            if (origin != null) return nominal + ":" + origin.key();
            return t.arguments().isEmpty() ? nominal : nominal + ":" + contractTypes.key(t);
        }
        if (contractTypes.declaration(t) instanceof PbsAst.ErrorDecl error)
            return nominalKey("error", error.span());
        return canonical(t);
    }

    String shapeKey(PbsAst.TypeRef type) {
        var t = lexical(type);
        if (t == null || t.kind() == PbsAst.TypeRefKind.UNIT) return "";
        if (t.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
            return t.fields().stream()
                    .map(field -> shapeKey(field.typeRef()))
                    .collect(Collectors.joining(","));
        return key(t);
    }

    private String nominalKey(String category, Span span) {
        return "pbs:" + category + ":file" + span.getFileId().getId() + ":" + span.getStart();
    }

    IRRegistry.TypeRef dynamic() {
        return builtin(0x15);
    }

    boolean identitySource(PbsAst.TypeRef type) {
        var t = unwrap(type);
        if (t == null) return false;
        if (PbsSdkSceneRef.isReference(contractTypes.declaration(t))) return false;
        return t.kind() == PbsAst.TypeRefKind.ARRAY
                || t.kind() == PbsAst.TypeRefKind.FN
                || contractTypes.declaration(t) instanceof PbsAst.StructDecl
                || contractTypes.declaration(t) instanceof PbsAst.ServiceDecl
                || isContract(t)
                || canonical(t).equals("Random");
    }

    IRRegistry.TypeRef arrayStorage() {
        var element = dynamic();
        var ref = new IRRegistry.TypeRef("pbs:array-storage");
        used.putIfAbsent(
                ref.declarationKey(),
                new IRRegistry.TypeDeclaration(ref, null, new IRRegistry.Array(element)));
        return ref;
    }

    IRRegistry.TypeRef memcardBufferStorage() {
        var ref = new IRRegistry.TypeRef("pbs:memcard-buffer");
        var element = builtin(0x10);
        used.putIfAbsent(
                ref.declarationKey(),
                new IRRegistry.TypeDeclaration(
                        ref, "MemcardBuffer", new IRRegistry.Array(element)));
        return ref;
    }

    IRRegistry.TypeRef builtin(int id) {
        var ref = IRRegistry.TypeRef.builtin(id);
        used.putIfAbsent(
                ref.declarationKey(),
                new IRRegistry.TypeDeclaration(ref, null, new IRRegistry.Builtin(id)));
        return ref;
    }

    IRRegistry.TypeRef holder(IRRegistry.TypeRef value) {
        var ref = new IRRegistry.TypeRef("pbs:default:" + value.declarationKey());
        used.putIfAbsent(
                ref.declarationKey(),
                new IRRegistry.TypeDeclaration(
                        ref,
                        null,
                        new IRRegistry.Struct(
                                ReadOnlyList.from(new IRRegistry.NamedType(value, "value")))));
        return ref;
    }

    IRRegistry.TypeRef registryType(PbsAst.TypeRef type) {
        var t = lexical(type);
        if (PbsSdkSceneRef.isReference(contractTypes.declaration(t))) return builtin(0x1C);
        if (PbsSdkMemcard.isBuffer(contractTypes.declaration(t))) return memcardBufferStorage();
        if (t.kind() == PbsAst.TypeRefKind.FN) {
            var ref = new IRRegistry.TypeRef("pbs:" + key(t));
            if (!used.containsKey(ref.declarationKey())) {
                var params = new ArrayList<IRRegistry.NamedType>();
                for (var input : t.fields())
                    for (var part : results(input.typeRef()))
                        params.add(new IRRegistry.NamedType(part, null));
                var signature =
                        new IRRegistry.Signature(
                                ReadOnlyList.wrap(params), ReadOnlyList.wrap(results(t.inner())));
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(ref, null, new IRRegistry.Fn(signature)));
            }
            return ref;
        }
        if (t.kind() == PbsAst.TypeRefKind.ROM_ARRAY)
            return builtin(romModels.resolve(t.inner()) == null ? 0x18 : 0x1A);
        if (t.kind() == PbsAst.TypeRefKind.ROM_TABLE) return builtin(0x1B);
        if (t.kind() == PbsAst.TypeRefKind.ROM_MAP)
            return builtin(romModels.resolve(t.inner()) == null ? 0x19 : 0x1B);
        if (t.kind() == PbsAst.TypeRefKind.ARRAY) return arrayStorage();
        if (t.kind() == PbsAst.TypeRefKind.OPTIONAL || t.kind() == PbsAst.TypeRefKind.NAMED_TUPLE) {
            var ref = new IRRegistry.TypeRef("pbs:value:" + key(t));
            if (!used.containsKey(ref.declarationKey())) {
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(ref, null, new IRRegistry.Struct(null)));
                var fields = new ArrayList<IRRegistry.NamedType>();
                for (var field :
                        t.kind() == PbsAst.TypeRefKind.OPTIONAL ? results(t.inner()) : results(t))
                    fields.add(new IRRegistry.NamedType(field, null));
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(
                                ref, null, new IRRegistry.Struct(ReadOnlyList.wrap(fields))));
            }
            return ref;
        }
        if (contractTypes.declaration(t) instanceof PbsAst.StructDecl
                || contractTypes.declaration(t) instanceof PbsAst.ServiceDecl) {
            var ref = new IRRegistry.TypeRef(key(t));
            if (!used.containsKey(ref.declarationKey())) {
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(
                                ref, contractTypes.display(t), new IRRegistry.Struct(null)));
                var fields = new ArrayList<IRRegistry.NamedType>();
                if (contractTypes.declaration(t) instanceof PbsAst.StructDecl s)
                    for (var field : s.fields())
                        fields.add(
                                new IRRegistry.NamedType(
                                        registryType(field.typeRef()), field.name()));
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(
                                ref,
                                contractTypes.display(t),
                                new IRRegistry.Struct(ReadOnlyList.wrap(fields))));
            }
            return ref;
        }
        if (isContract(t)) {
            var ref = new IRRegistry.TypeRef(key(t));
            if (!used.containsKey(ref.declarationKey())) {
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(
                                ref, contractTypes.display(t), new IRRegistry.Trait(null)));
                var methods = new ArrayList<IRRegistry.Method>();
                for (var method : contract(t).signatures()) {
                    var args = new ArrayList<IRRegistry.NamedType>();
                    for (var arg : method.parameters())
                        for (var part : results(arg.typeRef()))
                            args.add(new IRRegistry.NamedType(part, arg.name()));
                    methods.add(
                            new IRRegistry.Method(
                                    method.name(),
                                    new IRRegistry.Signature(
                                            ReadOnlyList.wrap(args),
                                            ReadOnlyList.wrap(
                                                    returnTypes(
                                                            method.returnKind(),
                                                            method.returnType())))));
                }
                used.put(
                        ref.declarationKey(),
                        new IRRegistry.TypeDeclaration(
                                ref,
                                contractTypes.display(t),
                                new IRRegistry.Trait(ReadOnlyList.wrap(methods))));
            }
            return ref;
        }
        if (romModels.resolve(t) != null) return builtin(0x17);
        int id =
                switch (canonical(t)) {
                    case "int", "Addressable" -> 0x10;
                    case "long" -> 0x11;
                    case "float" -> 0x12;
                    case "bool" -> 0x13;
                    case "str" -> 0x14;
                    case "Random" -> 0x16;
                    case "color" -> 1;
                    case "vec2" -> 2;
                    case "pixel" -> 3;
                    default -> {
                        if (enums.containsKey(t.name())) yield 0x10;
                        throw new UnsupportedOperationException(
                                "Unsupported PBS runtime type: " + t.name());
                    }
                };
        return builtin(id);
    }

    List<IRRegistry.TypeRef> results(PbsAst.TypeRef t) {
        if (t == null || t.kind() == PbsAst.TypeRefKind.UNIT) return List.of();
        if (t.kind() == PbsAst.TypeRefKind.GROUP) return results(t.inner());
        if (t.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
            return t.fields().stream().flatMap(f -> results(f.typeRef()).stream()).toList();
        return List.of(registryType(t));
    }

    int returnSlots(PbsAst.ReturnKind kind, PbsAst.TypeRef payload) {
        return switch (kind) {
            case RESULT -> 1 + slots(payload);
            case PLAIN -> slots(payload);
            default -> 0;
        };
    }

    List<IRRegistry.TypeRef> returnTypes(PbsAst.ReturnKind kind, PbsAst.TypeRef payload) {
        if (kind == PbsAst.ReturnKind.PLAIN) return results(payload);
        if (kind != PbsAst.ReturnKind.RESULT) return List.of();
        var group = new ArrayList<IRRegistry.TypeRef>();
        group.add(builtin(0x10));
        group.addAll(results(payload));
        return List.copyOf(group);
    }

    int errorCode(PbsAst.ErrorPath path) {
        var resolved =
                contractTypes.declaration(
                        PbsAst.TypeRef.simple(path.segments().getFirst(), path.span()));
        var declaration =
                resolved instanceof PbsAst.ErrorDecl error
                        ? error
                        : errors.get(
                                aliases.getOrDefault(
                                        path.segments().getFirst(), path.segments().getFirst()));
        if (declaration == null)
            throw new IllegalStateException("Missing canonical error declaration: " + path);
        int index = declaration.cases().asList().indexOf(path.segments().getLast());
        if (index < 0) throw new IllegalStateException("Missing error case: " + path);
        return index + 1;
    }

    IRRegistry.FunctionMetadata metadata(PbsAst.FunctionDecl f) {
        // Preserve the pre-existing unsupported executable boundary for types outside this port.
        // The common backend still rejects missing typed metadata; never infer a carrier by width.
        try {
            return supportedMetadata(f);
        } catch (UnsupportedOperationException unsupported) {
            return null;
        }
    }

    private IRRegistry.FunctionMetadata supportedMetadata(PbsAst.FunctionDecl f) {
        var params = new ArrayList<IRRegistry.NamedType>();
        for (var p : f.parameters())
            for (var type : results(p.typeRef()))
                params.add(new IRRegistry.NamedType(type, p.name()));
        var returns = returnTypes(f.returnKind(), f.returnType());
        var captures =
                capturesByFunction.getOrDefault(f.name(), List.of()).stream()
                        .flatMap(c -> results(c.typeRef()).stream())
                        .toList();
        return new IRRegistry.FunctionMetadata(
                new IRRegistry.Signature(ReadOnlyList.wrap(params), ReadOnlyList.wrap(returns)),
                ReadOnlyList.wrap(captures),
                switch (f.lifecycleMarker()) {
                    case BEFORE_PAUSE -> IRRegistry.Role.BEFORE_PAUSE;
                    case BEFORE_RESUME -> IRRegistry.Role.BEFORE_RESUME;
                    case MEMCARD_BOOT -> IRRegistry.Role.MEMCARD_BOOT;
                    default -> IRRegistry.Role.NONE;
                });
    }

    IRRegistry registry() {
        return new IRRegistry(
                ReadOnlyList.wrap(new ArrayList<>(used.values())),
                ReadOnlyList.wrap(runtimeImplementations));
    }

    Integer enumValue(String owner, String label) {
        var e = enums.get(owner);
        if (e == null) return null;
        int index = 0;
        for (var c : e.cases()) {
            if (c.name().equals(label))
                return c.explicitValue() == null ? index : Math.toIntExact(c.explicitValue());
            index++;
        }
        return null;
    }

    static String path(PbsAst.Expression e) {
        if (e instanceof PbsAst.IdentifierExpr i) return i.name();
        if (e instanceof PbsAst.MemberExpr m) {
            var owner = path(m.receiver());
            return owner == null ? null : owner + "." + m.memberName();
        }
        if (e instanceof PbsAst.GroupExpr g) return path(g.expression());
        return null;
    }
}
