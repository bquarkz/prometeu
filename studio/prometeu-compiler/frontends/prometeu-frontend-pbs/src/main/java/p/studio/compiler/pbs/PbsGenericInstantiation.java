package p.studio.compiler.pbs;

import java.util.*;
import java.util.stream.Collectors;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.semantics.PbsDeclarationSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticsValidator;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

/** Definition-scoped, anchored specialization. All output is ordinary concrete PBS AST. */
public final class PbsGenericInstantiation {
    public record Source(PbsAst.File ast, ReadOnlyList<PbsAst.TopDecl> visible, Object module) {
        public Source(PbsAst.File ast, ReadOnlyList<PbsAst.TopDecl> visible) {
            this(ast, visible, ast.span().getFileId());
        }
    }

    public record Prepared(
            Map<FileId, PbsAst.File> files,
            Map<FileId, Set<PbsAst.TopDecl>> dependencies,
            Map<Span, String> resolutions) {}

    private record Request(
            PbsAst.TopDecl template,
            ReadOnlyList<PbsAst.TypeRef> arguments,
            String name,
            PbsAst.ApplicationOrigin origin,
            List<String> chain) {}

    private final DiagnosticSink diagnostics;
    private final PbsInstantiationBudget budget;
    private final PbsContractTypes types;
    private final Map<FileId, Map<String, List<PbsAst.TopDecl>>> scopes = new HashMap<>();
    private final Map<FileId, Object> modules = new HashMap<>();
    private final Map<FileId, List<PbsAst.TopDecl>> concrete = new LinkedHashMap<>();
    private final Map<FileId, Set<PbsAst.TopDecl>> dependencies = new HashMap<>();
    private final Map<Span, String> resolutions = new HashMap<>();
    private final Map<FileId, Map<String, PbsAst.TopDecl>> argumentBindings = new HashMap<>();
    private final Map<String, Request> instances = new LinkedHashMap<>();
    private final ArrayDeque<Request> pending = new ArrayDeque<>();
    private final List<PbsAst.ImplementsDecl> rules = new ArrayList<>();
    private final List<Source> sources;
    private final Map<String, PbsAst.TopDecl> anchors = new LinkedHashMap<>();
    private final Set<String> requiredShapes = new LinkedHashSet<>();
    private boolean symbolicProbe;
    private final FESurfaceContext surface;
    private final Runnable check;

    public PbsGenericInstantiation(List<Source> sources, DiagnosticSink diagnostics) {
        this(sources, diagnostics, FESurfaceContext.empty());
    }

    public PbsGenericInstantiation(
            List<Source> sources, DiagnosticSink diagnostics, FESurfaceContext surface) {
        this(sources, diagnostics, surface, null, () -> {});
    }

    public PbsGenericInstantiation(
            List<Source> sources,
            DiagnosticSink diagnostics,
            FESurfaceContext surface,
            Runnable check) {
        this(sources, diagnostics, surface, null, check);
    }

    private PbsGenericInstantiation(
            List<Source> sources,
            DiagnosticSink diagnostics,
            FESurfaceContext surface,
            PbsInstantiationBudget sharedBudget,
            Runnable check) {
        this.sources = sources;
        this.check = check;
        this.surface = surface == null ? FESurfaceContext.empty() : surface;
        this.diagnostics = diagnostics;
        budget = sharedBudget == null ? new PbsInstantiationBudget(diagnostics) : sharedBudget;
        var declarations = new ArrayList<PbsAst.TopDecl>();
        for (var source : sources) {
            check.run();
            var file = source.ast().span().getFileId();
            modules.put(file, source.module());
            scopes.put(file, new HashMap<>());
            concrete.put(file, new ArrayList<>());
            for (var d : source.visible()) {
                check.run();
                declarations.add(d);
                bind(file, name(d), d);
            }
            for (var d : source.ast().topDecls()) {
                check.run();
                declarations.add(d);
                bind(file, name(d), d);
            }
        }
        var first = sources.getFirst().ast();
        types =
                new PbsContractTypes(
                        new PbsAst.File(
                                ReadOnlyList.empty(),
                                ReadOnlyList.wrap(declarations),
                                first.span()),
                        ReadOnlyList.empty(),
                        diagnostics,
                        budget,
                        check);
        for (var source : sources)
            for (var d : source.visible())
                if (d instanceof PbsAst.TypeBindingDecl b) types.index(b);
        for (var source : sources)
            for (var d : source.ast().topDecls()) {
                if (d instanceof PbsAst.ImplementsDecl rule
                        && rules.stream().noneMatch(r -> r.span().equals(rule.span())))
                    rules.add(rule);
            }
    }

    public static boolean needed(PbsAst.File file) {
        return file.topDecls().stream()
                .anyMatch(d -> !(d instanceof PbsAst.ContractDecl) && !parameters(d).isEmpty());
    }

    private void bind(FileId file, String name, PbsAst.TopDecl declaration) {
        if (declaration instanceof PbsAst.TypeBindingDecl b) {
            name = b.name();
            declaration = b.declaration();
        }
        if (name == null) return;
        var list =
                scopes.computeIfAbsent(file, ignored -> new HashMap<>())
                        .computeIfAbsent(name, ignored -> new ArrayList<>());
        var bound = declaration;
        if (list.stream().noneMatch(d -> d == bound || d.span().equals(bound.span())))
            list.add(declaration);
    }

    public List<PbsAst.TopDecl> lookup(String name, Span site) {
        return scopes.getOrDefault(site.getFileId(), Map.of()).getOrDefault(name, List.of());
    }

    public PbsAst.TopDecl declaration(PbsAst.TypeRef type) {
        return types.declaration(type);
    }

    public String key(PbsAst.TypeRef type) {
        return types.key(type);
    }

    public String resultKey(PbsAst.TypeRef type) {
        return types.resultKey(type);
    }

    private String signatureKey(PbsAst.FunctionDecl f) {
        return f.parameters().stream().map(p -> key(p.typeRef())).collect(Collectors.joining(","))
                + "->"
                + resultKey(f.returnType())
                + (f.returnKind() == PbsAst.ReturnKind.RESULT
                        ? "!" + key(f.resultErrorType())
                        : "");
    }

    public PbsInstantiationBudget budget() {
        return budget;
    }

    public boolean sameModule(Span a, Span b) {
        return Objects.equals(modules.get(a.getFileId()), modules.get(b.getFileId()));
    }

    public Prepared prepare() {
        try {
            validateDeclarations();
            for (var source : sources) {
                check.run();
                var output = concrete.get(source.ast().span().getFileId());
                var rewrite = new ConcreteRewriter(Map.of(), null, List.of());
                for (var d : source.ast().topDecls()) {
                    check.run();
                    if (!parameters(d).isEmpty()) continue;
                    output.add(rewrite.declaration(d));
                }
            }
            while (!pending.isEmpty()) {
                check.run();
                var request = pending.removeFirst();
                budget.origin(request.origin());
                try {
                    materialize(request);
                } finally {
                    budget.origin(null);
                }
            }
        } catch (PbsInstantiationBudget.Exhausted exhausted) {
            pending.clear();
        }
        var files = new LinkedHashMap<FileId, PbsAst.File>();
        for (var source : sources) {
            var file = source.ast().span().getFileId();
            for (var binding : argumentBindings.getOrDefault(file, Map.of()).entrySet()) {
                var original = binding.getValue();
                var resolved =
                        concrete.getOrDefault(original.span().getFileId(), List.of()).stream()
                                .filter(d ->
                                        d.getClass() == original.getClass()
                                                && d.span().equals(original.span())
                                                && PbsContractTypes.applicationOrigin(d) == null)
                                .findFirst()
                                .orElse(original);
                concrete.get(file)
                        .add(
                                new PbsAst.TypeBindingDecl(
                                        binding.getKey(), resolved, source.ast().span()));
            }
            files.put(
                    file,
                    new PbsAst.File(
                            source.ast().imports(),
                            ReadOnlyList.wrap(concrete.get(file)),
                            source.ast().span()));
        }
        return new Prepared(Map.copyOf(files), dependencies, Map.copyOf(resolutions));
    }

    private void validateDeclarations() {
        for (var source : sources) {
            var duplicates = new HashMap<String, PbsAst.FunctionDecl>();
            for (var d : source.ast().topDecls()) {
                validateSelfPositions(d);
                var names = new HashSet<String>();
                for (var p : parameters(d))
                    if (!names.add(p.name()))
                        error("PARAMETER", "Duplicate type parameter " + p.name(), p.span());
                if (d instanceof PbsAst.FunctionDecl f && !f.typeParameters().isEmpty()) {
                    if (f.lifecycleMarker() != PbsAst.LifecycleMarker.NONE)
                        error(
                                "LIFECYCLE",
                                "Lifecycle functions cannot declare type parameters",
                                f.span());
                    var env = new HashMap<String, PbsAst.TypeRef>();
                    for (int i = 0; i < f.typeParameters().size(); i++)
                        env.put(
                                f.typeParameters().get(i).name(),
                                PbsAst.TypeRef.simple("$parameter" + i, f.span()));
                    var signature =
                            new PbsAstRewriter() {
                                @Override
                                public PbsAst.TypeRef type(PbsAst.TypeRef t) {
                                    return t != null
                                                    && t.kind() == PbsAst.TypeRefKind.SIMPLE
                                                    && env.containsKey(t.name())
                                            ? env.get(t.name())
                                            : super.type(t);
                                }
                            }.function(f);
                    var duplicateKey =
                            f.name()
                                    + "#"
                                    + f.typeParameters().size()
                                    + "#"
                                    + signatureKey(signature);
                    if (duplicates.putIfAbsent(duplicateKey, f) != null)
                        error(
                                "DUPLICATE",
                                "Generic overloads differ only by parameter renaming: " + f.name(),
                                f.span());
                }
                if (d instanceof PbsAst.StructDecl s)
                    for (var m : s.methods()) rejectMethodParameters(m);
                if (d instanceof PbsAst.ServiceDecl s)
                    for (var m : s.methods()) rejectMethodParameters(m);
                if (d instanceof PbsAst.ImplementsDecl i)
                    for (var m : i.methods()) rejectMethodParameters(m);
            }
        }
        validateRules();
        // Symbolic checking is independent of which concrete applications are requested.
        new PbsGenericTemplateValidator(this, diagnostics).validate(sources);
        if (!diagnostics.hasErrors()) validateSymbolicBodies();
    }

    private void rejectMethodParameters(PbsAst.FunctionDecl method) {
        if (!method.typeParameters().isEmpty())
            error("METHOD", "Methods cannot declare their own type parameters", method.span());
    }

    private void validateSelfPositions(PbsAst.TopDecl declaration) {
        new PbsAstRewriter() {
            private boolean allowed;
            private boolean owner;

            @Override
            public PbsAst.TopDecl declaration(PbsAst.TopDecl d) {
                boolean previous = owner;
                owner = d instanceof PbsAst.StructDecl || d instanceof PbsAst.ServiceDecl;
                try {
                    return super.declaration(d);
                } finally {
                    owner = previous;
                }
            }

            @Override
            public PbsAst.FunctionDecl function(PbsAst.FunctionDecl f) {
                boolean previous = allowed;
                allowed = owner;
                try {
                    return super.function(f);
                } finally {
                    allowed = previous;
                }
            }

            @Override
            public PbsAst.CtorDecl constructor(PbsAst.CtorDecl c) {
                boolean previous = allowed;
                allowed = owner;
                try {
                    return super.constructor(c);
                } finally {
                    allowed = previous;
                }
            }

            @Override
            public PbsAst.TypeRef type(PbsAst.TypeRef t) {
                if (t != null && t.kind() == PbsAst.TypeRefKind.SELF && !allowed)
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_INVALID_SELF_CONTEXT",
                            "Self requires a struct/service method or constructor",
                            t.span());
                return super.type(t);
            }
        }.declaration(declaration);
    }

    public static ReadOnlyList<PbsAst.TypeParameter> parameters(PbsAst.TopDecl d) {
        return switch (d) {
            case PbsAst.StructDecl s -> s.typeParameters();
            case PbsAst.ContractDecl c -> c.typeParameters();
            case PbsAst.FunctionDecl f -> f.typeParameters();
            case PbsAst.ImplementsDecl i -> i.typeParameters();
            case null, default -> ReadOnlyList.empty();
        };
    }

    public static String name(PbsAst.TopDecl d) {
        return switch (d) {
            case PbsAst.RomDecl rom -> rom.name();
            case PbsAst.StructDecl s -> s.name();
            case PbsAst.ContractDecl c -> c.name();
            case PbsAst.FunctionDecl f -> f.name();
            case PbsAst.ServiceDecl s -> s.name();
            case PbsAst.BuiltinTypeDecl b -> b.name();
            case PbsAst.HostDecl h -> h.name();
            case PbsAst.EnumDecl e -> e.name();
            case PbsAst.ErrorDecl e -> e.name();
            case PbsAst.GlobalDecl g -> g.name();
            case PbsAst.ConstDecl c -> c.name();
            case PbsAst.TypeBindingDecl b -> b.name();
            default -> null;
        };
    }

    public static String nominalBinding(PbsAst.TopDecl declaration) {
        return "$nominal$" + PbsContractTypes.nominal(declaration);
    }

    private PbsAst.TypeRef canonicalArgument(PbsAst.TypeRef argument, Span definition) {
        return new PbsAstRewriter() {
            @Override
            public PbsAst.TypeRef type(PbsAst.TypeRef t) {
                if (t == null) return null;
                var rewritten = super.type(t);
                var d = types.declaration(t);
                if (t.kind() != PbsAst.TypeRefKind.SIMPLE || d == null) return rewritten;
                var origin = PbsContractTypes.applicationOrigin(d);
                if (origin != null) {
                    // A concrete argument still belongs to its defining module.
                    // The generic function's module must import that application.
                    dependency(definition, origin.declaration());
                    return rewritten;
                }
                var alias = nominalBinding(d);
                types.index(new PbsAst.TypeBindingDecl(alias, d, definition));
                var file =
                        concrete.containsKey(definition.getFileId())
                                ? definition.getFileId()
                                : sources.getFirst().ast().span().getFileId();
                argumentBindings
                        .computeIfAbsent(file, ignored -> new LinkedHashMap<>())
                        .put(alias, d);
                dependency(definition, d);
                return PbsAst.TypeRef.simple(alias, t.span());
            }
        }.type(argument);
    }

    private Request request(
            PbsAst.TopDecl template,
            ReadOnlyList<PbsAst.TypeRef> arguments,
            Span site,
            List<String> chain,
            String callableName) {
        if (parameters(template).size() != arguments.size()) {
            error(
                    "ARITY",
                    name(template)
                            + " requires "
                            + parameters(template).size()
                            + " explicit type argument(s)",
                    site);
            return null;
        }
        if (PbsSdkCollections.isCollection(template)
                && PbsSdkCollections.directOptional(arguments.getFirst())) {
            error(
                    PbsSdkCollections.isMap(template)
                            ? "MAP_OPTIONAL_KEY"
                            : PbsSdkCollections.isSet(template)
                                    ? "SET_OPTIONAL_ELEMENT"
                                    : PbsSdkCollections.isStack(template)
                                            ? "STACK_OPTIONAL_ELEMENT"
                                            : PbsSdkCollections.isQueue(template)
                                                    ? "QUEUE_OPTIONAL_ELEMENT"
                                                    : PbsSdkCollections.isLinked(template)
                                                            ? "LINKED_OPTIONAL_ELEMENT"
                                                            : "LIST_OPTIONAL_ELEMENT",
                    "SDK "
                            + name(template)
                            + " does not permit a directly optional "
                            + (PbsSdkCollections.isMap(template) ? "key" : "element"),
                    site);
            return null;
        }
        var application = PbsAst.TypeRef.applied(name(template), arguments, template.span());
        var applicationKey =
                template instanceof PbsAst.FunctionDecl
                        ? PbsContractTypes.nominal(template)
                                + "["
                                + arguments.stream()
                                        .map(types::key)
                                        .map(k -> k.length() + ":" + k)
                                        .collect(Collectors.joining())
                                + "]"
                        : types.key(application);
        var existing = instances.get(applicationKey);
        if (existing != null) {
            dependency(site, template);
            resolutions.put(site, existing.name());
            return existing;
        }
        budget.visit(site, chain.size());
        budget.instance(site);
        budget.store(site, applicationKey.length());
        var display =
                name(template)
                        + "<"
                        + arguments.stream().map(types::display).collect(Collectors.joining(", "))
                        + ">";
        arguments = PbsAstRewriter.map(arguments, a -> canonicalArgument(a, template.span()));
        var instanceName = callableName == null ? "$generic$" + applicationKey : callableName;
        var path = new ArrayList<>(chain);
        path.add(display);
        var origin =
                new PbsAst.ApplicationOrigin(
                        template,
                        arguments,
                        applicationKey,
                        display,
                        site,
                        ReadOnlyList.wrap(path));
        var request = new Request(template, arguments, instanceName, origin, List.copyOf(path));
        instances.put(
                applicationKey,
                request); // Anchor before any field, signature or body is traversed.
        resolutions.put(site, instanceName);
        PbsAst.TopDecl anchor =
                switch (template) {
                    case PbsAst.StructDecl s ->
                            new PbsAst.StructDecl(
                                    instanceName,
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    s.hasBody(),
                                    s.attributes(),
                                    origin,
                                    s.span());
                    case PbsAst.ContractDecl c ->
                            new PbsAst.ContractDecl(
                                    instanceName,
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    c.attributes(),
                                    origin,
                                    c.span());
                    default -> null;
                };
        if (anchor != null) {
            types.index(anchor);
            scopes.values().forEach(scope -> scope.put(instanceName, List.of(anchor)));
        }
        if (anchor != null) anchors.put(instanceName, anchor);
        pending.addLast(request);
        dependency(site, template);
        return request;
    }

    private void dependency(Span use, PbsAst.TopDecl template) {
        dependencies
                .computeIfAbsent(use.getFileId(), ignored -> new LinkedHashSet<>())
                .add(template);
    }

    private Map<String, PbsAst.TypeRef> environment(
            PbsAst.TopDecl template, ReadOnlyList<PbsAst.TypeRef> arguments) {
        var result = new LinkedHashMap<String, PbsAst.TypeRef>();
        for (int i = 0; i < parameters(template).size(); i++)
            result.put(parameters(template).get(i).name(), arguments.get(i));
        return Map.copyOf(result);
    }

    private void materialize(Request request) {
        var template = request.template();
        var rewrite =
                new ConcreteRewriter(
                        environment(template, request.arguments()),
                        template instanceof PbsAst.StructDecl
                                ? PbsAst.TypeRef.simple(request.name(), template.span())
                                : null,
                        request.chain());
        var instance = concreteDeclaration(request, rewrite);
        concrete.getOrDefault(template.span().getFileId(), concrete.values().iterator().next())
                .add(instance);
        types.index(instance);
        anchors.put(request.name(), instance);
        scopes.values().forEach(scope -> scope.put(request.name(), List.of(instance)));
        if (instance instanceof PbsAst.StructDecl s) {
            checkCollisions(s.methods(), request);
            checkCollisions(
                    PbsAstRewriter.map(
                            s.ctors(),
                            c ->
                                    new PbsAst.FunctionDecl(
                                            c.name(),
                                            c.parameters(),
                                            PbsAst.ReturnKind.EXPLICIT_UNIT,
                                            PbsAst.TypeRef.unit(c.span()),
                                            null,
                                            ReadOnlyList.empty(),
                                            PbsAst.LifecycleMarker.NONE,
                                            c.body(),
                                            c.span())),
                    request);
            if (symbolicProbe) return;
            for (var rule : rules)
                if (!rule.typeParameters().isEmpty()
                        && types.declaration(rule.ownerType()) == template) {
                    var bindings = new LinkedHashMap<String, PbsAst.TypeRef>();
                    for (int i = 0; i < rule.ownerType().arguments().size(); i++)
                        bindings.put(
                                rule.ownerType().arguments().get(i).name(),
                                request.arguments().get(i));
                    var ruleRewrite =
                            new ConcreteRewriter(
                                    bindings,
                                    PbsAst.TypeRef.simple(request.name(), rule.span()),
                                    request.chain());
                    ruleRewrite.implicitLocals =
                            Map.of(
                                    rule.binderName(),
                                    PbsAst.TypeRef.simple(request.name(), rule.span()));
                    var implementation =
                            new PbsAst.ImplementsDecl(
                                    ReadOnlyList.empty(),
                                    ruleRewrite.type(rule.contractType()),
                                    PbsAst.TypeRef.simple(request.name(), rule.ownerType().span()),
                                    rule.binderName(),
                                    PbsAstRewriter.map(rule.methods(), ruleRewrite::function),
                                    rule.span());
                    concrete.getOrDefault(
                                    rule.span().getFileId(), concrete.values().iterator().next())
                            .add(implementation);
                }
        }
    }

    private PbsAst.TopDecl concreteDeclaration(Request request, ConcreteRewriter rewrite) {
        var d = rewrite.declaration(request.template());
        return switch (d) {
            case PbsAst.StructDecl s ->
                    new PbsAst.StructDecl(
                            request.name(),
                            ReadOnlyList.empty(),
                            s.fields(),
                            s.methods(),
                            s.ctors(),
                            s.hasBody(),
                            s.attributes(),
                            request.origin(),
                            s.span());
            case PbsAst.ContractDecl c ->
                    new PbsAst.ContractDecl(
                            request.name(),
                            ReadOnlyList.empty(),
                            c.signatures(),
                            c.attributes(),
                            request.origin(),
                            c.span());
            case PbsAst.FunctionDecl f ->
                    new PbsAst.FunctionDecl(
                            request.name(),
                            ReadOnlyList.empty(),
                            f.parameters(),
                            f.returnKind(),
                            f.returnType(),
                            f.resultErrorType(),
                            f.attributes(),
                            f.lifecycleMarker(),
                            f.body(),
                            request.origin(),
                            f.span());
            default -> throw new IllegalStateException("Unexpected generic declaration");
        };
    }

    /**
     * Validate control flow, constructors and ordinary operations with opaque symbolic witnesses.
     * Dependencies contribute shapes only: expanding families remain an application-time concern.
     */
    private void validateSymbolicBodies() {
        for (var source : sources)
            for (var template : source.ast().topDecls()) {
                if (!(template instanceof PbsAst.StructDecl
                                || template instanceof PbsAst.FunctionDecl
                                || template instanceof PbsAst.ImplementsDecl)
                        || parameters(template).isEmpty()) continue;
                budget.visit(template.span(), 0);
                var symbolicDiagnostics = DiagnosticSink.empty();
                var probe =
                        new PbsGenericInstantiation(
                                sources, symbolicDiagnostics, surface, budget, check);
                probe.symbolicProbe = true;
                var witnesses = new ArrayList<PbsAst.TopDecl>();
                var arguments = new ArrayList<PbsAst.TypeRef>();
                var presentation = new LinkedHashMap<String, String>();
                for (int i = 0; i < parameters(template).size(); i++) {
                    var parameter = parameters(template).get(i);
                    var name = "$symbol$" + PbsContractTypes.nominal(template) + ":" + i;
                    var witness =
                            new PbsAst.StructDecl(
                                    name,
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    ReadOnlyList.empty(),
                                    false,
                                    ReadOnlyList.empty(),
                                    parameter.span());
                    witnesses.add(witness);
                    probe.types.index(witness);
                    arguments.add(PbsAst.TypeRef.simple(name, parameter.span()));
                    presentation.put(name, parameter.name());
                    presentation.put(nominalBinding(witness), parameter.name());
                }
                String callableName = null;
                if (template instanceof PbsAst.FunctionDecl f) {
                    var candidates =
                            probe.lookup(f.name(), f.span()).stream()
                                    .filter(d ->
                                            d instanceof PbsAst.FunctionDecl
                                                    && parameters(d).size()
                                                            == f.typeParameters().size())
                                    .toList();
                    callableName = probe.functionGroup(candidates, ReadOnlyList.wrap(arguments));
                }
                Request request = null;
                List<PbsAst.TopDecl> current;
                if (template instanceof PbsAst.ImplementsDecl rule) {
                    var env = probe.environment(rule, ReadOnlyList.wrap(arguments));
                    var rewrite = probe.new ConcreteRewriter(env, null, List.of());
                    var owner = rewrite.type(rule.ownerType());
                    rewrite = probe.new ConcreteRewriter(env, owner, List.of());
                    rewrite.implicitLocals = Map.of(rule.binderName(), owner);
                    var target = rewrite.type(rule.contractType());
                    probe.requiredShapes.add(target.name());
                    var methods = PbsAstRewriter.map(rule.methods(), rewrite::function);
                    current =
                            List.of(
                                    new PbsAst.ImplementsDecl(
                                            ReadOnlyList.empty(),
                                            target,
                                            owner,
                                            rule.binderName(),
                                            methods,
                                            rule.span()));
                } else {
                    request =
                            probe.request(
                                    template,
                                    ReadOnlyList.wrap(arguments),
                                    template.span(),
                                    List.of(),
                                    callableName);
                    if (request == null) continue;
                    probe.pending.remove(request);
                    probe.materialize(request);
                    current = probe.concrete.values().stream().flatMap(Collection::stream).toList();
                }
                var supplemental = new ArrayList<PbsAst.TopDecl>(witnesses);
                if (request != null) probe.addShapeImplementations(request, supplemental);
                var visible = new ArrayList<PbsAst.TopDecl>(source.visible().asList());
                visible.addAll(source.ast().topDecls().asList());
                var shapeKeys = new HashSet<String>();
                for (var declaration : visible) {
                    String alias = null;
                    if (declaration instanceof PbsAst.TypeBindingDecl b) {
                        alias = b.name();
                        declaration = b.declaration();
                    }
                    if (!parameters(declaration).isEmpty()
                            || declaration instanceof PbsAst.ImplementsDecl) continue;
                    var shape =
                            probe.shapeRewriter(
                                            Map.of(),
                                            declaration instanceof PbsAst.StructDecl
                                                            || declaration
                                                                    instanceof PbsAst.ServiceDecl
                                                    ? PbsAst.TypeRef.simple(
                                                            name(declaration), declaration.span())
                                                    : null)
                                    .declaration(declaration);
                    if (shape instanceof PbsAst.FunctionDecl f && alias != null)
                        shape =
                                new PbsAst.FunctionDecl(
                                        alias,
                                        f.parameters(),
                                        f.returnKind(),
                                        f.returnType(),
                                        f.resultErrorType(),
                                        f.attributes(),
                                        f.lifecycleMarker(),
                                        f.body(),
                                        f.span());
                    else if (alias != null)
                        shape = new PbsAst.TypeBindingDecl(alias, shape, declaration.span());
                    var shapeKey = name(shape) + ":" + shape.span();
                    if (shapeKeys.add(shapeKey)) supplemental.add(shape);
                }
                while (!probe.pending.isEmpty()) {
                    var dependency = probe.pending.removeFirst();
                    if (dependency == request) continue;
                    var fullShape =
                            dependency.template() instanceof PbsAst.FunctionDecl
                                    || dependency.template() instanceof PbsAst.ContractDecl
                                    || probe.requiredShapes.contains(dependency.name());
                    var shape =
                            fullShape
                                    ? probe.concreteDeclaration(
                                            dependency,
                                            probe.shapeRewriter(
                                                    probe.environment(
                                                            dependency.template(),
                                                            dependency.arguments()),
                                                    PbsAst.TypeRef.simple(
                                                            dependency.name(),
                                                            dependency.template().span())))
                                    : probe.anchors.get(dependency.name());
                    if (shape != null) {
                        supplemental.add(shape);
                        probe.types.index(shape);
                    }
                    probe.addShapeImplementations(dependency, supplemental);
                }
                for (var bindings : probe.argumentBindings.values())
                    for (var binding : bindings.entrySet())
                        supplemental.add(
                                new PbsAst.TypeBindingDecl(
                                        binding.getKey(), binding.getValue(), template.span()));
                var ast =
                        new PbsAst.File(
                                source.ast().imports(),
                                ReadOnlyList.wrap(current),
                                source.ast().span());
                var supplementalList = ReadOnlyList.wrap(supplemental);
                new PbsDeclarationSemanticsValidator(new NameTable())
                        .validate(ast, symbolicDiagnostics);
                new PbsFlowSemanticsValidator()
                        .validate(ast, supplementalList, surface, symbolicDiagnostics);
                for (var diagnostic : symbolicDiagnostics)
                    if (diagnostic.getSeverity().isError()) {
                        var message = diagnostic.getMessage();
                        for (var entry : presentation.entrySet())
                            message = message.replace(entry.getKey(), entry.getValue());
                        Diagnostics.error(
                                diagnostics, diagnostic.getCode(), message, diagnostic.getSpan());
                    }
            }
    }

    private void addShapeImplementations(Request request, List<PbsAst.TopDecl> output) {
        if (!(request.template() instanceof PbsAst.StructDecl template)) return;
        for (var rule : rules)
            if (!rule.typeParameters().isEmpty()
                    && types.declaration(rule.ownerType()) == template) {
                var bindings = new LinkedHashMap<String, PbsAst.TypeRef>();
                for (int i = 0; i < rule.ownerType().arguments().size(); i++)
                    bindings.put(
                            rule.ownerType().arguments().get(i).name(), request.arguments().get(i));
                var owner = PbsAst.TypeRef.simple(request.name(), template.span());
                var rewrite = shapeRewriter(bindings, owner);
                rewrite.implicitLocals = Map.of(rule.binderName(), owner);
                output.add(
                        new PbsAst.ImplementsDecl(
                                ReadOnlyList.empty(),
                                rewrite.type(rule.contractType()),
                                owner,
                                rule.binderName(),
                                PbsAstRewriter.map(rule.methods(), rewrite::function),
                                rule.span()));
            }
    }

    private ConcreteRewriter shapeRewriter(
            Map<String, PbsAst.TypeRef> bindings, PbsAst.TypeRef owner) {
        return new ConcreteRewriter(bindings, owner, List.of()) {
            @Override
            public PbsAst.FunctionDecl function(PbsAst.FunctionDecl f) {
                return new PbsAst.FunctionDecl(
                        f.name(),
                        f.typeParameters(),
                        map(f.parameters(), this::parameter),
                        f.returnKind(),
                        type(f.returnType()),
                        type(f.resultErrorType()),
                        f.attributes(),
                        f.lifecycleMarker(),
                        new PbsAst.Block(ReadOnlyList.empty(), null, f.body().span()),
                        f.applicationOrigin(),
                        f.span());
            }

            @Override
            public PbsAst.CtorDecl constructor(PbsAst.CtorDecl c) {
                return new PbsAst.CtorDecl(
                        c.name(),
                        map(c.parameters(), this::parameter),
                        new PbsAst.Block(ReadOnlyList.empty(), null, c.body().span()),
                        c.span());
            }
        };
    }

    private String functionGroup(
            List<PbsAst.TopDecl> candidates, ReadOnlyList<PbsAst.TypeRef> arguments) {
        return "$generic$fn$"
                + candidates.stream()
                        .map(PbsContractTypes::nominal)
                        .sorted()
                        .collect(Collectors.joining("$"))
                + "["
                + arguments.stream()
                        .map(types::key)
                        .map(k -> k.length() + ":" + k)
                        .collect(Collectors.joining())
                + "]";
    }

    private void checkCollisions(ReadOnlyList<PbsAst.FunctionDecl> methods, Request request) {
        var signatures = new HashMap<String, PbsAst.FunctionDecl>();
        for (var method : methods) {
            var shape = method.name() + ":" + signatureKey(method);
            var previous = signatures.putIfAbsent(shape, method);
            if (previous != null)
                error(
                        "COLLISION",
                        "Overloads collapse in "
                                + request.origin().display()
                                + ": "
                                + method.name()
                                + "; declarations at "
                                + previous.span()
                                + " and "
                                + method.span(),
                        request.origin().requestedAt());
        }
    }

    private void validateRules() {
        // Implemented below using bounded symbolic owner/target unification, independent of
        // requested applications.
        new PbsGenericCoherence(this, diagnostics).validate(rules);
    }

    private class ConcreteRewriter extends PbsAstRewriter {
        private final Map<String, PbsAst.TypeRef> bindings;
        private final PbsAst.TypeRef self;
        private final List<String> chain;
        private Map<String, PbsAst.TypeRef> locals = new HashMap<>();
        private Map<String, PbsAst.TypeRef> implicitLocals = Map.of();
        private PbsAst.TypeRef result;
        private PbsAst.TypeRef blockExpected;

        private ConcreteRewriter(
                Map<String, PbsAst.TypeRef> bindings, PbsAst.TypeRef self, List<String> chain) {
            this.bindings = Map.copyOf(bindings);
            this.self = self;
            this.chain = chain;
        }

        @Override
        public PbsAst.TopDecl declaration(PbsAst.TopDecl d) {
            if (self == null && (d instanceof PbsAst.StructDecl || d instanceof PbsAst.ServiceDecl))
                return new ConcreteRewriter(
                                bindings, PbsAst.TypeRef.simple(name(d), d.span()), chain)
                        .declaration(d);
            return super.declaration(d);
        }

        @Override
        public PbsAst.TypeRef type(PbsAst.TypeRef t) {
            if (t == null) return null;
            budget.visit(t.span(), chain.size());
            budget.store(t.span(), 64);
            if (t.kind() == PbsAst.TypeRefKind.SELF && self != null) return self;
            if (t.kind() == PbsAst.TypeRefKind.SIMPLE && bindings.containsKey(t.name())) {
                if (!t.arguments().isEmpty())
                    error("PARAMETER", "Type parameter cannot be applied", t.span());
                return bindings.get(t.name());
            }
            var rewritten = super.type(t);
            var declaration = types.declaration(rewritten);
            if (rewritten.kind() == PbsAst.TypeRefKind.SIMPLE
                    && declaration != null
                    && !parameters(declaration).isEmpty()) {
                var request = request(declaration, rewritten.arguments(), t.span(), chain, null);
                return request == null
                        ? PbsAst.TypeRef.error(t.span())
                        : PbsAst.TypeRef.simple(request.name(), t.span());
            }
            return rewritten;
        }

        @Override
        public PbsAst.FunctionDecl function(PbsAst.FunctionDecl f) {
            var previousLocals = locals;
            var previousResult = result;
            locals = new HashMap<>(implicitLocals);
            f.parameters().forEach(p -> locals.put(p.name(), type(p.typeRef())));
            result = type(f.returnType());
            try {
                return super.function(f);
            } finally {
                locals = previousLocals;
                result = previousResult;
            }
        }

        @Override
        public PbsAst.CtorDecl constructor(PbsAst.CtorDecl c) {
            var previous = locals;
            var oldResult = result;
            locals = new HashMap<>();
            c.parameters().forEach(p -> locals.put(p.name(), type(p.typeRef())));
            result = null;
            try {
                return super.constructor(c);
            } finally {
                locals = previous;
                result = oldResult;
            }
        }

        @Override
        public PbsAst.Block block(PbsAst.Block b) {
            if (b == null) return null;
            var previous = locals;
            locals = new HashMap<>(locals);
            try {
                return new PbsAst.Block(
                        map(b.statements(), this::statement),
                        expression(b.tailExpression(), blockExpected),
                        b.span());
            } finally {
                locals = previous;
            }
        }

        @Override
        public PbsAst.Statement statement(PbsAst.Statement s) {
            budget.visit(s.span(), chain.size());
            budget.store(s.span(), 64);
            if (s instanceof PbsAst.IfStatement i
                    && i.bindingName() != null
                    && i.bindingName().startsWith("$iterate_array_")
                    && i.condition() instanceof PbsAst.SomeExpr some
                    && i.thenBlock().statements().size() == 1
                    && i.thenBlock().statements().getFirst() instanceof PbsAst.ForStatement loop) {
                var source = expression(some.value());
                var sourceType = infer(source);
                var declaration = types.declaration(sourceType);
                var origin = PbsContractTypes.applicationOrigin(declaration);
                var original = origin == null ? declaration : origin.declaration();
                if (original == null && sourceType != null && sourceType.name() != null) {
                    original =
                            instances.values().stream()
                                    .filter(r -> r.name().equals(sourceType.name()))
                                    .map(Request::template)
                                    .findFirst()
                                    .orElse(null);
                }
                if (PbsSdkCollections.isList(original)
                        || PbsSdkCollections.isStack(original)
                        || PbsSdkCollections.isQueue(original)) {
                    var span = i.span();
                    var generated = new Span(span.getFileId(), span.getStart(), span.getStart());
                    var receiver = new PbsAst.IdentifierExpr(i.bindingName(), span);
                    String versionName = i.bindingName() + "_version";
                    var version =
                            new PbsAst.CallExpr(
                                    new PbsAst.MemberExpr(receiver, "_iterationVersion", generated),
                                    ReadOnlyList.empty(),
                                    span);
                    var capture =
                            new PbsAst.LetStatement(
                                    false, versionName, generated, null, version, generated);
                    var limit =
                            new PbsAst.CallExpr(
                                    new PbsAst.MemberExpr(receiver, "_iterationLimit", generated),
                                    ReadOnlyList.wrap(
                                            List.of(new PbsAst.IdentifierExpr(versionName, span))),
                                    span);
                    var body = loop.body();
                    if (!PbsSdkCollections.isList(original)
                            && body.statements().getFirst() instanceof PbsAst.IfStatement item) {
                        var read =
                                new PbsAst.CallExpr(
                                        new PbsAst.MemberExpr(receiver, "_iterationAt", generated),
                                        ReadOnlyList.wrap(
                                                List.of(
                                                        new PbsAst.IdentifierExpr(
                                                                loop.iteratorName(), span))),
                                        span);
                        var present =
                                new PbsAst.IfStatement(
                                        read,
                                        item.thenBlock(),
                                        item.elseIf(),
                                        item.elseBlock(),
                                        item.span(),
                                        item.bindingName(),
                                        item.bindingSpan());
                        body =
                                new PbsAst.Block(
                                        ReadOnlyList.wrap(List.of(present)), null, body.span());
                    }
                    var guarded =
                            new PbsAst.ForStatement(
                                    loop.iteratorName(),
                                    loop.iteratorType(),
                                    loop.fromExpression(),
                                    limit,
                                    loop.stepExpression(),
                                    body,
                                    loop.span());
                    var block =
                            new PbsAst.Block(
                                    ReadOnlyList.wrap(List.of(capture, guarded)),
                                    null,
                                    i.thenBlock().span());
                    s =
                            new PbsAst.IfStatement(
                                    new PbsAst.SomeExpr(source, some.span()),
                                    block,
                                    i.elseIf(),
                                    i.elseBlock(),
                                    i.span(),
                                    i.bindingName(),
                                    i.bindingSpan());
                } else if (original instanceof PbsAst.ContractDecl contract
                        && "Cursor".equals(contract.name())
                        && loop.body().statements().getFirst() instanceof PbsAst.IfStatement item) {
                    s =
                            cursorIteration(
                                    source,
                                    item,
                                    i.span(),
                                    i.bindingName(),
                                    i.bindingSpan(),
                                    false);
                } else if ((PbsSdkCollections.isLinked(original)
                                || PbsSdkCollections.isSet(original)
                                || PbsSdkCollections.isMap(original))
                        && loop.body().statements().getFirst() instanceof PbsAst.IfStatement item) {
                    var generated =
                            new Span(
                                    i.span().getFileId(), i.span().getStart(), i.span().getStart());
                    var live =
                            new PbsAst.CallExpr(
                                    new PbsAst.MemberExpr(source, "_iterationCursor", generated),
                                    ReadOnlyList.empty(),
                                    i.span());
                    s =
                            cursorIteration(
                                    live, item, i.span(), i.bindingName(), i.bindingSpan(), true);
                }
            }
            if (s instanceof PbsAst.LetStatement l) {
                var expected = type(l.explicitType());
                var value = expression(l.initializer(), expected);
                locals.put(l.name(), expected == null ? infer(value) : expected);
                return new PbsAst.LetStatement(
                        l.isConst(), l.name(), l.nameSpan(), expected, value, l.span());
            }
            if (s instanceof PbsAst.IfStatement i && i.bindingName() != null) {
                var condition = expression(i.condition());
                var optional = infer(condition);
                var previous = locals;
                locals = new HashMap<>(locals);
                PbsAst.Block thenBlock;
                try {
                    if (optional != null && optional.kind() == PbsAst.TypeRefKind.OPTIONAL) {
                        locals.put(i.bindingName(), optional.inner());
                        if (symbolicProbe && optional.inner().name() != null)
                            requiredShapes.add(optional.inner().name());
                    }
                    thenBlock = block(i.thenBlock());
                } finally {
                    locals = previous;
                }
                return new PbsAst.IfStatement(
                        condition,
                        thenBlock,
                        i.elseIf() == null ? null : (PbsAst.IfStatement) statement(i.elseIf()),
                        block(i.elseBlock()),
                        i.span(),
                        i.bindingName(),
                        i.bindingSpan());
            }
            if (s instanceof PbsAst.ReturnStatement r)
                return new PbsAst.ReturnStatement(expression(r.value(), result), r.span());
            if (s instanceof PbsAst.AssignStatement a) {
                var target = a.target().expression();
                if (target == null && !a.target().pathSegments().isEmpty()) {
                    target =
                            a.target().rootName().equals("this")
                                    ? new PbsAst.ThisExpr(a.target().span())
                                    : new PbsAst.IdentifierExpr(
                                            a.target().rootName(), a.target().span());
                    for (var member : a.target().pathSegments())
                        target = new PbsAst.MemberExpr(target, member, a.target().span());
                }
                var expected = target == null ? locals.get(a.target().rootName()) : infer(target);
                if (target instanceof PbsAst.IndexExpr
                        && expected != null
                        && expected.kind() == PbsAst.TypeRefKind.OPTIONAL)
                    expected = expected.inner();
                return new PbsAst.AssignStatement(
                        a.target(), a.operator(), expression(a.value(), expected), a.span());
            }
            return super.statement(s);
        }

        private PbsAst.Statement cursorIteration(
                PbsAst.Expression source,
                PbsAst.IfStatement item,
                Span span,
                String name,
                Span syntheticBinding,
                boolean verifyAtEnd) {
            var cursor = new PbsAst.IdentifierExpr(name, span);
            var currentName = name + "_current";
            var doneName = name + "_done";
            var firstName = name + "_first";
            var current =
                    new PbsAst.CallExpr(
                            new PbsAst.MemberExpr(cursor, "current", span),
                            ReadOnlyList.empty(),
                            span);
            var next =
                    new PbsAst.CallExpr(
                            new PbsAst.MemberExpr(cursor, "next", span),
                            ReadOnlyList.empty(),
                            span);
            var hasNext =
                    new PbsAst.CallExpr(
                            new PbsAst.MemberExpr(cursor, "hasNext", span),
                            ReadOnlyList.empty(),
                            span);
            var nextBlock =
                    new PbsAst.Block(
                            ReadOnlyList.wrap(List.of(new PbsAst.ExpressionStatement(next, span))),
                            null,
                            span);
            var finish =
                    new PbsAst.AssignStatement(
                            new PbsAst.LValue(doneName, ReadOnlyList.empty(), span),
                            PbsAst.AssignOperator.ASSIGN,
                            new PbsAst.BoolLiteralExpr(true, span),
                            span);
            var finishBlock = new PbsAst.Block(ReadOnlyList.wrap(List.of(finish)), null, span);
            var generated = new Span(span.getFileId(), span.getStart(), span.getStart());
            var capture =
                    new PbsAst.LetStatement(
                            false, currentName, generated, null, current, generated);
            var advance = new PbsAst.IfStatement(hasNext, nextBlock, null, finishBlock, generated);
            var advanceBlock =
                    new PbsAst.Block(ReadOnlyList.wrap(List.of(advance)), null, generated);
            var afterFirst =
                    new PbsAst.IfStatement(
                            new PbsAst.UnaryExpr(
                                    "!",
                                    new PbsAst.IdentifierExpr(firstName, generated),
                                    generated),
                            advanceBlock,
                            null,
                            null,
                            generated);
            var markFirst =
                    new PbsAst.AssignStatement(
                            new PbsAst.LValue(firstName, ReadOnlyList.empty(), generated),
                            PbsAst.AssignOperator.ASSIGN,
                            new PbsAst.BoolLiteralExpr(false, generated),
                            generated);
            var present =
                    new PbsAst.IfStatement(
                            new PbsAst.IdentifierExpr(currentName, span),
                            item.thenBlock(),
                            null,
                            null,
                            span,
                            item.bindingName(),
                            item.bindingSpan());
            var visitBlock =
                    new PbsAst.Block(
                            ReadOnlyList.wrap(List.of(capture, present)),
                            null,
                            item.thenBlock().span());
            var visit =
                    new PbsAst.IfStatement(
                            new PbsAst.UnaryExpr(
                                    "!", new PbsAst.IdentifierExpr(doneName, generated), generated),
                            visitBlock,
                            null,
                            null,
                            item.thenBlock().span());
            var loopBody =
                    new PbsAst.Block(
                            ReadOnlyList.wrap(List.of(afterFirst, markFirst, visit)),
                            null,
                            item.thenBlock().span());
            var condition =
                    new PbsAst.UnaryExpr("!", new PbsAst.IdentifierExpr(doneName, span), span);
            var loop = new PbsAst.WhileStatement(condition, loopBody, span);
            var done =
                    new PbsAst.LetStatement(
                            false,
                            doneName,
                            generated,
                            null,
                            new PbsAst.BoolLiteralExpr(false, span),
                            generated);
            var first =
                    new PbsAst.LetStatement(
                            false,
                            firstName,
                            generated,
                            null,
                            new PbsAst.BoolLiteralExpr(true, generated),
                            generated);
            var statements = new ArrayList<PbsAst.Statement>();
            statements.add(done);
            statements.add(first);
            statements.add(loop);
            if (verifyAtEnd)
                statements.add(
                        new PbsAst.LetStatement(false, name + "_check", span, null, current, span));
            var contents = new PbsAst.Block(ReadOnlyList.wrap(statements), null, span);
            return new PbsAst.IfStatement(
                    new PbsAst.SomeExpr(source, span),
                    contents,
                    null,
                    null,
                    span,
                    name,
                    syntheticBinding);
        }

        @Override
        public PbsAst.Expression expression(PbsAst.Expression e, PbsAst.TypeRef expected) {
            if (e != null) {
                budget.visit(e.span(), chain.size());
                budget.store(e.span(), 64);
            }
            if (e instanceof PbsAst.IndexExpr index) {
                var receiver = expression(index.receiver(), null);
                var owner = types.declaration(infer(receiver));
                var origin = PbsContractTypes.applicationOrigin(owner);
                var key =
                        origin != null && PbsSdkCollections.isMap(origin.declaration())
                                ? origin.arguments().getFirst()
                                : null;
                return new PbsAst.IndexExpr(receiver, expression(index.index(), key), index.span());
            }
            if (symbolicProbe && e instanceof PbsAst.MemberExpr member) {
                var receiver = infer(member.receiver());
                if (receiver != null) requiredShapes.add(receiver.name());
            }
            if (e instanceof PbsAst.CallExpr c) {
                var callee = expression(c.callee());
                var signatures = callableSignatures(callee);
                var candidates =
                        signatures.stream()
                                .filter(s -> s.parameters().size() == c.arguments().size())
                                .toList();
                var arguments = new ArrayList<PbsAst.Expression>();
                for (int i = 0; i < c.arguments().size(); i++)
                    arguments.add(
                            expression(
                                    c.arguments().get(i),
                                    candidates.size() == 1
                                            ? candidates.getFirst().parameters().get(i).typeRef()
                                            : null));
                return new PbsAst.CallExpr(
                        callee, ReadOnlyList.wrap(arguments), c.span(), c.incomplete());
            }
            if (e instanceof PbsAst.ApplyExpr a) {
                var callee = expression(a.callee());
                var signatures = callableSignatures(callee);
                PbsAst.TypeRef argumentType = null;
                if (signatures.size() == 1) {
                    var parameters = signatures.getFirst().parameters();
                    argumentType =
                            parameters.size() == 1
                                    ? parameters.getFirst().typeRef()
                                    : PbsAst.TypeRef.namedTuple(
                                            map(
                                                    parameters,
                                                    p ->
                                                            new PbsAst.NamedTypeField(
                                                                    p.name(),
                                                                    p.typeRef(),
                                                                    p.span())),
                                            a.span());
                }
                return new PbsAst.ApplyExpr(
                        callee, expression(a.argument(), argumentType), a.span());
            }
            if (e instanceof PbsAst.LambdaExpr l) {
                var previous = locals;
                var oldResult = result;
                locals = new HashMap<>(locals);
                for (var p : l.parameters()) locals.put(p.name(), type(p.typeRef()));
                result = type(l.returnType());
                try {
                    return super.expression(e, expected);
                } finally {
                    locals = previous;
                    result = oldResult;
                }
            }
            if (e instanceof PbsAst.SomeExpr s)
                return new PbsAst.SomeExpr(
                        expression(
                                s.value(),
                                expected != null && expected.kind() == PbsAst.TypeRefKind.OPTIONAL
                                        ? expected.inner()
                                        : null),
                        s.span());
            if (e instanceof PbsAst.OkExpr o)
                return new PbsAst.OkExpr(expression(o.value(), expected), o.span());
            if (e instanceof PbsAst.TupleExpr t
                    && expected != null
                    && expected.kind() == PbsAst.TypeRefKind.NAMED_TUPLE
                    && t.items().size() == expected.fields().size()) {
                var items = new ArrayList<PbsAst.TupleItem>();
                for (int i = 0; i < t.items().size(); i++) {
                    var item = t.items().get(i);
                    items.add(
                            new PbsAst.TupleItem(
                                    item.label(),
                                    expression(
                                            item.expression(), expected.fields().get(i).typeRef()),
                                    item.span()));
                }
                return new PbsAst.TupleExpr(ReadOnlyList.wrap(items), t.span());
            }
            if (e instanceof PbsAst.BlockExpr
                    || e instanceof PbsAst.IfExpr
                    || e instanceof PbsAst.SwitchExpr
                    || e instanceof PbsAst.HandleExpr) {
                var previous = blockExpected;
                blockExpected = expected;
                try {
                    return super.expression(e, expected);
                } finally {
                    blockExpected = previous;
                }
            }
            if (e instanceof PbsAst.IdentifierExpr i && i.applied()) {
                if (locals.containsKey(i.name())) {
                    error(
                            "FUNCTION_ARGUMENTS",
                            "Type arguments apply only to named generic free functions",
                            i.span());
                    return i;
                }
                var arguments = map(i.typeArguments(), this::type);
                var candidates =
                        lookup(i.name(), i.span()).stream()
                                .filter(d ->
                                        d instanceof PbsAst.FunctionDecl
                                                && !parameters(d).isEmpty()
                                                && parameters(d).size() == arguments.size())
                                .toList();
                if (candidates.isEmpty()) {
                    error(
                            "FUNCTION_ARITY",
                            "No generic free function "
                                    + i.name()
                                    + " accepts "
                                    + arguments.size()
                                    + " type argument(s)",
                            i.span());
                    return i;
                }
                var group = functionGroup(candidates, arguments);
                var signatures = new HashSet<String>();
                for (var candidate : candidates) {
                    var request = request(candidate, arguments, i.span(), chain, group);
                    if (request == null) continue;
                    var original = (PbsAst.FunctionDecl) candidate;
                    var env = environment(candidate, arguments);
                    var substituted =
                            new PbsAst.FunctionDecl(
                                    original.name(),
                                    map(
                                            original.parameters(),
                                            p ->
                                                    new PbsAst.Parameter(
                                                            p.name(),
                                                            PbsTypeSubstitution.substitute(
                                                                    p.typeRef(), env),
                                                            p.span())),
                                    original.returnKind(),
                                    PbsTypeSubstitution.substitute(original.returnType(), env),
                                    PbsTypeSubstitution.substitute(original.resultErrorType(), env),
                                    original.attributes(),
                                    original.lifecycleMarker(),
                                    original.body(),
                                    original.span());
                    var signature = signatureKey(substituted);
                    if (!signatures.add(signature))
                        error(
                                "COLLISION",
                                "Generic overload signatures collapse in " + i.name(),
                                i.span());
                }
                return new PbsAst.IdentifierExpr(
                        group, ReadOnlyList.empty(), false, i.span(), i.authoredName());
            }
            if (e instanceof PbsAst.IdentifierExpr i
                    && !i.applied()
                    && !locals.containsKey(i.name())) {
                var functions =
                        lookup(i.name(), i.span()).stream()
                                .filter(d -> d instanceof PbsAst.FunctionDecl)
                                .toList();
                if (!functions.isEmpty()
                        && functions.stream().allMatch(d -> !parameters(d).isEmpty()))
                    error(
                            "FUNCTION_ARGUMENTS",
                            "Generic function " + i.name() + " requires explicit type arguments",
                            i.span());
            }
            if (e instanceof PbsAst.NewExpr n && !n.typeName().equals("array")) {
                var raw = PbsAst.TypeRef.simple(n.typeName(), n.span());
                var declaration = types.declaration(raw);
                if (bindings.containsKey(n.typeName())) {
                    error("CONSTRUCTION", "A type parameter has no implicit constructor", n.span());
                    return n;
                }
                if (declaration instanceof PbsAst.StructDecl s && !s.typeParameters().isEmpty()) {
                    var applied = n.explicitType();
                    if (applied == null) {
                        var context = expected;
                        while (context != null && context.kind() == PbsAst.TypeRefKind.GROUP)
                            context = context.inner();
                        var target = context == null ? null : types.declaration(context);
                        var origin = PbsContractTypes.applicationOrigin(target);
                        if (origin != null && origin.declaration() == declaration)
                            applied =
                                    PbsAst.TypeRef.applied(
                                            n.typeName(), origin.arguments(), n.span());
                        else if (context != null
                                && target == declaration
                                && !context.arguments().isEmpty()) applied = context;
                        else {
                            error(
                                    "CONTEXT",
                                    "Construction of "
                                            + n.typeName()
                                            + " requires explicit arguments or an expected application",
                                    n.span());
                            return n;
                        }
                    }
                    var concreteType = type(applied);
                    if ((PbsSdkCollections.isSet(s) || PbsSdkCollections.isMap(s))
                            && n.arguments().isEmpty()
                            && !symbolicProbe) {
                        var owner = types.declaration(concreteType);
                        var origin = PbsContractTypes.applicationOrigin(owner);
                        if (origin != null
                                && !PbsSdkCollections.hasDefaultIdentity(
                                        origin.arguments().getFirst(), types))
                            error(
                                    PbsSdkCollections.isMap(s)
                                            ? "MAP_IDENTITY_REQUIRED"
                                            : "SET_IDENTITY_REQUIRED",
                                    "This collection key/element type requires an explicit Identity strategy",
                                    n.span());
                    }
                    if (symbolicProbe) requiredShapes.add(concreteType.name());
                    var constructor =
                            PbsSdkCollections.isCollection(s) && n.ctorName() == null
                                    ? "make"
                                    : n.ctorName();
                    if (constructor != null
                            && s.ctors().stream()
                                    .noneMatch(c ->
                                            c.name().equals(constructor)
                                                    && c.parameters().size()
                                                            == n.arguments().size())) {
                        error(
                                "CONSTRUCTOR_ARITY",
                                "No constructor '"
                                        + constructor
                                        + "' with "
                                        + n.arguments().size()
                                        + " argument(s) for "
                                        + name(s),
                                n.span());
                    }
                    var fields =
                            constructorParameters(concreteType, constructor, n.arguments().size());
                    var arguments = new ArrayList<PbsAst.Expression>();
                    for (int i = 0; i < n.arguments().size(); i++)
                        arguments.add(
                                expression(
                                        n.arguments().get(i),
                                        fields.size() == n.arguments().size()
                                                ? fields.get(i).typeRef()
                                                : null));
                    return new PbsAst.NewExpr(
                            concreteType.name(),
                            constructor,
                            ReadOnlyList.wrap(arguments),
                            null,
                            false,
                            n.typeNameSpan(),
                            n.span(),
                            n.authoredTypeName());
                }
            }
            return super.expression(e, expected);
        }

        private PbsAst.TypeRef infer(PbsAst.Expression e) {
            return switch (e) {
                case PbsAst.IdentifierExpr i -> locals.get(i.name());
                case PbsAst.ThisExpr t -> self;
                case PbsAst.NewExpr n ->
                        n.explicitType() != null
                                ? n.explicitType()
                                : PbsAst.TypeRef.simple(n.typeName(), n.span());
                case PbsAst.IndexExpr i -> {
                    var receiver = infer(i.receiver());
                    var declaration = types.declaration(receiver);
                    var origin = PbsContractTypes.applicationOrigin(declaration);
                    if (origin != null && PbsSdkCollections.hasIndexer(origin.declaration()))
                        yield PbsAst.TypeRef.optional(
                                origin.arguments()
                                        .get(PbsSdkCollections.isMap(origin.declaration()) ? 1 : 0),
                                i.span());
                    if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.ROM_ARRAY)
                        yield receiver.inner();
                    if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.ROM_MAP)
                        yield PbsAst.TypeRef.optional(receiver.inner(), i.span());
                    yield receiver != null && receiver.kind() == PbsAst.TypeRefKind.ARRAY
                            ? PbsAst.TypeRef.optional(receiver.inner(), i.span())
                            : null;
                }
                case PbsAst.GroupExpr g -> infer(g.expression());
                case PbsAst.SomeExpr s -> {
                    var value = infer(s.value());
                    yield value == null ? null : PbsAst.TypeRef.optional(value, s.span());
                }
                case PbsAst.CallExpr c -> {
                    var callables = callableSignatures(c.callee());
                    yield callables.size() == 1 ? callables.getFirst().returnType() : null;
                }
                case PbsAst.MemberExpr m -> {
                    var receiver = infer(m.receiver());
                    if (symbolicProbe && receiver != null) requiredShapes.add(receiver.name());
                    var declaration = types.declaration(receiver);
                    var origin = PbsContractTypes.applicationOrigin(declaration);
                    if (origin != null) declaration = origin.declaration();
                    if (declaration instanceof PbsAst.StructDecl s) {
                        var field =
                                s.fields().stream()
                                        .filter(f -> f.name().equals(m.memberName()))
                                        .findFirst();
                        yield field.isEmpty()
                                ? null
                                : origin == null
                                        ? field.get().typeRef()
                                        : new ConcreteRewriter(
                                                        environment(s, origin.arguments()),
                                                        receiver,
                                                        chain)
                                                .type(field.get().typeRef());
                    }
                    yield null;
                }
                case null, default -> null;
            };
        }

        private List<PbsAst.FunctionSignature> callableSignatures(PbsAst.Expression expression) {
            if (expression instanceof PbsAst.IdentifierExpr i) {
                var local = locals.get(i.name());
                if (local != null && local.kind() == PbsAst.TypeRefKind.FN)
                    return List.of(
                            new PbsAst.FunctionSignature(
                                    i.name(),
                                    map(
                                            local.fields(),
                                            f ->
                                                    new PbsAst.Parameter(
                                                            f.label(), f.typeRef(), f.span())),
                                    PbsAst.ReturnKind.PLAIN,
                                    local.inner(),
                                    null,
                                    ReadOnlyList.empty(),
                                    i.span()));
                var requests =
                        instances.values().stream()
                                .filter(r ->
                                        r.name().equals(i.name())
                                                && r.template() instanceof PbsAst.FunctionDecl)
                                .toList();
                if (!requests.isEmpty())
                    return requests.stream()
                            .map(r -> {
                                var f = (PbsAst.FunctionDecl) r.template();
                                return new ConcreteRewriter(
                                                environment(f, r.arguments()), null, r.chain())
                                        .signature(signature(f));
                            })
                            .toList();
                return lookup(i.name(), i.span()).stream()
                        .filter(d -> d instanceof PbsAst.FunctionDecl && parameters(d).isEmpty())
                        .map(d -> signature((PbsAst.FunctionDecl) d))
                        .toList();
            }
            if (expression instanceof PbsAst.MemberExpr member) {
                var receiver = infer(member.receiver());
                if (symbolicProbe && receiver != null) requiredShapes.add(receiver.name());
                var d = types.declaration(receiver);
                if (d == null && member.receiver() instanceof PbsAst.IdentifierExpr i)
                    d = lookup(i.name(), i.span()).stream().findFirst().orElse(null);
                var origin = PbsContractTypes.applicationOrigin(d);
                if (origin != null) d = origin.declaration();
                var signatures =
                        switch (d) {
                            case PbsAst.StructDecl s ->
                                    s.methods().stream().map(this::signature).toList();
                            case PbsAst.ServiceDecl s ->
                                    s.methods().stream().map(this::signature).toList();
                            case PbsAst.ContractDecl c -> c.signatures().asList();
                            case PbsAst.HostDecl h -> h.signatures().asList();
                            case PbsAst.BuiltinTypeDecl b -> b.signatures().asList();
                            case null, default -> List.<PbsAst.FunctionSignature>of();
                        };
                var rewrite =
                        origin == null
                                ? this
                                : new ConcreteRewriter(
                                        environment(d, origin.arguments()), receiver, chain);
                return signatures.stream()
                        .filter(s -> s.name().equals(member.memberName()))
                        .map(rewrite::signature)
                        .toList();
            }
            return List.of();
        }

        private PbsAst.FunctionSignature signature(PbsAst.FunctionDecl f) {
            return new PbsAst.FunctionSignature(
                    f.name(),
                    f.parameters(),
                    f.returnKind(),
                    f.returnType(),
                    f.resultErrorType(),
                    f.attributes(),
                    f.span());
        }

        private ReadOnlyList<PbsAst.Parameter> constructorParameters(
                PbsAst.TypeRef owner, String constructor, int arity) {
            var d = types.declaration(owner);
            var origin = PbsContractTypes.applicationOrigin(d);
            if (origin != null) d = origin.declaration();
            if (!(d instanceof PbsAst.StructDecl s)) return ReadOnlyList.empty();
            var rewrite =
                    origin == null
                            ? this
                            : new ConcreteRewriter(
                                    environment(s, origin.arguments()), owner, chain);
            if (constructor == null)
                return map(
                        s.fields(),
                        f -> new PbsAst.Parameter(f.name(), rewrite.type(f.typeRef()), f.span()));
            var candidates =
                    s.ctors().stream()
                            .filter(c ->
                                    c.name().equals(constructor) && c.parameters().size() == arity)
                            .toList();
            return candidates.size() == 1
                    ? map(candidates.getFirst().parameters(), rewrite::parameter)
                    : ReadOnlyList.empty();
        }
    }

    void error(String suffix, String message, Span span) {
        Diagnostics.error(diagnostics, "E_SEM_GENERIC_" + suffix, message, span);
    }
}
