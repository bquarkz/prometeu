package p.studio.compiler.pbs.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import p.studio.utilities.structures.ReadOnlyList;

/** Expression traversal shared by source scopes and structural editor projections. */
public final class PbsLambdaTraversal {
    private PbsLambdaTraversal() {}

    public static List<PbsAst.Expression> expressions(PbsAst.Statement statement) {
        var result = new ArrayList<PbsAst.Expression>();
        switch (statement) {
            case PbsAst.LetStatement s -> add(result, s.initializer());
            case PbsAst.AssignStatement s -> {
                add(result, s.target().expression());
                add(result, s.value());
            }
            case PbsAst.ReturnStatement s -> add(result, s.value());
            case PbsAst.ExpressionStatement s -> add(result, s.expression());
            case PbsAst.IfStatement s -> add(result, s.condition());
            case PbsAst.WhileStatement s -> add(result, s.condition());
            case PbsAst.ForStatement s -> {
                add(result, s.fromExpression());
                add(result, s.untilExpression());
                add(result, s.stepExpression());
            }
            default -> {}
        }
        return result;
    }

    public static PbsAst.LambdaExpr enclosing(PbsAst.Statement statement, long offset) {
        for (var expression : expressions(statement)) {
            var found = enclosing(expression, offset);
            if (found != null) return found;
        }
        return null;
    }

    public static PbsAst.LambdaExpr enclosing(PbsAst.Expression expression, long offset) {
        if (expression == null || !expression.span().contains(offset)) return null;
        if (expression instanceof PbsAst.LambdaExpr lambda) return lambda;
        for (var child : children(expression)) {
            var found = enclosing(child, offset);
            if (found != null) return found;
        }
        return null;
    }

    public static void visit(PbsAst.Expression expression, Consumer<PbsAst.LambdaExpr> visitor) {
        if (expression == null) return;
        if (expression instanceof PbsAst.LambdaExpr lambda) {
            visitor.accept(lambda);
            return;
        }
        for (var child : children(expression)) visit(child, visitor);
    }

    private static List<PbsAst.Expression> children(PbsAst.Expression expression) {
        var children = new ArrayList<PbsAst.Expression>();
        switch (expression) {
            case PbsAst.CallExpr e -> {
                add(children, e.callee());
                children.addAll(e.arguments().asList());
            }
            case PbsAst.ApplyExpr e -> {
                add(children, e.callee());
                add(children, e.argument());
            }
            case PbsAst.ArrayLiteralExpr e -> children.addAll(e.elements().asList());
            case PbsAst.TupleExpr e -> e.items().forEach(item -> add(children, item.expression()));
            case PbsAst.GroupExpr e -> add(children, e.expression());
            case PbsAst.UnaryExpr e -> add(children, e.expression());
            case PbsAst.BinaryExpr e -> {
                add(children, e.left());
                add(children, e.right());
            }
            case PbsAst.MemberExpr e -> add(children, e.receiver());
            case PbsAst.IndexExpr e -> {
                add(children, e.receiver());
                add(children, e.index());
            }
            case PbsAst.NewExpr e -> children.addAll(e.arguments().asList());
            case PbsAst.SomeExpr e -> add(children, e.value());
            case PbsAst.OkExpr e -> add(children, e.value());
            case PbsAst.AsExpr e -> add(children, e.expression());
            case PbsAst.PropagateExpr e -> add(children, e.expression());
            case PbsAst.ElseExpr e -> {
                add(children, e.optionalExpression());
                add(children, e.fallbackExpression());
            }
            case PbsAst.BlockExpr e -> addBlock(children, e.block());
            case PbsAst.IfExpr e -> {
                add(children, e.condition());
                addBlock(children, e.thenBlock());
                add(children, e.elseExpression());
            }
            case PbsAst.SwitchExpr e -> {
                add(children, e.selector());
                e.arms().forEach(a -> addBlock(children, a.block()));
            }
            case PbsAst.HandleExpr e -> {
                add(children, e.value());
                e.arms().forEach(a -> addBlock(children, a.block()));
            }
            default -> {}
        }
        return children;
    }

    private static void addBlock(List<PbsAst.Expression> result, PbsAst.Block block) {
        if (block == null) return;
        add(result, block.tailExpression());
        for (var statement : block.statements()) {
            result.addAll(expressions(statement));
            switch (statement) {
                case PbsAst.IfStatement s -> {
                    addBlock(result, s.thenBlock());
                    addBlock(result, s.elseBlock());
                    if (s.elseIf() != null)
                        addBlock(
                                result,
                                new PbsAst.Block(
                                        ReadOnlyList.from(s.elseIf()), null, s.elseIf().span()));
                }
                case PbsAst.ForStatement s -> addBlock(result, s.body());
                case PbsAst.WhileStatement s -> addBlock(result, s.body());
                default -> {}
            }
        }
    }

    private static void add(List<PbsAst.Expression> values, PbsAst.Expression expression) {
        if (expression != null) values.add(expression);
    }
}
