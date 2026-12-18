package p.studio.compiler.pbs;

import java.util.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

/** Checks template capabilities in their definition environment, before concrete specialization. */
final class PbsGenericTemplateValidator {
    private static final Set<String> BUILTINS =
            Set.of("int", "long", "float", "bool", "str", "Addressable");

    private record Callable(ReadOnlyList<PbsAst.Parameter> parameters, PbsAst.TypeRef result) {}

    private final PbsGenericInstantiation context;

    PbsGenericTemplateValidator(PbsGenericInstantiation context, DiagnosticSink diagnostics) {
        this.context = context;
    }

    void validate(List<PbsGenericInstantiation.Source> sources) {
        for (var source : sources)
            for (var d : source.ast().topDecls()) {
                if (PbsGenericInstantiation.parameters(d).isEmpty()) continue;
                var body = new SymbolicBody(d);
                body.declaration(d);
            }
    }

    private final class SymbolicBody extends PbsAstRewriter {
        private final Set<String> parameters;
        private final PbsAst.TypeRef owner;
        private Map<String, PbsAst.TypeRef> locals = new HashMap<>();
        private final IdentityHashMap<PbsAst.Expression, PbsAst.TypeRef> inferred =
                new IdentityHashMap<>();
        private PbsAst.TypeRef result;
        private boolean selfAllowed;

        SymbolicBody(PbsAst.TopDecl template) {
            parameters =
                    new HashSet<>(
                            PbsGenericInstantiation.parameters(template).stream()
                                    .map(PbsAst.TypeParameter::name)
                                    .toList());
            owner =
                    switch (template) {
                        case PbsAst.StructDecl s ->
                                PbsAst.TypeRef.applied(
                                        s.name(),
                                        map(
                                                s.typeParameters(),
                                                p -> PbsAst.TypeRef.simple(p.name(), p.span())),
                                        s.span());
                        case PbsAst.ImplementsDecl i -> i.ownerType();
                        default -> null;
                    };
            if (template instanceof PbsAst.ImplementsDecl i)
                locals.put(i.binderName(), i.ownerType());
        }

        @Override
        public PbsAst.TypeRef type(PbsAst.TypeRef t) {
            if (t == null) return null;
            context.budget().visit(t.span(), 0);
            if (t.kind() == PbsAst.TypeRefKind.SELF && !selfAllowed)
                context.error(
                        "SELF",
                        "Self is only valid in existing owner method/constructor scopes",
                        t.span());
            if (t.kind() == PbsAst.TypeRefKind.ARRAY
                    && t.inner() != null
                    && (t.inner().kind() == PbsAst.TypeRefKind.OPTIONAL
                            || t.inner().kind() == PbsAst.TypeRefKind.UNIT))
                context.error(
                        "POSITION", "Array elements must be non-optional value types", t.span());
            if (t.kind() == PbsAst.TypeRefKind.SIMPLE) {
                if (parameters.contains(t.name())) {
                    if (!t.arguments().isEmpty())
                        context.error("PARAMETER", "Type parameter cannot be applied", t.span());
                } else {
                    var declaration = context.declaration(t);
                    if (declaration == null && !BUILTINS.contains(t.name()))
                        context.error(
                                "PARAMETER",
                                "Unresolved type or undeclared parameter " + t.name(),
                                t.span());
                    else if (declaration != null
                            && PbsGenericInstantiation.parameters(declaration).size()
                                    != t.arguments().size())
                        context.error(
                                "ARITY",
                                "Type application requires the declaration's exact explicit arity",
                                t.span());
                }
            }
            return super.type(t);
        }

        @Override
        public PbsAst.FunctionDecl function(PbsAst.FunctionDecl f) {
            var previous = locals;
            var oldResult = result;
            var previousSelf = selfAllowed;
            selfAllowed = owner != null;
            locals = new HashMap<>(locals);
            for (var p : f.parameters()) locals.put(p.name(), p.typeRef());
            result = f.returnType();
            try {
                return super.function(f);
            } finally {
                locals = previous;
                result = oldResult;
                selfAllowed = previousSelf;
            }
        }

        @Override
        public PbsAst.CtorDecl constructor(PbsAst.CtorDecl c) {
            var previous = locals;
            var previousSelf = selfAllowed;
            selfAllowed = owner != null;
            locals = new HashMap<>(locals);
            for (var p : c.parameters()) locals.put(p.name(), p.typeRef());
            try {
                return super.constructor(c);
            } finally {
                locals = previous;
                selfAllowed = previousSelf;
            }
        }

        @Override
        public PbsAst.Block block(PbsAst.Block b) {
            var previous = locals;
            locals = new HashMap<>(locals);
            try {
                return super.block(b);
            } finally {
                locals = previous;
            }
        }

        @Override
        public PbsAst.Statement statement(PbsAst.Statement s) {
            if (s instanceof PbsAst.IfStatement branch && branch.bindingName() != null) {
                var optional = infer(branch.condition(), null);
                while (optional != null && optional.kind() == PbsAst.TypeRefKind.GROUP)
                    optional = optional.inner();
                var previous = locals;
                locals = new HashMap<>(locals);
                try {
                    if (optional != null && optional.kind() == PbsAst.TypeRefKind.OPTIONAL)
                        locals.put(branch.bindingName(), optional.inner());
                    block(branch.thenBlock());
                } finally {
                    locals = previous;
                }
                if (branch.elseIf() != null) statement(branch.elseIf());
                if (branch.elseBlock() != null) block(branch.elseBlock());
                return s;
            } else if (s instanceof PbsAst.LetStatement l) {
                var actual = infer(l.initializer(), l.explicitType());
                checkCompatible(actual, l.explicitType(), l.span());
                locals.put(l.name(), l.explicitType() == null ? actual : l.explicitType());
            } else if (s instanceof PbsAst.ReturnStatement r)
                checkCompatible(infer(r.value(), result), result, r.span());
            else if (s instanceof PbsAst.AssignStatement a) {
                var expression = a.target().expression();
                if (expression == null && !a.target().pathSegments().isEmpty()) {
                    expression =
                            a.target().rootName().equals("this")
                                    ? new PbsAst.ThisExpr(a.target().span())
                                    : new PbsAst.IdentifierExpr(
                                            a.target().rootName(), a.target().span());
                    for (var member : a.target().pathSegments())
                        expression = new PbsAst.MemberExpr(expression, member, a.target().span());
                }
                var target =
                        expression == null
                                ? locals.get(a.target().rootName())
                                : infer(expression, null);
                // Indexed writes accept the element, while indexed reads are optional.
                if (a.target().expression() instanceof PbsAst.IndexExpr
                        && target != null
                        && target.kind() == PbsAst.TypeRefKind.OPTIONAL) target = target.inner();
                checkCompatible(infer(a.value(), target), target, a.span());
                if (a.operator() != PbsAst.AssignOperator.ASSIGN && symbolic(target))
                    capability(a.span());
            }
            return super.statement(s);
        }

        @Override
        public PbsAst.Expression expression(PbsAst.Expression e, PbsAst.TypeRef expected) {
            if (e == null) return null;
            infer(e, expected);
            if (e instanceof PbsAst.LambdaExpr l) {
                var previous = locals;
                var oldResult = result;
                locals = new HashMap<>(locals);
                for (var p : l.parameters()) locals.put(p.name(), p.typeRef());
                result = l.returnType();
                try {
                    return super.expression(e, expected);
                } finally {
                    locals = previous;
                    result = oldResult;
                }
            }
            return super.expression(e, expected);
        }

        private PbsAst.TypeRef infer(PbsAst.Expression e, PbsAst.TypeRef expected) {
            if (e == null) return null;
            if (inferred.containsKey(e)) return inferred.get(e);
            context.budget().visit(e.span(), 0);
            var type = inferBody(e, expected);
            inferred.put(e, type);
            return type;
        }

        private PbsAst.TypeRef inferBody(PbsAst.Expression e, PbsAst.TypeRef expected) {
            return switch (e) {
                case PbsAst.IdentifierExpr i -> {
                    if (locals.containsKey(i.name())) {
                        if (i.applied())
                            context.error(
                                    "FUNCTION",
                                    "Only a generic free function accepts type arguments",
                                    i.span());
                        yield locals.get(i.name());
                    }
                    var candidates = functions(i);
                    if (candidates.size() == 1) {
                        var callable = candidates.getFirst();
                        yield PbsAst.TypeRef.function(
                                map(
                                        callable.parameters(),
                                        p ->
                                                new PbsAst.NamedTypeField(
                                                        null, p.typeRef(), p.span())),
                                callable.result(),
                                i.span());
                    }
                    yield null;
                }
                case PbsAst.ThisExpr t -> owner;
                case PbsAst.IntLiteralExpr i -> PbsAst.TypeRef.simple("int", e.span());
                case PbsAst.FloatLiteralExpr f -> PbsAst.TypeRef.simple("float", e.span());
                case PbsAst.BoolLiteralExpr b -> PbsAst.TypeRef.simple("bool", e.span());
                case PbsAst.StringLiteralExpr s -> PbsAst.TypeRef.simple("str", e.span());
                case PbsAst.BoundedLiteralExpr b -> PbsAst.TypeRef.simple("int", e.span());
                case PbsAst.NewExpr n -> {
                    if (parameters.contains(n.typeName())) capability(n.span());
                    var result =
                            n.explicitType() == null
                                    ? expected == null
                                            ? PbsAst.TypeRef.simple(n.typeName(), n.span())
                                            : expected
                                    : n.explicitType();
                    var d = context.declaration(result);
                    if (d != null
                            && !PbsGenericInstantiation.parameters(d).isEmpty()
                            && result.arguments().isEmpty())
                        context.error(
                                "CONTEXT",
                                "Generic construction requires an expected application or explicit type arguments",
                                n.span());
                    if (d instanceof PbsAst.StructDecl s) {
                        var env = bindings(s, result);
                        var constructor =
                                (PbsSdkCollections.isCollection(s) || PbsSdkMemcard.isBuffer(s))
                                                && n.ctorName() == null
                                        ? "make"
                                        : n.ctorName();
                        var expectedParameters =
                                constructor == null
                                        ? map(
                                                s.fields(),
                                                f ->
                                                        new PbsAst.Parameter(
                                                                f.name(),
                                                                PbsTypeSubstitution.substitute(
                                                                        f.typeRef(), env),
                                                                f.span()))
                                        : s.ctors().stream()
                                                .filter(c ->
                                                        c.name().equals(constructor)
                                                                && c.parameters().size()
                                                                        == n.arguments().size())
                                                .findFirst()
                                                .map(c ->
                                                        map(
                                                                c.parameters(),
                                                                p ->
                                                                        new PbsAst.Parameter(
                                                                                p.name(),
                                                                                PbsTypeSubstitution
                                                                                        .substitute(
                                                                                                p
                                                                                                        .typeRef(),
                                                                                                env),
                                                                                p.span())))
                                                .orElse(ReadOnlyList.empty());
                        checkArguments(
                                n.arguments(),
                                List.of(new Callable(expectedParameters, result)),
                                n.span());
                    }
                    yield result;
                }
                case PbsAst.MemberExpr m -> {
                    var receiver = infer(m.receiver(), null);
                    if (symbolic(receiver)) {
                        capability(m.span());
                        yield null;
                    }
                    var d = context.declaration(receiver);
                    if (d instanceof PbsAst.StructDecl s) {
                        var env = bindings(s, receiver);
                        var field =
                                s.fields().stream()
                                        .filter(f -> f.name().equals(m.memberName()))
                                        .findFirst();
                        if (field.isPresent())
                            yield PbsTypeSubstitution.substitute(field.get().typeRef(), env);
                    }
                    if (receiver != null
                            && (receiver.kind() == PbsAst.TypeRefKind.ARRAY
                                    || receiver.kind() == PbsAst.TypeRefKind.ROM_ARRAY)
                            && m.memberName().equals("length"))
                        yield PbsAst.TypeRef.simple("long", m.span());
                    yield null;
                }
                case PbsAst.CallExpr c -> {
                    var candidates = callables(c.callee());
                    yield checkArguments(c.arguments(), candidates, c.span());
                }
                case PbsAst.ApplyExpr a -> {
                    var candidates = callables(a.callee());
                    var args =
                            a.argument() instanceof PbsAst.TupleExpr t
                                    ? map(t.items(), PbsAst.TupleItem::expression)
                                    : a.argument() instanceof PbsAst.UnitExpr
                                            ? ReadOnlyList.<PbsAst.Expression>empty()
                                            : ReadOnlyList.wrap(List.of(a.argument()));
                    yield checkArguments(args, candidates, a.span());
                }
                case PbsAst.BinaryExpr b -> {
                    var left = infer(b.left(), null);
                    var right = infer(b.right(), null);
                    if (containsParameter(left) || containsParameter(right)) capability(b.span());
                    yield Set.of("==", "!=", "<", ">", "<=", ">=", "and", "or", "&&", "||")
                                    .contains(b.operator())
                            ? PbsAst.TypeRef.simple("bool", b.span())
                            : left;
                }
                case PbsAst.UnaryExpr u -> {
                    var value = infer(u.expression(), null);
                    if (containsParameter(value)) capability(u.span());
                    yield value;
                }
                case PbsAst.IndexExpr i -> {
                    var receiver = infer(i.receiver(), null);
                    var declaration = context.declaration(receiver);
                    if (declaration instanceof PbsAst.StructDecl s
                            && PbsSdkCollections.hasIndexer(s)) {
                        var method =
                                s.methods().stream()
                                        .filter(m -> m.name().equals("_at"))
                                        .findFirst()
                                        .orElse(null);
                        if (method != null && PbsSdkCollections.isMap(s))
                            infer(
                                    i.index(),
                                    PbsTypeSubstitution.substitute(
                                            method.parameters().getFirst().typeRef(),
                                            bindings(s, receiver)));
                        if (method != null)
                            yield PbsTypeSubstitution.substitute(
                                    method.returnType(), bindings(s, receiver));
                    }
                    if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.ROM_ARRAY)
                        yield receiver.inner();
                    if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.ROM_MAP)
                        yield PbsAst.TypeRef.optional(receiver.inner(), i.span());
                    yield receiver != null && receiver.kind() == PbsAst.TypeRefKind.ARRAY
                            ? PbsAst.TypeRef.optional(receiver.inner(), i.span())
                            : null;
                }
                case PbsAst.GroupExpr g -> infer(g.expression(), expected);
                case PbsAst.SomeExpr s -> {
                    var value = infer(s.value(), expected == null ? null : expected.inner());
                    yield value == null ? null : PbsAst.TypeRef.optional(value, s.span());
                }
                case PbsAst.NoneExpr n -> expected;
                case PbsAst.ElseExpr x -> {
                    var optional = infer(x.optionalExpression(), null);
                    yield optional == null
                            ? infer(x.fallbackExpression(), expected)
                            : optional.inner();
                }
                case PbsAst.AsExpr a -> {
                    if (symbolic(infer(a.expression(), null))) capability(a.span());
                    yield a.contractType();
                }
                case PbsAst.TupleExpr t ->
                        PbsAst.TypeRef.namedTuple(
                                map(
                                        t.items(),
                                        i ->
                                                new PbsAst.NamedTypeField(
                                                        i.label(),
                                                        infer(i.expression(), null),
                                                        i.span())),
                                t.span());
                case PbsAst.LambdaExpr l -> l.functionType();
                case PbsAst.ArrayLiteralExpr a ->
                        a.elements().isEmpty()
                                ? expected
                                : PbsAst.TypeRef.array(
                                        infer(a.elements().getFirst(), null), a.span());
                case PbsAst.BlockExpr b ->
                        b.block().tailExpression() == null
                                ? expected
                                : infer(b.block().tailExpression(), expected);
                case PbsAst.IfExpr i -> expected;
                case PbsAst.SwitchExpr s -> expected;
                case PbsAst.HandleExpr h -> expected;
                case PbsAst.PropagateExpr p -> {
                    var value = infer(p.expression(), null);
                    yield value == null ? null : value.inner();
                }
                case PbsAst.OkExpr o -> infer(o.value(), expected);
                case PbsAst.ErrExpr x -> expected;
                case PbsAst.UnitExpr u -> PbsAst.TypeRef.unit(u.span());
            };
        }

        private List<Callable> functions(PbsAst.IdentifierExpr identifier) {
            var result = new ArrayList<Callable>();
            boolean genericSeen = false;
            for (var d : context.lookup(identifier.name(), identifier.span())) {
                if (!(d instanceof PbsAst.FunctionDecl f)) continue;
                genericSeen |= !f.typeParameters().isEmpty();
                if (identifier.applied() == f.typeParameters().isEmpty()) continue;
                if (identifier.applied()
                        && f.typeParameters().size() != identifier.typeArguments().size()) continue;
                var env = new HashMap<String, PbsAst.TypeRef>();
                for (int i = 0; i < f.typeParameters().size(); i++)
                    env.put(f.typeParameters().get(i).name(), identifier.typeArguments().get(i));
                result.add(
                        new Callable(
                                map(
                                        f.parameters(),
                                        p ->
                                                new PbsAst.Parameter(
                                                        p.name(),
                                                        PbsTypeSubstitution.substitute(
                                                                p.typeRef(), env),
                                                        p.span())),
                                PbsTypeSubstitution.substitute(f.returnType(), env)));
            }
            if (result.isEmpty() && (genericSeen || identifier.applied()))
                context.error(
                        "FUNCTION_ARITY",
                        "Generic free-function references require explicit arguments of exact arity",
                        identifier.span());
            return result;
        }

        private List<Callable> callables(PbsAst.Expression callee) {
            if (callee instanceof PbsAst.IdentifierExpr i && !locals.containsKey(i.name()))
                return functions(i);
            if (callee instanceof PbsAst.MemberExpr m) {
                var receiver = infer(m.receiver(), null);
                if (symbolic(receiver)) {
                    capability(m.span());
                    return List.of();
                }
                var d = context.declaration(receiver);
                if (d == null && m.receiver() instanceof PbsAst.IdentifierExpr i)
                    d = context.lookup(i.name(), i.span()).stream().findFirst().orElse(null);
                var signatures = new ArrayList<PbsAst.FunctionSignature>();
                if (d instanceof PbsAst.ContractDecl c) signatures.addAll(c.signatures().asList());
                if (d instanceof PbsAst.StructDecl s)
                    for (var f : s.methods()) signatures.add(signature(f));
                if (d instanceof PbsAst.ServiceDecl s)
                    for (var f : s.methods()) signatures.add(signature(f));
                if (d instanceof PbsAst.HostDecl h) signatures.addAll(h.signatures().asList());
                if (d instanceof PbsAst.BuiltinTypeDecl b)
                    signatures.addAll(b.signatures().asList());
                var env = bindings(d, receiver);
                var methods =
                        signatures.stream()
                                .filter(s -> s.name().equals(m.memberName()))
                                .map(s -> {
                                    var substituted = PbsTypeSubstitution.substitute(s, env);
                                    return new Callable(
                                            substituted.parameters(), substituted.returnType());
                                })
                                .toList();
                if (!methods.isEmpty()) return methods;
            }
            var type = infer(callee, null);
            if (type != null && type.kind() == PbsAst.TypeRefKind.FN)
                return List.of(
                        new Callable(
                                map(
                                        type.fields(),
                                        f ->
                                                new PbsAst.Parameter(
                                                        f.label(), f.typeRef(), f.span())),
                                type.inner()));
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

        private Map<String, PbsAst.TypeRef> bindings(
                PbsAst.TopDecl declaration, PbsAst.TypeRef applied) {
            var result = new HashMap<String, PbsAst.TypeRef>();
            if (applied != null
                    && PbsGenericInstantiation.parameters(declaration).size()
                            == applied.arguments().size())
                for (int i = 0; i < applied.arguments().size(); i++)
                    result.put(
                            PbsGenericInstantiation.parameters(declaration).get(i).name(),
                            applied.arguments().get(i));
            return result;
        }

        private PbsAst.TypeRef checkArguments(
                ReadOnlyList<PbsAst.Expression> arguments, List<Callable> candidates, Span site) {
            var actual = arguments.stream().map(a -> infer(a, null)).toList();
            var arity =
                    candidates.stream()
                            .filter(c -> c.parameters().size() == actual.size())
                            .toList();
            var matches =
                    arity.stream()
                            .filter(c -> {
                                for (int i = 0; i < actual.size(); i++)
                                    if (!compatible(actual.get(i), c.parameters().get(i).typeRef()))
                                        return false;
                                return true;
                            })
                            .toList();
            if (matches.isEmpty() && actual.stream().anyMatch(this::containsParameter))
                context.error(
                        "SYMBOLIC_CALL",
                        "No callable accepts these symbolic arguments in the definition scope",
                        site);
            return matches.size() == 1 ? matches.getFirst().result() : null;
        }

        private boolean compatible(PbsAst.TypeRef actual, PbsAst.TypeRef expected) {
            if (actual != null && actual.kind() == PbsAst.TypeRefKind.SELF) actual = owner;
            if (expected != null && expected.kind() == PbsAst.TypeRefKind.SELF) expected = owner;
            if (actual == null
                    || expected == null
                    || (!containsParameter(actual) && !containsParameter(expected))) return true;
            return context.key(actual).equals(context.key(expected));
        }

        private void checkCompatible(PbsAst.TypeRef actual, PbsAst.TypeRef expected, Span site) {
            if (!compatible(actual, expected))
                context.error(
                        "SYMBOLIC_TYPE", "Value does not match the declared symbolic type", site);
        }

        private boolean symbolic(PbsAst.TypeRef t) {
            return t != null
                    && t.kind() == PbsAst.TypeRefKind.SIMPLE
                    && parameters.contains(t.name());
        }

        private boolean containsParameter(PbsAst.TypeRef t) {
            if (t == null) return false;
            if (symbolic(t) || containsParameter(t.inner())) return true;
            return t.arguments().stream().anyMatch(this::containsParameter)
                    || t.fields().stream().anyMatch(f -> containsParameter(f.typeRef()));
        }

        private void capability(Span site) {
            context.error(
                    "CAPABILITY",
                    "This operation is not justified for an unconstrained type parameter",
                    site);
        }
    }
}
