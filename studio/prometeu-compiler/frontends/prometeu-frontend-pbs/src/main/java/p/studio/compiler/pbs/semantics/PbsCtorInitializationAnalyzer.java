package p.studio.compiler.pbs.semantics;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

/** Definite field assignment on completing paths; null denotes an unreachable exit. */
final class PbsCtorInitializationAnalyzer {
    private final PbsFlowSemanticSupport.Model model;

    PbsCtorInitializationAnalyzer(PbsFlowSemanticSupport.Model model) {
        this.model = model;
    }

    void validate(PbsAst.StructDecl owner, PbsAst.CtorDecl ctor, DiagnosticSink diagnostics) {
        var defaults =
                owner.fields().stream()
                        .filter(field -> field.defaultValue() != null)
                        .map(PbsAst.StructField::name)
                        .collect(Collectors.toUnmodifiableSet());
        var assigned = block(ctor.body(), defaults).normal();
        if (assigned == null) return;
        var missing =
                owner.fields().stream()
                        .map(PbsAst.StructField::name)
                        .filter(n -> !assigned.contains(n))
                        .toList();
        if (!missing.isEmpty())
            Diagnostics.error(
                    diagnostics,
                    "E_SEM_CTOR_FIELD_UNINITIALIZED",
                    "Every completing constructor path must assign fields: "
                            + String.join(", ", missing),
                    ctor.span());
    }

    private record Paths(Set<String> normal, Set<String> breaks, Set<String> continues) {
        static Paths normal(Set<String> fields) {
            return new Paths(fields, null, null);
        }

        Paths merge(Paths other) {
            return new Paths(
                    meet(normal, other.normal),
                    meet(breaks, other.breaks),
                    meet(continues, other.continues));
        }

        Paths then(Function<Set<String>, Paths> next) {
            if (normal == null) return this;
            var result = next.apply(normal);
            return new Paths(
                    result.normal, meet(breaks, result.breaks), meet(continues, result.continues));
        }
    }

    private static Set<String> meet(Set<String> left, Set<String> right) {
        if (left == null) return right;
        if (right == null) return left;
        var result = new HashSet<>(left);
        result.retainAll(right);
        return Set.copyOf(result);
    }

    private Paths block(PbsAst.Block block, Set<String> fields) {
        var result = Paths.normal(fields);
        if (block == null) return result;
        for (var statement : block.statements()) result = result.then(f -> statement(statement, f));
        return result.then(f -> expression(block.tailExpression(), f));
    }

    private Paths statement(PbsAst.Statement statement, Set<String> fields) {
        return switch (statement) {
            case PbsAst.LetStatement l -> expression(l.initializer(), fields);
            case PbsAst.ExpressionStatement e -> expression(e.expression(), fields);
            case PbsAst.ReturnStatement r ->
                    new Paths(null, null, null); // rejected separately in constructors
            case PbsAst.BreakStatement b -> new Paths(null, fields, null);
            case PbsAst.ContinueStatement c -> new Paths(null, null, fields);
            case PbsAst.AssignStatement a ->
                    expression(a.target().expression(), fields)
                            .then(f -> expression(a.value(), f))
                            .then(f -> {
                                var assigned = new HashSet<>(f);
                                if (a.operator() == PbsAst.AssignOperator.ASSIGN
                                        && a.target().rootName().equals("this")
                                        && a.target().pathSegments().size() == 1)
                                    assigned.add(a.target().pathSegments().getFirst());
                                return Paths.normal(Set.copyOf(assigned));
                            });
            case PbsAst.IfStatement i ->
                    expression(i.condition(), fields)
                            .then(f -> {
                                var yes = block(i.thenBlock(), f);
                                var no =
                                        i.elseIf() == null
                                                ? block(i.elseBlock(), f)
                                                : statement(i.elseIf(), f);
                                return yes.merge(no);
                            });
            case PbsAst.ForStatement loop ->
                    expression(loop.fromExpression(), fields)
                            .then(f -> expression(loop.untilExpression(), f))
                            .then(f -> expression(loop.stepExpression(), f))
                            .then(f -> Paths.normal(meet(f, block(loop.body(), f).breaks())));
            case PbsAst.WhileStatement loop ->
                    expression(loop.condition(), fields)
                            .then(f -> {
                                var body = block(loop.body(), f);
                                boolean always =
                                        unwrap(loop.condition()) instanceof PbsAst.BoolLiteralExpr b
                                                && b.value();
                                return Paths.normal(
                                        always ? body.breaks() : meet(f, body.breaks()));
                            });
        };
    }

    private Paths expression(PbsAst.Expression expression, Set<String> fields) {
        return switch (expression) {
            case null -> Paths.normal(fields);
            case PbsAst.GroupExpr g -> expression(g.expression(), fields);
            case PbsAst.BlockExpr b -> block(b.block(), fields);
            case PbsAst.IfExpr i ->
                    expression(i.condition(), fields)
                            .then(f ->
                                    block(i.thenBlock(), f)
                                            .merge(expression(i.elseExpression(), f)));
            case PbsAst.SwitchExpr s ->
                    expression(s.selector(), fields)
                            .then(f -> {
                                var result = new Paths(null, null, null);
                                for (var arm : s.arms())
                                    result = result.merge(block(arm.block(), f));
                                if (!exhaustive(s)) result = result.merge(Paths.normal(f));
                                return result;
                            });
            case PbsAst.HandleExpr h ->
                    expression(h.value(), fields)
                            .then(f -> {
                                // The successful value bypasses every handler arm.
                                var result = Paths.normal(f);
                                for (var arm : h.arms())
                                    if (arm.remapTarget() == null)
                                        result = result.merge(block(arm.block(), f));
                                return result;
                            });
            case PbsAst.ElseExpr e ->
                    expression(e.optionalExpression(), fields)
                            .then(f ->
                                    Paths.normal(f).merge(expression(e.fallbackExpression(), f)));
            case PbsAst.BinaryExpr b ->
                    expression(b.left(), fields)
                            .then(f -> {
                                var right = expression(b.right(), f);
                                return Set.of("&&", "||", "and", "or").contains(b.operator())
                                        ? Paths.normal(f).merge(right)
                                        : right;
                            });
            case PbsAst.UnaryExpr u -> expression(u.expression(), fields);
            case PbsAst.AsExpr a -> expression(a.expression(), fields);
            case PbsAst.PropagateExpr p -> expression(p.expression(), fields);
            case PbsAst.SomeExpr s -> expression(s.value(), fields);
            case PbsAst.OkExpr o -> expression(o.value(), fields);
            case PbsAst.MemberExpr m -> expression(m.receiver(), fields);
            case PbsAst.IndexExpr i ->
                    expression(i.receiver(), fields).then(f -> expression(i.index(), f));
            case PbsAst.ApplyExpr a ->
                    expression(a.callee(), fields).then(f -> expression(a.argument(), f));
            case PbsAst.CallExpr c -> expressions(c.arguments(), expression(c.callee(), fields));
            case PbsAst.NewExpr n -> expressions(n.arguments(), Paths.normal(fields));
            case PbsAst.ArrayLiteralExpr a -> expressions(a.elements(), Paths.normal(fields));
            case PbsAst.TupleExpr t -> {
                var result = Paths.normal(fields);
                for (var item : t.items())
                    result = result.then(f -> expression(item.expression(), f));
                yield result;
            }
            default ->
                    Paths.normal(fields); // literals, identifiers and deferred lambda bodies do not
                // assign fields
        };
    }

    private Paths expressions(Iterable<PbsAst.Expression> expressions, Paths result) {
        for (var expression : expressions) result = result.then(f -> expression(expression, f));
        return result;
    }

    private boolean exhaustive(PbsAst.SwitchExpr expression) {
        String enumName = null;
        var cases = new HashSet<String>();
        for (var arm : expression.arms()) {
            if (arm.pattern() instanceof PbsAst.WildcardSwitchPattern) return true;
            if (!(arm.pattern() instanceof PbsAst.EnumCaseSwitchPattern e)
                    || e.path().segments().size() != 2) return false;
            var name = e.path().segments().getFirst();
            if (enumName != null && !enumName.equals(name)) return false;
            enumName = name;
            cases.add(e.path().segments().get(1));
        }
        return enumName != null
                && model.enums.containsKey(enumName)
                && cases.containsAll(model.enums.get(enumName));
    }

    private PbsAst.Expression unwrap(PbsAst.Expression expression) {
        return expression instanceof PbsAst.GroupExpr g ? unwrap(g.expression()) : expression;
    }
}
