package p.studio.compiler.pbs.ast;

import java.util.function.Consumer;

/** Visits source type roots, including annotations inside executable expressions. */
public final class PbsTypeTraversal {
    private PbsTypeTraversal() {}

    public static void visit(PbsAst.TopDecl declaration, Consumer<PbsAst.TypeRef> visitor) {
        switch (declaration) {
            case PbsAst.RomDecl r -> r.fields().forEach(f -> type(f.typeRef(), visitor));
            case PbsAst.FunctionDecl f -> function(f, visitor);
            case PbsAst.ContractDecl c -> c.signatures().forEach(s -> signature(s, visitor));
            case PbsAst.HostDecl h -> h.signatures().forEach(s -> signature(s, visitor));
            case PbsAst.StructDecl s -> {
                if (s.composition() != null) type(s.composition().base(), visitor);
                s.fields()
                        .forEach(f -> {
                            type(f.typeRef(), visitor);
                            expression(f.defaultValue(), visitor);
                        });
                s.methods().forEach(f -> function(f, visitor));
                s.ctors()
                        .forEach(c -> {
                            c.parameters().forEach(p -> type(p.typeRef(), visitor));
                            block(c.body(), visitor);
                        });
            }
            case PbsAst.ServiceDecl s -> {
                s.methods().forEach(f -> function(f, visitor));
                s.constants().forEach(c -> visit(c, visitor));
            }
            case PbsAst.BuiltinTypeDecl b -> {
                b.fields().forEach(f -> type(f.typeRef(), visitor));
                b.signatures().forEach(s -> signature(s, visitor));
            }
            case PbsAst.ImplementsDecl i -> {
                type(i.contractType(), visitor);
                type(i.ownerType(), visitor);
                i.methods().forEach(f -> function(f, visitor));
            }
            case PbsAst.GlobalDecl g -> {
                type(g.explicitType(), visitor);
                expression(g.initializer(), visitor);
            }
            case PbsAst.ConstDecl c -> {
                type(c.explicitType(), visitor);
                expression(c.initializer(), visitor);
            }
            default -> {}
        }
    }

    public static void signature(PbsAst.FunctionSignature s, Consumer<PbsAst.TypeRef> visitor) {
        s.parameters().forEach(p -> type(p.typeRef(), visitor));
        type(s.returnType(), visitor);
        type(s.resultErrorType(), visitor);
    }

    private static void function(PbsAst.FunctionDecl f, Consumer<PbsAst.TypeRef> visitor) {
        f.parameters().forEach(p -> type(p.typeRef(), visitor));
        type(f.returnType(), visitor);
        type(f.resultErrorType(), visitor);
        block(f.body(), visitor);
    }

    private static void type(PbsAst.TypeRef t, Consumer<PbsAst.TypeRef> visitor) {
        if (t != null) visitor.accept(t);
    }

    public static void block(PbsAst.Block b, Consumer<PbsAst.TypeRef> visitor) {
        if (b == null) return;
        for (var statement : b.statements())
            switch (statement) {
                case PbsAst.LetStatement s -> {
                    type(s.explicitType(), visitor);
                    expression(s.initializer(), visitor);
                }
                case PbsAst.AssignStatement s -> {
                    expression(s.target().expression(), visitor);
                    expression(s.value(), visitor);
                }
                case PbsAst.ReturnStatement s -> expression(s.value(), visitor);
                case PbsAst.ExpressionStatement s -> expression(s.expression(), visitor);
                case PbsAst.IfStatement s -> conditional(s, visitor);
                case PbsAst.WhileStatement s -> {
                    expression(s.condition(), visitor);
                    block(s.body(), visitor);
                }
                case PbsAst.ForStatement s -> {
                    type(s.iteratorType(), visitor);
                    expression(s.fromExpression(), visitor);
                    expression(s.untilExpression(), visitor);
                    expression(s.stepExpression(), visitor);
                    block(s.body(), visitor);
                }
                default -> {}
            }
        expression(b.tailExpression(), visitor);
    }

    private static void conditional(PbsAst.IfStatement s, Consumer<PbsAst.TypeRef> visitor) {
        if (s == null) return;
        expression(s.condition(), visitor);
        block(s.thenBlock(), visitor);
        block(s.elseBlock(), visitor);
        conditional(s.elseIf(), visitor);
    }

    private static void expression(PbsAst.Expression e, Consumer<PbsAst.TypeRef> visitor) {
        if (e == null) return;
        switch (e) {
            case PbsAst.IdentifierExpr i -> i.typeArguments().forEach(t -> type(t, visitor));
            case PbsAst.AsExpr a -> {
                type(a.contractType(), visitor);
                expression(a.expression(), visitor);
            }
            case PbsAst.NewExpr n -> {
                if (n.explicitType() != null
                        && n.explicitType().kind() == PbsAst.TypeRefKind.SIMPLE)
                    type(
                            PbsAst.TypeRef.applied(
                                    n.explicitType().name(),
                                    n.explicitType().arguments(),
                                    n.typeNameSpan()),
                            visitor);
                else type(n.explicitType(), visitor);
                if (n.explicitType() == null && !"array".equals(n.typeName()))
                    type(PbsAst.TypeRef.simple(n.typeName(), n.typeNameSpan()), visitor);
                n.arguments().forEach(a -> expression(a, visitor));
            }
            case PbsAst.LambdaExpr l -> {
                l.parameters().forEach(p -> type(p.typeRef(), visitor));
                type(l.returnType(), visitor);
                block(l.body(), visitor);
            }
            case PbsAst.CallExpr c -> {
                expression(c.callee(), visitor);
                c.arguments().forEach(a -> expression(a, visitor));
            }
            case PbsAst.ApplyExpr a -> {
                expression(a.callee(), visitor);
                expression(a.argument(), visitor);
            }
            case PbsAst.BinaryExpr b -> {
                expression(b.left(), visitor);
                expression(b.right(), visitor);
            }
            case PbsAst.UnaryExpr u -> expression(u.expression(), visitor);
            case PbsAst.MemberExpr m -> expression(m.receiver(), visitor);
            case PbsAst.IndexExpr i -> {
                expression(i.receiver(), visitor);
                expression(i.index(), visitor);
            }
            case PbsAst.ArrayLiteralExpr a -> a.elements().forEach(v -> expression(v, visitor));
            case PbsAst.TupleExpr t -> t.items().forEach(i -> expression(i.expression(), visitor));
            case PbsAst.GroupExpr g -> expression(g.expression(), visitor);
            case PbsAst.SomeExpr s -> expression(s.value(), visitor);
            case PbsAst.OkExpr o -> expression(o.value(), visitor);
            case PbsAst.PropagateExpr p -> expression(p.expression(), visitor);
            case PbsAst.ElseExpr f -> {
                expression(f.optionalExpression(), visitor);
                expression(f.fallbackExpression(), visitor);
            }
            case PbsAst.BlockExpr b -> block(b.block(), visitor);
            case PbsAst.IfExpr i -> {
                expression(i.condition(), visitor);
                block(i.thenBlock(), visitor);
                expression(i.elseExpression(), visitor);
            }
            case PbsAst.SwitchExpr s -> {
                expression(s.selector(), visitor);
                s.arms().forEach(a -> block(a.block(), visitor));
            }
            case PbsAst.HandleExpr h -> {
                expression(h.value(), visitor);
                h.arms().forEach(a -> block(a.block(), visitor));
            }
            default -> {}
        }
    }
}
