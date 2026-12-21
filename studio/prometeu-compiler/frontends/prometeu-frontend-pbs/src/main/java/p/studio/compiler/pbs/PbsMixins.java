package p.studio.compiler.pbs;

import java.util.*;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.ast.PbsAst.*;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsSourceBindings;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

/** Resolves composition in lexical scopes before ordinary struct and contract lowering. */
public final class PbsMixins {
    public record Source(
            File ast,
            ReadOnlyList<TopDecl> visible,
            Object module,
            boolean core,
            boolean behaviourModule,
            boolean behaviourUIModule,
            PbsSourceBindings bindings) {
        public Source(
                File ast,
                ReadOnlyList<TopDecl> visible,
                Object module,
                boolean core,
                boolean behaviourModule,
                boolean behaviourUIModule) {
            this(ast, visible, module, core, behaviourModule, behaviourUIModule, null);
        }
    }

    private final Map<FileId, Source> sources = new LinkedHashMap<>();
    private final Map<FileId, Map<String, TopDecl>> names = new HashMap<>();
    private final Map<Span, List<ImplementsDecl>> implementations = new HashMap<>();
    private final DiagnosticSink diagnostics;
    private final Map<FileId, Map<ModuleReference, Map<String, ImportItem>>> generatedImports =
            new HashMap<>();
    private final Map<Span, Map<Span, FunctionSignature>> receivedSignatures = new HashMap<>();
    private PbsContractTypes contractTypes;

    public static boolean needed(File ast) {
        if (ast.topDecls().stream()
                .anyMatch(d ->
                        d instanceof StructDecl s && s.composition() != null
                                || d instanceof ImplementsDecl i && (i.override() || i.sealed())))
            return true;
        class BaseReferenceFinder extends PbsAstRewriter {
            boolean found;

            @Override
            public Expression expression(Expression expr, TypeRef expected) {
                if (expr instanceof IdentifierExpr id && id.name().equals("base")
                        || expr instanceof LambdaExpr l
                                && l.captures().stream().anyMatch(i -> i.name().equals("base")))
                    found = true;
                return found ? expr : super.expression(expr, expected);
            }

            @Override
            public Statement statement(Statement statement) {
                if (statement instanceof AssignStatement a && "base".equals(a.target().rootName()))
                    found = true;
                return found ? statement : super.statement(statement);
            }
        }
        var finder = new BaseReferenceFinder();
        ast.topDecls().forEach(finder::declaration);
        return finder.found;
    }

    public PbsMixins(List<Source> program, DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics;
        var moduleNames = new HashMap<Object, Map<String, TopDecl>>();
        for (var source : program) {
            var file = source.ast().span().getFileId();
            sources.put(file, source);
            var scope = new HashMap<String, TopDecl>();
            if (source.bindings() != null)
                source.bindings()
                        .declarations()
                        .forEach((name, declarations) -> {
                            if (declarations.size() == 1) scope.put(name, declarations.getFirst());
                        });
            if (source.bindings() == null)
                for (var d : source.visible())
                    if (d instanceof TypeBindingDecl b) scope.put(b.name(), b.declaration());
            for (var d : source.ast().topDecls()) {
                var name = PbsGenericInstantiation.name(d);
                if (name != null) {
                    scope.put(name, d);
                    moduleNames
                            .computeIfAbsent(source.module(), ignored -> new HashMap<>())
                            .putIfAbsent(name, d);
                }
            }
            names.put(file, scope);
        }
        for (var source : program) {
            var scope = names.get(source.ast().span().getFileId());
            if (source.bindings() == null)
                moduleNames.getOrDefault(source.module(), Map.of()).forEach(scope::putIfAbsent);
        }
        // Includes aliases of ordinary functions and values, which have no TypeBindingDecl.
        for (var source : program)
            if (source.bindings() == null)
                for (var imported : source.ast().imports()) {
                    var module =
                            new ModuleReference(
                                    imported.moduleRef().project(),
                                    imported.moduleRef().pathSegments());
                    var scope = names.get(source.ast().span().getFileId());
                    for (var item : imported.items()) {
                        var declaration =
                                moduleNames.getOrDefault(module, Map.of()).get(item.name());
                        if (declaration != null)
                            scope.putIfAbsent(
                                    item.alias() == null ? item.name() : item.alias(), declaration);
                    }
                }
        for (var source : program)
            for (var d : source.ast().topDecls()) {
                if (d instanceof ImplementsDecl i
                        && lookup(i.ownerType()) instanceof StructDecl owner) {
                    implementations
                            .computeIfAbsent(owner.span(), ignored -> new ArrayList<>())
                            .add(i);
                    if ((i.override() || isMixin(owner))
                            && !Objects.equals(source.module(), source(owner).module()))
                        error(
                                "E_SEM_MIXIN_IMPL_MODULE",
                                "Declare the implementation in the owner's module",
                                i.span());
                }
            }
    }

    private Source source(TopDecl d) {
        return sources.get(d.span().getFileId());
    }

    private TopDecl lookup(TypeRef ref) {
        return names.getOrDefault(ref.span().getFileId(), Map.of()).get(ref.name());
    }

    public static boolean isMixin(TopDecl d) {
        return d instanceof StructDecl s && s.composition() != null && s.composition().mixin();
    }

    private void error(String code, String message, Span at) {
        Diagnostics.error(diagnostics, code, message, at);
    }

    private List<StructDecl> chain(StructDecl leaf) {
        var result = new ArrayList<StructDecl>();
        var visited = new HashSet<Span>();
        var layer = leaf;
        while (true) {
            if (!visited.add(layer.span())) {
                error(
                        "E_SEM_MIXIN_CYCLE",
                        "Cyclic mixin composition at " + layer.name(),
                        layer.span());
                break;
            }
            result.add(layer);
            if (layer.composition() == null || layer.composition().base() == null) break;
            var base = layer.composition().base();
            if (!(lookup(base) instanceof StructDecl parent) || !isMixin(parent)) {
                error(
                        "E_SEM_MIXIN_BASE",
                        "Expected a visible mixin named " + base.name(),
                        base.span());
                break;
            }
            layer = parent;
        }
        Collections.reverse(result);
        return result;
    }

    private boolean managed(StructDecl layer) {
        var origin = source(layer);
        return origin != null
                && origin.behaviourModule()
                && isMixin(layer)
                && layer.name().equals("Behaviour");
    }

    private boolean managedUI(StructDecl layer) {
        var origin = source(layer);
        return origin != null
                && origin.behaviourUIModule()
                && isMixin(layer)
                && layer.name().equals("BehaviourUI");
    }

    public boolean isManagedBehaviour(StructDecl declaration) {
        return !isMixin(declaration)
                && declaration.composition() != null
                && layers(declaration).stream().anyMatch(this::managed);
    }

    public boolean isManagedBehaviourUI(StructDecl declaration) {
        return !isMixin(declaration)
                && declaration.composition() != null
                && layers(declaration).stream().anyMatch(this::managedUI);
    }

    public boolean implementsContract(StructDecl declaration, ModuleReference module, String name) {
        for (var layer : layers(declaration))
            for (var impl : implementations.getOrDefault(layer.span(), List.of())) {
                if (lookup(impl.contractType()) instanceof ContractDecl contract
                        && name.equals(contract.name())
                        && module.equals(source(contract).module())) return true;
            }
        return false;
    }

    private final Map<Span, List<StructDecl>> chains = new HashMap<>();

    private List<StructDecl> layers(StructDecl declaration) {
        return chains.computeIfAbsent(declaration.span(), ignored -> chain(declaration));
    }

    /**
     * Each document retains its own source-level private names. Inherited public members keep the
     * declaration spans used by hover, references and rename.
     */
    public Map<FileId, File> editorialFiles() {
        var output = new LinkedHashMap<FileId, File>();
        for (var source : sources.values()) {
            var file = source.ast();
            var decls =
                    PbsAstRewriter.map(
                            file.topDecls(),
                            d -> {
                                if (d instanceof ImplementsDecl impl
                                        && impl.override()
                                        && lookup(impl.ownerType()) instanceof StructDecl owner
                                        && owner.composition() != null) {
                                    var previous = previousImplementation(owner, impl);
                                    if (previous != null
                                            && !previous.sealed()
                                            && lookup(impl.contractType())
                                                    instanceof ContractDecl contract) {
                                        var methodNames =
                                                contract.signatures().stream()
                                                        .map(FunctionSignature::name)
                                                        .collect(Collectors.toSet());
                                        var received =
                                                ReadOnlyList.wrap(
                                                        previous.methods().stream()
                                                                .filter(m ->
                                                                        methodNames.contains(
                                                                                m.name()))
                                                                .toList());
                                        return new ImplementsDecl(
                                                impl.typeParameters(),
                                                impl.contractType(),
                                                impl.ownerType(),
                                                impl.binderName(),
                                                impl.methods(),
                                                true,
                                                impl.sealed(),
                                                new PreviousImplementation(
                                                        previous.ownerType().name(), received),
                                                impl.span());
                                    }
                                }
                                if (!(d instanceof StructDecl s) || s.composition() == null)
                                    return d;
                                var fields = new ArrayList<StructField>();
                                var methods = new ArrayList<FunctionDecl>();
                                var origins = new LinkedHashMap<Span, String>();
                                for (var layer : layers(s)) {
                                    layer.methods()
                                            .forEach(m -> origins.put(m.span(), layer.name()));
                                    layer.fields()
                                            .forEach(f -> origins.put(f.span(), layer.name()));
                                    layer.fields().stream()
                                            .filter(f -> layer == s || f.isPublic())
                                            .forEach(fields::add);
                                    layer.methods().stream()
                                            .filter(m -> layer == s || !privateMethod(m))
                                            .forEach(methods::add);
                                }
                                return (TopDecl)
                                        new StructDecl(
                                                s.name(),
                                                s.typeParameters(),
                                                ReadOnlyList.wrap(fields),
                                                ReadOnlyList.wrap(methods),
                                                s.ctors(),
                                                s.hasBody(),
                                                s.attributes(),
                                                s.applicationOrigin(),
                                                new Composition(
                                                        isMixin(s),
                                                        s.composition().base(),
                                                        origins),
                                                s.span());
                            });
            output.put(file.span().getFileId(), new File(file.imports(), decls, file.span()));
        }
        return output;
    }

    private ImplementsDecl previousImplementation(StructDecl owner, ImplementsDecl impl) {
        ImplementsDecl previous = null;
        var key = contractKey(impl.contractType(), impl.typeParameters());
        for (var layer : layers(owner)) {
            if (layer == owner) break;
            for (var candidate : implementations.getOrDefault(layer.span(), List.of())) {
                if (contractKey(candidate.contractType(), candidate.typeParameters()).equals(key)) {
                    if (previous == null
                            ? !candidate.override()
                            : candidate.override() && !previous.sealed()) previous = candidate;
                    break;
                }
            }
        }
        return previous;
    }

    private record ContractKey(
            TypeRefKind kind,
            Object name,
            ContractKey inner,
            List<ContractKey> arguments,
            List<ContractKey> fields) {}

    private ContractKey contractKey(TypeRef type, ReadOnlyList<TypeParameter> parameters) {
        if (type == null) return null;
        if (type.kind() == TypeRefKind.GROUP) return contractKey(type.inner(), parameters);
        Object name = type.name();
        if (type.kind() == TypeRefKind.SIMPLE) {
            for (int ordinal = 0; ordinal < parameters.size(); ordinal++) {
                if (parameters.get(ordinal).name().equals(type.name()))
                    return new ContractKey(TypeRefKind.SIMPLE, ordinal, null, List.of(), List.of());
            }
            var declaration = lookup(type);
            if (declaration != null) name = declaration.span();
        }
        return new ContractKey(
                type.kind(),
                name,
                contractKey(type.inner(), parameters),
                type.arguments().stream().map(t -> contractKey(t, parameters)).toList(),
                type.fields().stream().map(f -> contractKey(f.typeRef(), parameters)).toList());
    }

    private Map<Span, FunctionSignature> receivedSignatures(ImplementsDecl previous) {
        return receivedSignatures.computeIfAbsent(
                previous.span(), ignored -> resolveReceivedSignatures(previous));
    }

    private Map<Span, FunctionSignature> resolveReceivedSignatures(ImplementsDecl previous) {
        if (contractTypes == null) {
            var empty = ReadOnlyList.<TopDecl>empty();
            contractTypes =
                    new PbsContractTypes(
                            new File(ReadOnlyList.empty(), empty, previous.span()),
                            empty,
                            diagnostics);
            for (var origin : sources.values()) {
                var originSpan = origin.ast().span();
                names.getOrDefault(originSpan.getFileId(), Map.of())
                        .forEach((name, declaration) ->
                                contractTypes.index(
                                        new TypeBindingDecl(name, declaration, originSpan)));
            }
        }
        return contractTypes.receivedImplementationSignatures(previous);
    }

    public static boolean privateMethod(FunctionDecl m) {
        return m.attributes().stream().anyMatch(a -> a.name().equals("PrivateMethod"));
    }

    public Map<FileId, File> prepare() {
        var output = new LinkedHashMap<FileId, File>();
        for (var source : sources.values()) {
            var file = source.ast();
            new PbsFlowSemanticsValidator()
                    .validateMixinFieldDefaults(file, source.visible(), diagnostics);
            var result = new ArrayList<TopDecl>();
            for (var d : file.topDecls()) {
                if (d instanceof ImplementsDecl impl) {
                    var owner = lookup(impl.ownerType());
                    boolean composed =
                            owner instanceof StructDecl struct && struct.composition() != null;
                    var previous =
                            composed && impl.override()
                                    ? previousImplementation((StructDecl) owner, impl)
                                    : null;
                    var validator = sourceValidator(source, impl, previous);
                    validator.type(impl.contractType());
                    impl.methods().forEach(validator::function);
                    if (composed) continue;
                    if (impl.override())
                        error(
                                "E_SEM_MIXIN_OVERRIDE_MISSING",
                                "Override requires a composed implementation",
                                impl.span());
                } else sourceValidator(source, null, null).declaration(d);
                if (d instanceof StructDecl s && s.composition() != null) {
                    var members = materialize(s);
                    if (!isMixin(s)) result.addAll(members);
                } else result.add(d);
            }
            var imports = new ArrayList<>(file.imports().asList());
            for (var entry :
                    generatedImports.getOrDefault(file.span().getFileId(), Map.of()).entrySet()) {
                var module = entry.getKey();
                var items = entry.getValue().entrySet().stream().map(Map.Entry::getValue).toList();
                imports.add(
                        new ImportDecl(
                                ReadOnlyList.wrap(items),
                                new ModuleRef(module.project(), module.pathSegments(), file.span()),
                                file.span()));
            }
            output.put(
                    file.span().getFileId(),
                    new File(ReadOnlyList.wrap(imports), ReadOnlyList.wrap(result), file.span()));
        }
        return output;
    }

    private BaseRewriter sourceValidator(
            Source source, ImplementsDecl impl, ImplementsDecl previous) {
        return new BaseRewriter(impl, previous, null) {
            @Override
            public TypeRef type(TypeRef ref) {
                if (ref != null && isMixin(lookup(ref)))
                    error(
                            "E_SEM_MIXIN_VALUE",
                            "A mixin can only appear in composition",
                            ref.span());
                return super.type(ref);
            }

            @Override
            public Expression expression(Expression expr, TypeRef expected) {
                if (expr instanceof NewExpr n
                        && lookup(TypeRef.simple(n.typeName(), n.span()))
                                instanceof StructDecl owner) {
                    if (isMixin(owner))
                        error("E_SEM_MIXIN_VALUE", "A mixin cannot be constructed", n.span());
                    else if (!source.core()
                            && (isManagedBehaviour(owner) || isManagedBehaviourUI(owner)))
                        error(
                                "E_SEM_BEHAVIOUR_CONSTRUCTION",
                                "The Core constructs managed behaviours",
                                n.span());
                }
                return super.expression(expr, expected);
            }
        };
    }

    private List<TopDecl> materialize(StructDecl leaf) {
        var fields = new ArrayList<StructField>();
        var methods = new ArrayList<FunctionDecl>();
        var surface = new HashMap<String, StructDecl>();
        var effective = new LinkedHashMap<ContractKey, EffectiveImplementation>();
        var retained = new HashSet<Span>();
        var constructors = leaf.ctors();
        for (var layer : layers(leaf)) {
            if (isMixin(layer) && !layer.ctors().isEmpty())
                error(
                        "E_SEM_MIXIN_CTOR",
                        "Constructors belong to the concrete struct",
                        layer.ctors().getFirst().span());
            var privateNames = new HashMap<String, String>();
            var members = new MemberRewriter(privateNames, leaf, null, null, ignored -> {});
            for (var f : layer.fields()) {
                String name = f.name();
                if (isMixin(layer) && !f.isPublic()) {
                    name = privateName(layer, f.name());
                    privateNames.put(f.name(), name);
                } else checkMember(surface, layer, name, f.span());
                fields.add(
                        new StructField(
                                name,
                                members.type(f.typeRef()),
                                f.isPublic(),
                                f.isMutable(),
                                members.expression(f.defaultValue(), members.type(f.typeRef())),
                                f.span()));
            }
            for (var m : layer.methods()) {
                if (privateMethod(m)) privateNames.put(m.name(), privateName(layer, m.name()));
                else checkMember(surface, layer, m.name(), m.span());
            }
            if (layer == leaf)
                constructors = PbsAstRewriter.map(leaf.ctors(), members::constructor);
            for (var m : layer.methods()) {
                var method = members.function(m);
                methods.add(
                        new FunctionDecl(
                                privateNames.getOrDefault(m.name(), m.name()),
                                method.typeParameters(),
                                method.parameters(),
                                method.returnKind(),
                                method.returnType(),
                                method.resultErrorType(),
                                method.attributes(),
                                method.lifecycleMarker(),
                                method.body(),
                                method.span()));
            }
            var definedHere = new HashSet<ContractKey>();
            for (var impl : implementations.getOrDefault(layer.span(), List.of())) {
                var key = contractKey(impl.contractType(), impl.typeParameters());
                if (!definedHere.add(key)) {
                    error(
                            "E_SEM_MIXIN_DUPLICATE_IMPL",
                            "Multiple implementations of this contract on " + layer.name(),
                            impl.span());
                    continue;
                }
                var entry = effective.get(key);
                var previous = entry == null ? null : entry.materialized();
                if (impl.override() && previous == null)
                    error(
                            "E_SEM_MIXIN_OVERRIDE_MISSING",
                            "Override requires an inherited implementation",
                            impl.span());
                else if (previous != null && previous.sealed())
                    error(
                            "E_SEM_MIXIN_SEALED",
                            "Cannot replace a sealed implementation",
                            impl.span());
                else if (previous != null && !impl.override())
                    error(
                            "E_SEM_MIXIN_OVERRIDE_REQUIRED",
                            "Replacing a composed implementation requires override",
                            impl.span());
                var rewriter =
                        new MemberRewriter(
                                privateNames,
                                leaf,
                                impl,
                                previous,
                                method -> {
                                    var name = previousMethodName(previous, method);
                                    if (retained.add(method.span())) {
                                        var signature =
                                                receivedSignatures(entry.original())
                                                        .get(method.span());
                                        methods.add(
                                                retain(
                                                        previous,
                                                        method,
                                                        name,
                                                        signature == null
                                                                ? null
                                                                : members.signature(signature)));
                                    }
                                });
                var parameters = layer != leaf ? leaf.typeParameters() : impl.typeParameters();
                var owner =
                        leaf.typeParameters().isEmpty()
                                ? TypeRef.simple(leaf.name(), leaf.span())
                                : TypeRef.applied(
                                        leaf.name(),
                                        PbsAstRewriter.map(
                                                leaf.typeParameters(),
                                                p -> TypeRef.simple(p.name(), p.span())),
                                        leaf.span());
                var materialized =
                        new ImplementsDecl(
                                parameters,
                                rewriter.type(impl.contractType()),
                                owner,
                                impl.binderName(),
                                PbsAstRewriter.map(impl.methods(), rewriter::function),
                                false,
                                impl.sealed(),
                                impl.span());
                effective.put(key, new EffectiveImplementation(impl, materialized));
            }
        }
        var result = new ArrayList<TopDecl>();
        result.add(
                new StructDecl(
                        leaf.name(),
                        leaf.typeParameters(),
                        ReadOnlyList.wrap(fields),
                        ReadOnlyList.wrap(methods),
                        constructors,
                        leaf.hasBody(),
                        leaf.attributes(),
                        leaf.applicationOrigin(),
                        leaf.span()));
        effective.values().forEach(entry -> result.add(entry.materialized()));
        return result;
    }

    private record EffectiveImplementation(ImplementsDecl original, ImplementsDecl materialized) {}

    private static String previousMethodName(ImplementsDecl previous, FunctionDecl method) {
        var span = previous.span();
        return "$mixinBase$"
                + span.getFileId().getId()
                + "$"
                + span.getStart()
                + "$"
                + method.name();
    }

    private static FunctionDecl retain(
            ImplementsDecl previous,
            FunctionDecl method,
            String name,
            FunctionSignature signature) {
        var span = method.span();
        var attributes = new ArrayList<>(method.attributes().asList());
        attributes.add(new Attribute("PrivateMethod", ReadOnlyList.empty(), span));

        // The call sees the contract's tuple labels while the inherited body keeps its own
        // parameter labels.
        var body = bindReceiver(method.body(), previous.binderName(), new ThisExpr(span));
        var parameters = new ArrayList<>(method.parameters().asList());
        if (signature != null && body != null) {
            var aliases = new ArrayList<Statement>();
            for (int i = 0; i < parameters.size(); i++) {
                var declared = parameters.get(i);
                var exposed = signature.parameters().get(i).typeRef();
                if (declared.typeRef().surface().equals(exposed.surface())) continue;
                var internal = "$mixinBaseArgument$" + i;
                parameters.set(i, new Parameter(internal, exposed, declared.span()));
                aliases.add(
                        new LetStatement(
                                true,
                                declared.name(),
                                Span.none(),
                                declared.typeRef(),
                                new IdentifierExpr(internal, declared.span()),
                                declared.span()));
            }
            if (!aliases.isEmpty()) {
                aliases.addAll(body.statements().asList());
                body = new Block(ReadOnlyList.wrap(aliases), body.tailExpression(), body.span());
            }
        }

        return new FunctionDecl(
                name,
                method.typeParameters(),
                ReadOnlyList.wrap(parameters),
                signature == null ? method.returnKind() : signature.returnKind(),
                signature == null ? method.returnType() : signature.returnType(),
                signature == null ? method.resultErrorType() : signature.resultErrorType(),
                ReadOnlyList.wrap(attributes),
                method.lifecycleMarker(),
                body,
                span);
    }

    private static Block bindReceiver(Block body, String name, Expression receiver) {
        if (body == null) return null;
        var statements = new ArrayList<Statement>();
        statements.add(new LetStatement(true, name, Span.none(), null, receiver, receiver.span()));
        statements.addAll(body.statements().asList());
        return new Block(ReadOnlyList.wrap(statements), body.tailExpression(), body.span());
    }

    private static String privateName(StructDecl layer, String name) {
        return "$mixin$"
                + layer.span().getFileId().getId()
                + "$"
                + layer.span().getStart()
                + "$"
                + name;
    }

    private void checkMember(
            Map<String, StructDecl> members, StructDecl layer, String name, Span span) {
        var old = members.putIfAbsent(name, layer);
        if (old != null && old != layer)
            error("E_SEM_MIXIN_MEMBER_COLLISION", "Ambiguous composed member " + name, span);
    }

    private String importedName(String name, Span usage, StructDecl leaf) {
        if (usage.getFileId().equals(leaf.span().getFileId())) return name;
        var declaration = names.getOrDefault(usage.getFileId(), Map.of()).get(name);
        if (declaration == null
                || source(declaration) == null
                || !(source(declaration).module() instanceof ModuleReference module)) return name;
        var declared = PbsGenericInstantiation.name(declaration);
        if (Objects.equals(source(declaration).module(), source(leaf).module())) return declared;
        var bindings =
                generatedImports
                        .computeIfAbsent(leaf.span().getFileId(), ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(module, ignored -> new LinkedHashMap<>());
        return bindings.computeIfAbsent(
                        declared,
                        ignored ->
                                new ImportItem(
                                        declared,
                                        "$mixinRef$"
                                                + declaration.span().getFileId().getId()
                                                + "$"
                                                + declared,
                                        usage,
                                        declaration.span()))
                .alias();
    }

    private class BaseRewriter extends PbsAstRewriter {
        private static final String RECEIVER = "$mixinBaseReceiver";
        protected final String binder;
        private final ImplementsDecl current;
        private final ImplementsDecl previous;
        private final java.util.function.Consumer<FunctionDecl> retain;
        private final boolean validate;
        protected Set<String> locals = Set.of();
        private boolean receiverNeeded;

        BaseRewriter(
                ImplementsDecl current,
                ImplementsDecl previous,
                java.util.function.Consumer<FunctionDecl> retain) {
            this.current = current;
            this.previous = previous;
            this.retain = retain;
            this.validate = retain == null;
            this.binder = current == null ? null : current.binderName();
        }

        @Override
        public FunctionDecl function(FunctionDecl f) {
            var outer = locals;
            locals = new HashSet<>();
            f.parameters().forEach(p -> locals.add(p.name()));
            if (binder != null) locals.add(binder);
            receiverNeeded = false;
            try {
                var function = super.function(f);
                if (!receiverNeeded) return function;
                return new FunctionDecl(
                        function.name(),
                        function.typeParameters(),
                        function.parameters(),
                        function.returnKind(),
                        function.returnType(),
                        function.resultErrorType(),
                        function.attributes(),
                        function.lifecycleMarker(),
                        bindReceiver(
                                function.body(), RECEIVER, new IdentifierExpr(binder, f.span())),
                        function.applicationOrigin(),
                        function.span());
            } finally {
                locals = outer;
            }
        }

        @Override
        public CtorDecl constructor(CtorDecl c) {
            var outer = locals;
            locals = new HashSet<>();
            c.parameters().forEach(p -> locals.add(p.name()));
            try {
                return super.constructor(c);
            } finally {
                locals = outer;
            }
        }

        @Override
        public Block block(Block b) {
            if (b == null) return null;
            var outer = locals;
            locals = new HashSet<>(locals);
            try {
                var statements = new ArrayList<Statement>();
                for (var stmt : b.statements()) {
                    statements.add(statement(stmt));
                    if (stmt instanceof LetStatement l) locals.add(l.name());
                }
                return new Block(
                        ReadOnlyList.wrap(statements), expression(b.tailExpression()), b.span());
            } finally {
                locals = outer;
            }
        }

        private boolean isBase(String name, Span span) {
            return "base".equals(name)
                    && !locals.contains(name)
                    && (current != null && current.override()
                            || !names.getOrDefault(span.getFileId(), Map.of()).containsKey(name));
        }

        @Override
        public Expression expression(Expression expr, TypeRef expected) {
            if (expr instanceof CallExpr call
                    && call.callee() instanceof MemberExpr member
                    && member.receiver() instanceof IdentifierExpr id
                    && !id.applied()
                    && isBase(id.name(), id.span())) {
                var arguments = map(call.arguments(), this::expression);
                if (current == null || !current.override()) {
                    invalidBaseUse(id.span());
                    return expr;
                }
                if (previous == null) {
                    if (validate)
                        error(
                                "E_SEM_MIXIN_BASE_MISSING",
                                "No inherited implementation is available for base",
                                id.span());
                    return expr;
                }
                var contract = lookup(current.contractType());
                var candidates =
                        previous.methods().stream()
                                .filter(m -> m.name().equals(member.memberName()))
                                .toList();
                if (!(contract instanceof ContractDecl declared)
                        || declared.signatures().stream()
                                .noneMatch(s -> s.name().equals(member.memberName()))
                        || candidates.isEmpty()) {
                    if (validate)
                        error(
                                "E_SEM_MIXIN_BASE_METHOD",
                                "No inherited contract method named " + member.memberName(),
                                member.span());
                    return expr;
                }
                if (retain == null) {
                    receivedSignatures(previous);
                    return expr;
                }
                receiverNeeded = true;
                candidates.forEach(retain);
                return new CallExpr(
                        new MemberExpr(
                                new IdentifierExpr(RECEIVER, id.span()),
                                previousMethodName(previous, candidates.getFirst()),
                                member.span()),
                        arguments,
                        call.span());
            }
            if (expr instanceof IdentifierExpr id && isBase(id.name(), id.span()))
                invalidBaseUse(id.span());
            if (expr instanceof LambdaExpr lambda) {
                var outer = locals;
                var outerReceiver = receiverNeeded;
                for (var capture : lambda.captures())
                    if (isBase(capture.name(), capture.span())) invalidBaseUse(capture.span());
                locals = new HashSet<>();
                lambda.captures().forEach(p -> locals.add(p.name()));
                lambda.parameters().forEach(p -> locals.add(p.name()));
                receiverNeeded = false;
                try {
                    var rewritten = (LambdaExpr) super.expression(expr, expected);
                    if (!receiverNeeded) return rewritten;
                    var captures = new ArrayList<>(rewritten.captures().asList());
                    captures.add(new IdentifierExpr(RECEIVER, lambda.span()));
                    return new LambdaExpr(
                            ReadOnlyList.wrap(captures),
                            rewritten.parameters(),
                            rewritten.returnType(),
                            rewritten.body(),
                            rewritten.span());
                } finally {
                    receiverNeeded |= outerReceiver;
                    locals = outer;
                }
            }
            return super.expression(expr, expected);
        }

        private void invalidBaseUse(Span at) {
            if (!validate) return;
            if (current != null && current.override())
                error(
                        "E_SEM_MIXIN_BASE_VALUE",
                        "Use base only to call an inherited contract method",
                        at);
            else
                error(
                        "E_SEM_MIXIN_BASE_CONTEXT",
                        "Use base only inside override implements methods",
                        at);
        }

        @Override
        public Statement statement(Statement statement) {
            if (statement instanceof ForStatement loop)
                return new ForStatement(
                        loop.iteratorName(),
                        type(loop.iteratorType()),
                        expression(loop.fromExpression()),
                        expression(loop.untilExpression()),
                        expression(loop.stepExpression()),
                        scopedBlock(loop.body(), loop.iteratorName()),
                        loop.span());
            if (statement instanceof IfStatement branch && branch.bindingName() != null)
                return new IfStatement(
                        expression(branch.condition()),
                        scopedBlock(branch.thenBlock(), branch.bindingName()),
                        branch.elseIf() == null ? null : (IfStatement) statement(branch.elseIf()),
                        block(branch.elseBlock()),
                        branch.span(),
                        branch.bindingName(),
                        branch.bindingSpan());
            if (statement instanceof AssignStatement a
                    && isBase(a.target().rootName(), a.target().span()))
                invalidBaseUse(a.target().span());
            return super.statement(statement);
        }

        private Block scopedBlock(Block b, String name) {
            var outer = locals;
            locals = new HashSet<>(outer);
            locals.add(name);
            try {
                return block(b);
            } finally {
                locals = outer;
            }
        }
    }

    private final class MemberRewriter extends BaseRewriter {
        private final Map<String, String> names;
        private final StructDecl leaf;

        MemberRewriter(
                Map<String, String> names,
                StructDecl leaf,
                ImplementsDecl current,
                ImplementsDecl previous,
                java.util.function.Consumer<FunctionDecl> retain) {
            super(current, previous, retain);
            this.names = names;
            this.leaf = leaf;
        }

        @Override
        public TypeRef type(TypeRef t) {
            var result = super.type(t);
            if (t == null || t.kind() != TypeRefKind.SIMPLE) return result;
            return new TypeRef(
                    result.kind(),
                    importedName(t.name(), t.span(), leaf),
                    result.fields(),
                    result.inner(),
                    result.arguments(),
                    t.span());
        }

        @Override
        public Expression expression(Expression expr, TypeRef expected) {
            if (expr instanceof MemberExpr m
                    && (m.receiver() instanceof ThisExpr
                            || m.receiver() instanceof IdentifierExpr id
                                    && id.name().equals(binder)))
                return new MemberExpr(
                        m.receiver(), names.getOrDefault(m.memberName(), m.memberName()), m.span());
            if (expr instanceof IdentifierExpr id && !locals.contains(id.name()))
                return new IdentifierExpr(
                        importedName(id.name(), id.span(), leaf),
                        map(id.typeArguments(), this::type),
                        id.applied(),
                        id.span(),
                        id.authoredName());
            if (expr instanceof NewExpr n)
                return new NewExpr(
                        importedName(n.typeName(), n.span(), leaf),
                        n.ctorName(),
                        map(n.arguments(), this::expression),
                        type(n.explicitType()),
                        n.diamond(),
                        n.typeNameSpan(),
                        n.span(),
                        n.authoredTypeName());
            return super.expression(expr, expected);
        }

        @Override
        public Statement statement(Statement statement) {
            var rewritten = super.statement(statement);
            if (rewritten instanceof AssignStatement a) {
                var target = a.target();
                var path = new ArrayList<>(target.pathSegments().asList());
                if (!path.isEmpty()
                        && ("this".equals(target.rootName())
                                || binder != null && binder.equals(target.rootName())))
                    path.set(0, names.getOrDefault(path.getFirst(), path.getFirst()));
                String root = target.rootName();
                if (root != null && !locals.contains(root))
                    root = importedName(root, target.span(), leaf);
                return new AssignStatement(
                        new LValue(
                                root, ReadOnlyList.wrap(path), target.span(), target.expression()),
                        a.operator(),
                        a.value(),
                        a.span());
            }
            return rewritten;
        }
    }
}
