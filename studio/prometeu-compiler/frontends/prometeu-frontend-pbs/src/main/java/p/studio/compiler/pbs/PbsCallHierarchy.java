package p.studio.compiler.pbs;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;

public final class PbsCallHierarchy {
    private PbsCallHierarchy() {}

    public record Callable(String name, boolean method, int startOffset, int endOffset) {}

    public record CallSite(Callable caller, Callable callee, int startOffset, int endOffset) {}

    public static List<Callable> prepare(final PbsAst.File ast, final int offset) {
        Callable best = null;
        for (final Callable callable : callables(ast)) {
            if (callable.startOffset() > offset || offset >= callable.endOffset()) {
                continue;
            }
            if (best == null
                    || callable.endOffset() - callable.startOffset()
                            < best.endOffset() - best.startOffset()) {
                best = callable;
            }
        }
        return best == null ? List.of() : List.of(best);
    }

    public static List<CallSite> incomingCalls(final PbsAst.File ast, final Callable target) {
        if (target == null) {
            return List.of();
        }
        final ArrayList<CallSite> calls = new ArrayList<>();
        for (final CallSite call : calls(ast)) {
            if (sameCallable(call.callee(), target)) {
                calls.add(call);
            }
        }
        return List.copyOf(calls);
    }

    public static List<CallSite> outgoingCalls(final PbsAst.File ast, final Callable target) {
        if (target == null) {
            return List.of();
        }
        final ArrayList<CallSite> calls = new ArrayList<>();
        for (final CallSite call : calls(ast)) {
            if (sameCallable(call.caller(), target)) {
                calls.add(call);
            }
        }
        return List.copyOf(calls);
    }

    private static boolean sameCallable(final Callable left, final Callable right) {
        return left != null
                && right != null
                && left.method() == right.method()
                && left.name().equals(right.name())
                && left.startOffset() == right.startOffset()
                && left.endOffset() == right.endOffset();
    }

    private static List<Callable> callables(final PbsAst.File ast) {
        final ArrayList<Callable> callables = new ArrayList<>();
        if (ast == null || ast.topDecls() == null) {
            return callables;
        }
        for (final PbsAst.TopDecl topDecl : ast.topDecls()) {
            collectCallables(topDecl, callables);
        }
        return callables;
    }

    private static void collectCallables(
            final PbsAst.TopDecl topDecl, final List<Callable> callables) {
        switch (topDecl) {
            case null -> {}
            case PbsAst.FunctionDecl functionDecl ->
                    callables.add(callable(functionDecl.name(), false, functionDecl.span()));
            case PbsAst.StructDecl structDecl -> {
                if (structDecl.methods() != null) {
                    for (final PbsAst.FunctionDecl method : structDecl.methods()) {
                        if (method != null) {
                            callables.add(callable(method.name(), true, method.span()));
                        }
                    }
                }
                if (structDecl.ctors() != null) {
                    for (final PbsAst.CtorDecl ctor : structDecl.ctors()) {
                        if (ctor != null) {
                            callables.add(callable(ctor.name(), true, ctor.span()));
                        }
                    }
                }
            }
            case PbsAst.ServiceDecl serviceDecl -> {
                if (serviceDecl.methods() != null) {
                    for (final PbsAst.FunctionDecl method : serviceDecl.methods()) {
                        if (method != null) {
                            callables.add(callable(method.name(), true, method.span()));
                        }
                    }
                }
            }
            default -> {}
        }
    }

    private static List<CallSite> calls(final PbsAst.File ast) {
        final List<Callable> callables = callables(ast);
        final ArrayList<CallSite> calls = new ArrayList<>();
        for (final Callable caller : callables) {
            final PbsAst.Block body = body(ast, caller);
            if (body == null) {
                continue;
            }
            final ArrayList<PbsAst.CallExpr> found = new ArrayList<>();
            collectCalls(body, found);
            for (final PbsAst.CallExpr call : found) {
                final Callable callee = resolveCallee(call, callables);
                final int[] span = offsets(call.span());
                if (callee == null || span == null) {
                    continue;
                }
                calls.add(new CallSite(caller, callee, span[0], span[1]));
            }
        }
        return calls;
    }

    private static Callable resolveCallee(
            final PbsAst.CallExpr call, final List<Callable> callables) {
        if (call == null || call.callee() == null) {
            return null;
        }
        final boolean method = call.callee() instanceof PbsAst.MemberExpr;
        final String name =
                switch (call.callee()) {
                    case PbsAst.IdentifierExpr identifier -> identifier.name();
                    case PbsAst.MemberExpr member -> member.memberName();
                    default -> null;
                };
        if (name == null) {
            return null;
        }
        for (final Callable callable : callables) {
            if (callable.method() == method && callable.name().equals(name)) {
                return callable;
            }
        }
        return null;
    }

    private static PbsAst.Block body(final PbsAst.File ast, final Callable caller) {
        for (final Callable callable : callables(ast)) {
            if (!sameCallable(callable, caller)) {
                continue;
            }
        }
        return findBody(ast, caller);
    }

    private static PbsAst.Block findBody(final PbsAst.File ast, final Callable caller) {
        if (ast.topDecls() == null) {
            return null;
        }
        for (final PbsAst.TopDecl topDecl : ast.topDecls()) {
            final PbsAst.Block body = findBody(topDecl, caller);
            if (body != null) {
                return body;
            }
        }
        return null;
    }

    private static PbsAst.Block findBody(final PbsAst.TopDecl topDecl, final Callable caller) {
        switch (topDecl) {
            case null -> {
                return null;
            }
            case PbsAst.FunctionDecl functionDecl -> {
                if (matches(functionDecl.name(), false, functionDecl.span(), caller)) {
                    return functionDecl.body();
                }
                return null;
            }
            case PbsAst.StructDecl structDecl -> {
                if (structDecl.methods() != null) {
                    for (final PbsAst.FunctionDecl method : structDecl.methods()) {
                        if (method != null && matches(method.name(), true, method.span(), caller)) {
                            return method.body();
                        }
                    }
                }
                if (structDecl.ctors() != null) {
                    for (final PbsAst.CtorDecl ctor : structDecl.ctors()) {
                        if (ctor != null && matches(ctor.name(), true, ctor.span(), caller)) {
                            return ctor.body();
                        }
                    }
                }
                return null;
            }
            case PbsAst.ServiceDecl serviceDecl -> {
                if (serviceDecl.methods() == null) {
                    return null;
                }
                for (final PbsAst.FunctionDecl method : serviceDecl.methods()) {
                    if (method != null && matches(method.name(), true, method.span(), caller)) {
                        return method.body();
                    }
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    private static void collectCalls(final PbsAst.Block block, final List<PbsAst.CallExpr> calls) {
        if (block == null || block.statements() == null) {
            return;
        }
        for (final PbsAst.Statement statement : block.statements()) {
            collectCalls(statement, calls);
        }
        collectCalls(block.tailExpression(), calls);
    }

    private static void collectCalls(
            final PbsAst.Statement statement, final List<PbsAst.CallExpr> calls) {
        switch (statement) {
            case null -> {}
            case PbsAst.LetStatement letStatement ->
                    collectCalls(letStatement.initializer(), calls);
            case PbsAst.ReturnStatement returnStatement ->
                    collectCalls(returnStatement.value(), calls);
            case PbsAst.AssignStatement assignStatement -> {
                collectCalls(assignStatement.target().expression(), calls);
                collectCalls(assignStatement.value(), calls);
            }
            case PbsAst.ExpressionStatement expressionStatement ->
                    collectCalls(expressionStatement.expression(), calls);
            case PbsAst.IfStatement ifStatement -> {
                collectCalls(ifStatement.condition(), calls);
                collectCalls(ifStatement.thenBlock(), calls);
                collectCalls(ifStatement.elseBlock(), calls);
                collectCalls(ifStatement.elseIf(), calls);
            }
            case PbsAst.ForStatement forStatement -> {
                collectCalls(forStatement.fromExpression(), calls);
                collectCalls(forStatement.untilExpression(), calls);
                collectCalls(forStatement.stepExpression(), calls);
                collectCalls(forStatement.body(), calls);
            }
            case PbsAst.WhileStatement whileStatement -> {
                collectCalls(whileStatement.condition(), calls);
                collectCalls(whileStatement.body(), calls);
            }
            default -> {}
        }
    }

    private static void collectCalls(
            final PbsAst.Expression expression, final List<PbsAst.CallExpr> calls) {
        switch (expression) {
            case null -> {}
            case PbsAst.CallExpr callExpr -> {
                calls.add(callExpr);
                collectCalls(callExpr.callee(), calls);
                if (callExpr.arguments() != null) {
                    for (final PbsAst.Expression argument : callExpr.arguments()) {
                        collectCalls(argument, calls);
                    }
                }
            }
            case PbsAst.ArrayLiteralExpr literal ->
                    literal.elements().forEach(value -> collectCalls(value, calls));
            case PbsAst.IndexExpr index -> {
                collectCalls(index.receiver(), calls);
                collectCalls(index.index(), calls);
            }
            case PbsAst.NewExpr value ->
                    value.arguments().forEach(argument -> collectCalls(argument, calls));
            case PbsAst.SomeExpr value -> collectCalls(value.value(), calls);
            case PbsAst.ElseExpr value -> {
                collectCalls(value.optionalExpression(), calls);
                collectCalls(value.fallbackExpression(), calls);
            }
            case PbsAst.TupleExpr tuple ->
                    tuple.items().forEach(item -> collectCalls(item.expression(), calls));
            case PbsAst.MemberExpr memberExpr -> collectCalls(memberExpr.receiver(), calls);
            case PbsAst.BinaryExpr binaryExpr -> {
                collectCalls(binaryExpr.left(), calls);
                collectCalls(binaryExpr.right(), calls);
            }
            case PbsAst.UnaryExpr unaryExpr -> collectCalls(unaryExpr.expression(), calls);
            case PbsAst.GroupExpr groupExpr -> collectCalls(groupExpr.expression(), calls);
            case PbsAst.IfExpr ifExpr -> {
                collectCalls(ifExpr.condition(), calls);
                collectCalls(ifExpr.thenBlock(), calls);
                collectCalls(ifExpr.elseExpression(), calls);
            }
            case PbsAst.BlockExpr blockExpr -> collectCalls(blockExpr.block(), calls);
            case PbsAst.ApplyExpr applyExpr -> {
                collectCalls(applyExpr.callee(), calls);
                collectCalls(applyExpr.argument(), calls);
            }
            default -> {}
        }
    }

    private static boolean matches(
            final String name, final boolean method, final Span span, final Callable caller) {
        final Callable callable = callable(name, method, span);
        return callable != null && sameCallable(callable, caller);
    }

    private static Callable callable(final String name, final boolean method, final Span span) {
        final int[] offsets = offsets(span);
        if (name == null || name.isBlank() || offsets == null) {
            return null;
        }
        return new Callable(name, method, offsets[0], offsets[1]);
    }

    private static int[] offsets(final Span span) {
        if (span == null || span.getEnd() <= span.getStart()) {
            return null;
        }
        return new int[] {toOffset(span.getStart()), toOffset(span.getEnd())};
    }

    private static int toOffset(final long value) {
        if (value <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, value);
    }
}
