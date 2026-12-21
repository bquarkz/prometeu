package p.studio.compiler.pbs;

import java.util.*;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsTypeTraversal;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** PBS-owned nominal applications and recursive signature substitution, shared by all consumers. */
public final class PbsContractTypes {
    // Match existing type-depth and Registry graph/storage ceilings; never relax provider limits.
    private static final int MAX_DEPTH = 256;
    private static final int MAX_INSTANCES = 65_536;
    private static final int MAX_WORK = 1_048_576;
    private static final long MAX_KEY_CHARS = 64L * 1024 * 1024;
    private static final Set<String> BUILTINS =
            Set.of("int", "long", "float", "bool", "str", "Addressable");

    public record Instance(String key, PbsAst.TypeRef type, PbsAst.ContractDecl declaration) {}

    private final Map<String, PbsAst.TopDecl> declarations = new LinkedHashMap<>();
    private final Map<FileId, Map<String, PbsAst.TopDecl>> scopes = new HashMap<>();
    private final Map<String, Instance> instances = new LinkedHashMap<>();
    private final IdentityHashMap<PbsAst.TypeRef, String> keys = new IdentityHashMap<>();
    private final ArrayDeque<PbsAst.TypeRef> pending = new ArrayDeque<>();
    private final List<PbsAst.ImplementsDecl> implementations = new ArrayList<>();
    private final Set<String> reported = new HashSet<>();
    private final DiagnosticSink diagnostics;
    private final Runnable check;
    private final PbsInstantiationBudget sharedBudget;
    private long keyChars;
    private int work;
    private boolean failed;
    private PbsAst.TopDecl activeDeclaration;

    public PbsContractTypes(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            DiagnosticSink diagnostics) {
        this(ast, supplemental, diagnostics, new PbsInstantiationBudget(diagnostics));
    }

    public PbsContractTypes(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            DiagnosticSink diagnostics,
            PbsInstantiationBudget sharedBudget) {
        this(ast, supplemental, diagnostics, sharedBudget, () -> {});
    }

    public PbsContractTypes(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            DiagnosticSink diagnostics,
            PbsInstantiationBudget sharedBudget,
            Runnable check) {
        this.diagnostics = diagnostics;
        this.check = check;
        this.sharedBudget = sharedBudget;
        supplemental.forEach(this::index);
        ast.topDecls().forEach(this::index);
        for (var imported : ast.imports())
            for (var item : imported.items()) {
                check.run();
                if (item.alias() != null
                        && !item.alias().isBlank()
                        && !declarations.containsKey(item.alias())) {
                    var declaration = declarations.get(item.name());
                    if (declaration != null) declarations.put(item.alias(), declaration);
                }
            }
    }

    public void index(PbsAst.TopDecl declaration) {
        check.run();
        if (declaration instanceof PbsAst.TypeBindingDecl binding) {
            index(binding.declaration());
            declarations.put(binding.name(), binding.declaration());
            scopes.computeIfAbsent(binding.span().getFileId(), ignored -> new HashMap<>())
                    .put(binding.name(), binding.declaration());
            return;
        }
        String name =
                switch (declaration) {
                    case PbsAst.ContractDecl d -> d.name();
                    case PbsAst.RomDecl d -> d.name();
                    case PbsAst.StructDecl d -> d.name();
                    case PbsAst.ServiceDecl d -> d.name();
                    case PbsAst.BuiltinTypeDecl d -> d.name();
                    case PbsAst.EnumDecl d -> d.name();
                    case PbsAst.ErrorDecl d -> d.name();
                    default -> null;
                };
        if (name != null) {
            declarations.put(name, declaration);
            scopes.computeIfAbsent(declaration.span().getFileId(), ignored -> new HashMap<>())
                    .put(name, declaration);
        }
        // A generic owner family produces several concrete implementations at the
        // same source span. Deduplicating by span alone loses all but its first T.
        if (declaration instanceof PbsAst.ImplementsDecl implementation
                && implementations.stream()
                        .noneMatch(i ->
                                i.span().equals(implementation.span())
                                        && key(i.ownerType())
                                                .equals(key(implementation.ownerType()))
                                        && key(i.contractType())
                                                .equals(key(implementation.contractType()))))
            implementations.add(implementation);
    }

    public PbsAst.TopDecl declaration(PbsAst.TypeRef type) {
        if (type == null || type.name() == null) return null;
        return scopes.getOrDefault(type.span().getFileId(), Map.of())
                .getOrDefault(type.name(), declarations.get(type.name()));
    }

    public String display(PbsAst.TypeRef type) {
        if (type == null) return "void";
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE) {
            var declaration = declaration(type);
            var origin = applicationOrigin(declaration);
            if (origin != null) return origin.display();
            var name =
                    switch (declaration) {
                        case PbsAst.ContractDecl c -> c.name();
                        case PbsAst.StructDecl s -> s.name();
                        case PbsAst.ServiceDecl s -> s.name();
                        case PbsAst.BuiltinTypeDecl b -> b.name();
                        case PbsAst.EnumDecl e -> e.name();
                        case PbsAst.ErrorDecl e -> e.name();
                        case null, default -> type.name();
                    };
            return name
                    + (type.arguments().isEmpty()
                            ? ""
                            : "<"
                                    + type.arguments().stream()
                                            .map(this::display)
                                            .collect(Collectors.joining(", "))
                                    + ">");
        }
        return switch (type.kind()) {
            case ARRAY -> "array<" + display(type.inner()) + ">";
            case ROM_ARRAY -> "rom_array<" + display(type.inner()) + ">";
            case ROM_TABLE -> "rom_table";
            case ROM_MAP -> "rom_map<str, " + display(type.inner()) + ">";
            case OPTIONAL -> "optional " + display(type.inner());
            case GROUP -> "(" + display(type.inner()) + ")";
            case FN ->
                    "Fn("
                            + type.fields().stream()
                                    .map(f -> display(f.typeRef()))
                                    .collect(Collectors.joining(", "))
                            + ") -> "
                            + display(type.inner());
            case NAMED_TUPLE ->
                    "("
                            + type.fields().stream()
                                    .map(f -> f.label() + ": " + display(f.typeRef()))
                                    .collect(Collectors.joining(", "))
                            + ")";
            default -> type.surface();
        };
    }

    public String implementationCallableName(PbsAst.ImplementsDecl implementation, String method) {
        var template = template(implementation.contractType());
        var contractKey =
                "pbs:contract:file"
                        + template.span().getFileId().getId()
                        + ":"
                        + template.span().getStart()
                        + (implementation.contractType().arguments().isEmpty()
                                ? ""
                                : ":" + key(implementation.contractType()));
        return implementation.ownerName() + ".$impl." + contractKey + "." + method;
    }

    public boolean isContract(PbsAst.TypeRef type) {
        return type != null
                && type.kind() == PbsAst.TypeRefKind.SIMPLE
                && declaration(type) instanceof PbsAst.ContractDecl;
    }

    public PbsAst.ContractDecl template(PbsAst.TypeRef type) {
        return isContract(type) ? (PbsAst.ContractDecl) declaration(type) : null;
    }

    public String key(PbsAst.TypeRef type) {
        return key(type, 0);
    }

    private String key(PbsAst.TypeRef type, int depth) {
        if (type == null) return "void";
        var cached = keys.get(type);
        if (cached != null) return cached;
        budget(type.span(), depth);
        String head;
        var children = new ArrayList<String>();
        switch (type.kind()) {
            case GROUP -> {
                return key(type.inner(), depth + 1);
            }
            case SIMPLE -> {
                var declaration = declaration(type);
                var origin = applicationOrigin(declaration);
                if (origin != null && type.arguments().isEmpty()) return origin.key();
                head = declaration == null ? type.name() : nominal(declaration);
                for (var argument : type.arguments()) children.add(key(argument, depth + 1));
            }
            case FN -> {
                head = "Fn";
                for (var input : type.fields()) children.add(key(input.typeRef(), depth + 1));
                children.add("->" + returnKey(type.inner(), depth + 1));
            }
            case NAMED_TUPLE -> {
                head = "tuple";
                for (var field : type.fields()) children.add(key(field.typeRef(), depth + 1));
            }
            default -> {
                head = type.kind().name();
                if (type.inner() != null) children.add(key(type.inner(), depth + 1));
            }
        }
        long length = head.length() + 2L;
        for (var child : children) length += child.length() + 16L;
        if (keyChars + length > MAX_KEY_CHARS)
            throw expansion(type.span(), "Contract type identity storage budget exceeded");
        // Length framing prevents ambiguity between nested constructors and nominal names.
        var result =
                head
                        + "["
                        + children.stream()
                                .map(s -> s.length() + ":" + s)
                                .collect(Collectors.joining())
                        + "]";
        keyChars += result.length();
        keys.put(type, result);
        sharedBudget.store(type.span(), result.length());
        return result;
    }

    public static String nominal(PbsAst.TopDecl declaration) {
        var origin = applicationOrigin(declaration);
        if (origin != null) return origin.key();
        return "pbs:"
                + declaration.getClass().getSimpleName()
                + ":"
                + declaration.span().getFileId().getId()
                + ":"
                + declaration.span().getStart();
    }

    public static PbsAst.ApplicationOrigin applicationOrigin(PbsAst.TopDecl declaration) {
        return switch (declaration) {
            case PbsAst.StructDecl s -> s.applicationOrigin();
            case PbsAst.ContractDecl c -> c.applicationOrigin();
            case PbsAst.FunctionDecl f -> f.applicationOrigin();
            case null, default -> null;
        };
    }

    public Instance resolve(PbsAst.TypeRef type) {
        if (failed) return null;
        var template = template(type);
        if (template == null) return null;
        if (template.typeParameters().size() != type.arguments().size()) {
            error(
                    "E_SEM_CONTRACT_ARITY",
                    "Contract "
                            + template.name()
                            + " requires "
                            + template.typeParameters().size()
                            + " explicit type argument(s)",
                    type.span());
            return null;
        }
        String key = key(type);
        var cached = instances.get(key);
        if (cached != null) return cached;
        if (instances.size() >= MAX_INSTANCES)
            throw expansion(type.span(), "Contract instance graph exceeds Registry type limit");
        sharedBudget.instance(type.span());
        var bindings = new LinkedHashMap<String, PbsAst.TypeRef>();
        for (int i = 0; i < template.typeParameters().size(); i++)
            bindings.put(template.typeParameters().get(i).name(), type.arguments().get(i));
        var signatures =
                ReadOnlyList.wrap(
                        template.signatures().stream()
                                .map(s -> PbsTypeSubstitution.substitute(s, bindings))
                                .toList());
        var concrete =
                new PbsAst.ContractDecl(
                        display(type), signatures, template.attributes(), template.span());
        var instance = new Instance(key, type, concrete);
        instances.put(
                key, instance); // Anchor before discovering recursively referenced applications.
        for (var signature : signatures)
            PbsTypeTraversal.signature(signature, t -> validateType(t, Set.of(), false, 0));
        return instance;
    }

    public void expand() {
        while (!pending.isEmpty() && !failed) resolve(pending.removeFirst());
    }

    public void validate(PbsAst.File ast) {
        try {
            for (var declaration : ast.topDecls()) {
                check.run();
                activeDeclaration = declaration;
                if (declaration instanceof PbsAst.ContractDecl contract) {
                    var parameters = new HashSet<String>();
                    for (var parameter : contract.typeParameters())
                        if (!parameters.add(parameter.name()))
                            error(
                                    "E_SEM_CONTRACT_PARAMETER",
                                    "Duplicate contract type parameter " + parameter.name(),
                                    parameter.span());
                    PbsTypeTraversal.visit(
                            declaration,
                            t -> validateType(t, parameters, !parameters.isEmpty(), 0));
                } else {
                    var owner =
                            declaration instanceof PbsAst.StructDecl s
                                    ? s.name()
                                    : declaration instanceof PbsAst.ServiceDecl s ? s.name() : null;
                    PbsTypeTraversal.visit(
                            declaration,
                            t ->
                                    validateType(
                                            owner == null
                                                    ? t
                                                    : PbsTypeSubstitution.replaceSelf(t, owner),
                                            Set.of(),
                                            false,
                                            0));
                }
            }
            expand();
            validateImplementations(ast);
        } catch (PbsInstantiationBudget.Exhausted failure) {
            failed = true;
            pending.clear();
            error(
                    "E_SEM_CONTRACT_EXPANSION",
                    "Contract expansion exceeds bounded generic analysis",
                    ast.span());
        } catch (ExpansionFailure failure) {
            failed = true;
            pending.clear();
        }
    }

    private void validateType(
            PbsAst.TypeRef type, Set<String> parameters, boolean templateScope, int depth) {
        if (type == null || failed) return;
        budget(type.span(), depth);
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE) {
            var declaration = declaration(type);
            if (parameters.contains(type.name())) {
                if (!type.arguments().isEmpty())
                    error(
                            "E_SEM_CONTRACT_PARAMETER",
                            "Type parameter cannot be applied",
                            type.span());
            } else if (declaration instanceof PbsAst.ContractDecl contract) {
                if (contract.typeParameters().size() != type.arguments().size())
                    error(
                            "E_SEM_CONTRACT_ARITY",
                            "Contract "
                                    + type.name()
                                    + " requires "
                                    + contract.typeParameters().size()
                                    + " explicit type argument(s)",
                            type.span());
                else if (!containsParameter(type, parameters)) pending.add(type);
            } else if (!type.arguments().isEmpty()) {
                error(
                        "E_SEM_CONTRACT_ARGUMENT",
                        "Only a parameterized contract accepts type arguments",
                        type.span());
            } else if (templateScope && declaration == null && !BUILTINS.contains(type.name())) {
                error(
                        "E_SEM_CONTRACT_PARAMETER",
                        "Unresolved type or undeclared type parameter " + type.name(),
                        type.span());
            }
        }
        if ((type.kind() == PbsAst.TypeRefKind.ROM_ARRAY
                        || type.kind() == PbsAst.TypeRefKind.ROM_MAP)
                && !"int".equals(type.inner().surface())
                && !(type.inner().kind() == PbsAst.TypeRefKind.SIMPLE
                        && type.inner().arguments().isEmpty()
                        && declaration(type.inner()) instanceof PbsAst.RomDecl)) {
            if (type.kind() == PbsAst.TypeRefKind.ROM_MAP)
                error(
                        "E_ROM_MAP_VALUE_TYPE",
                        "ROM map values must be int or a declared ROM type",
                        type.span());
            else
                error(
                        "E_ROM_ARRAY_ELEMENT_TYPE",
                        "ROM array elements must be int or a declared ROM type",
                        type.span());
        }
        if (type.kind() == PbsAst.TypeRefKind.ARRAY && type.inner() != null) {
            var element = unwrap(type.inner());
            if (element.kind() == PbsAst.TypeRefKind.OPTIONAL
                    || element.kind() == PbsAst.TypeRefKind.UNIT)
                error(
                        "E_SEM_ARRAY_ELEMENT_TYPE",
                        "Array elements must be non-optional values after substitution",
                        type.span());
        }
        if (type.kind() == PbsAst.TypeRefKind.OPTIONAL
                && unwrap(type.inner()).kind() == PbsAst.TypeRefKind.UNIT)
            error(
                    "E_SEM_INVALID_OPTIONAL_VOID_TYPE_SURFACE",
                    "optional void is not a valid substituted type",
                    type.span());
        if (type.kind() == PbsAst.TypeRefKind.FN)
            for (var input : type.fields())
                if (unwrap(input.typeRef()).kind() == PbsAst.TypeRefKind.UNIT)
                    error(
                            "E_SEM_FN_PARAMETER",
                            "Fn parameter must remain a value type after substitution",
                            input.span());
        for (var argument : type.arguments()) validateType(argument, parameters, true, depth + 1);
        for (var field : type.fields())
            validateType(field.typeRef(), parameters, templateScope, depth + 1);
        validateType(type.inner(), parameters, templateScope, depth + 1);
    }

    private boolean containsParameter(PbsAst.TypeRef type, Set<String> parameters) {
        if (type == null || parameters.isEmpty()) return false;
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE && parameters.contains(type.name()))
            return true;
        if (containsParameter(type.inner(), parameters)) return true;
        return type.arguments().stream().anyMatch(t -> containsParameter(t, parameters))
                || type.fields().stream().anyMatch(f -> containsParameter(f.typeRef(), parameters));
    }

    private void validateImplementations(PbsAst.File ast) {
        var seen = new HashSet<String>();
        for (var implementation : implementations) {
            var instance = resolve(implementation.contractType());
            if (instance == null) {
                error(
                        "E_SEM_CONTRACT_IMPLEMENTATION",
                        "Implementation target must be a concrete contract",
                        implementation.contractType().span());
                continue;
            }
            var owner =
                    declaration(
                            PbsAst.TypeRef.simple(
                                    implementation.ownerName(), implementation.span()));
            if (!(owner instanceof PbsAst.StructDecl) && !(owner instanceof PbsAst.ServiceDecl)) {
                error(
                        "E_SEM_CONTRACT_OWNER",
                        "Contract owner must be a declared struct or service",
                        implementation.span());
                continue;
            }
            var pair = nominal(owner) + ":" + instance.key();
            if (!seen.add(pair))
                error(
                        "E_SEM_CONTRACT_DUPLICATE_IMPLEMENTATION",
                        "Duplicate implementation of "
                                + implementation.contractName()
                                + " for "
                                + implementation.ownerName(),
                        implementation.span());
            validateImplementationMethods(implementation, instance);
        }
    }

    Map<Span, PbsAst.FunctionSignature> receivedImplementationSignatures(
            PbsAst.ImplementsDecl implementation) {
        try {
            var instance = resolve(implementation.contractType());
            if (instance != null) return validateImplementationMethods(implementation, instance);
        } catch (ExpansionFailure exhausted) {
            failed = true;
        }
        return Map.of();
    }

    private Map<Span, PbsAst.FunctionSignature> validateImplementationMethods(
            PbsAst.ImplementsDecl implementation, Instance instance) {
        var matched = new HashMap<Span, PbsAst.FunctionSignature>();
        for (var signature : instance.declaration().signatures()) {
            var methods =
                    implementation.methods().stream().filter(m -> matches(m, signature)).toList();
            if (methods.size() != 1)
                error(
                        "E_SEM_CONTRACT_SIGNATURE",
                        "Implementation must supply exactly one matching "
                                + signature.name()
                                + " for "
                                + implementation.contractName(),
                        implementation.span());
            else matched.put(methods.getFirst().span(), signature);
        }
        if (matched.size() != implementation.methods().size())
            error(
                    "E_SEM_CONTRACT_SIGNATURE",
                    "Implementation contains extra or incompatible contract methods",
                    implementation.span());
        return matched;
    }

    private boolean matches(PbsAst.FunctionDecl method, PbsAst.FunctionSignature signature) {
        if (!method.name().equals(signature.name())
                || method.parameters().size() != signature.parameters().size()) return false;
        if ((method.returnKind() == PbsAst.ReturnKind.RESULT)
                        != (signature.returnKind() == PbsAst.ReturnKind.RESULT)
                || !returnKey(method.returnType()).equals(returnKey(signature.returnType())))
            return false;
        if (!key(method.resultErrorType()).equals(key(signature.resultErrorType()))) return false;
        for (int i = 0; i < method.parameters().size(); i++)
            if (!key(method.parameters().get(i).typeRef())
                    .equals(key(signature.parameters().get(i).typeRef()))) return false;
        return true;
    }

    private String returnKey(PbsAst.TypeRef type) {
        return returnKey(type, 0);
    }

    public String resultKey(PbsAst.TypeRef type) {
        return returnKey(type);
    }

    private String returnKey(PbsAst.TypeRef type, int depth) {
        type = unwrap(type);
        if (type != null
                && type.kind() == PbsAst.TypeRefKind.NAMED_TUPLE
                && type.fields().size() == 1) type = type.fields().getFirst().typeRef();
        return key(type, depth);
    }

    public Set<String> implementers(PbsAst.TypeRef target) {
        var result = new HashSet<String>();
        var targetKey = key(target);
        for (var implementation : implementations)
            if (key(implementation.contractType()).equals(targetKey)) {
                var owner =
                        declaration(
                                PbsAst.TypeRef.simple(
                                        implementation.ownerName(), implementation.span()));
                if (owner != null)
                    result.add(
                            key(
                                    PbsAst.TypeRef.simple(
                                            implementation.ownerName(), implementation.span())));
                declarations.forEach((name, d) -> {
                    if (d == owner
                            || (d != null && owner != null && nominal(d).equals(nominal(owner))))
                        result.add(name);
                });
            }
        return Set.copyOf(result);
    }

    public List<Instance> instances() {
        return List.copyOf(instances.values());
    }

    private void budget(Span span, int depth) {
        sharedBudget.visit(span, depth);
        if (depth > MAX_DEPTH || ++work > MAX_WORK)
            throw expansion(
                    span,
                    "Contract expansion exceeds bounded type analysis; recursive applications may expand indefinitely");
    }

    private ExpansionFailure expansion(Span span, String message) {
        error("E_SEM_CONTRACT_EXPANSION", message, span);
        return new ExpansionFailure();
    }

    private void error(String code, String message, Span span) {
        if (reported.add(code + ":" + span + ":" + message))
            Diagnostics.error(
                    activeDeclaration == null
                            ? diagnostics
                            : PbsGenericDiagnostics.forDeclaration(activeDeclaration, diagnostics),
                    code,
                    message,
                    span);
    }

    private static PbsAst.TypeRef unwrap(PbsAst.TypeRef type) {
        while (type != null && type.kind() == PbsAst.TypeRefKind.GROUP) type = type.inner();
        return type;
    }

    private static final class ExpansionFailure extends RuntimeException {}
}
