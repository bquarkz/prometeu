package p.studio.compiler.pbs.ast;

import java.util.function.Function;
import p.studio.utilities.structures.ReadOnlyList;

/** Exhaustive, source-preserving structural rewrite of all executable type positions. */
public class PbsAstRewriter {
    public static <A, B> ReadOnlyList<B> map(ReadOnlyList<A> values, Function<A, B> transform) {
        return ReadOnlyList.wrap(values.stream().map(transform).toList());
    }

    public PbsAst.TypeRef type(PbsAst.TypeRef t) {
        if (t == null) return null;
        return new PbsAst.TypeRef(
                t.kind(),
                t.name(),
                map(
                        t.fields(),
                        f -> new PbsAst.NamedTypeField(f.label(), type(f.typeRef()), f.span())),
                type(t.inner()),
                map(t.arguments(), this::type),
                t.span());
    }

    public PbsAst.Parameter parameter(PbsAst.Parameter p) {
        return new PbsAst.Parameter(p.name(), type(p.typeRef()), p.span());
    }

    public PbsAst.FunctionSignature signature(PbsAst.FunctionSignature s) {
        return new PbsAst.FunctionSignature(
                s.name(),
                map(s.parameters(), this::parameter),
                s.returnKind(),
                type(s.returnType()),
                type(s.resultErrorType()),
                s.attributes(),
                s.span());
    }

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
                block(f.body()),
                f.applicationOrigin(),
                f.span());
    }

    public PbsAst.CtorDecl constructor(PbsAst.CtorDecl c) {
        return new PbsAst.CtorDecl(
                c.name(), map(c.parameters(), this::parameter), block(c.body()), c.span());
    }

    public PbsAst.TopDecl declaration(PbsAst.TopDecl d) {
        return switch (d) {
            case PbsAst.FunctionDecl f -> function(f);
            case PbsAst.StructDecl s ->
                    new PbsAst.StructDecl(
                            s.name(),
                            s.typeParameters(),
                            map(
                                    s.fields(),
                                    f ->
                                            new PbsAst.StructField(
                                                    f.name(),
                                                    type(f.typeRef()),
                                                    f.isPublic(),
                                                    f.isMutable(),
                                                    expression(f.defaultValue(), type(f.typeRef())),
                                                    f.span())),
                            map(s.methods(), this::function),
                            map(s.ctors(), this::constructor),
                            s.hasBody(),
                            s.attributes(),
                            s.applicationOrigin(),
                            s.composition(),
                            s.span());
            case PbsAst.ContractDecl c ->
                    new PbsAst.ContractDecl(
                            c.name(),
                            c.typeParameters(),
                            map(c.signatures(), this::signature),
                            c.attributes(),
                            c.applicationOrigin(),
                            c.span());
            case PbsAst.ImplementsDecl i ->
                    new PbsAst.ImplementsDecl(
                            i.typeParameters(),
                            type(i.contractType()),
                            type(i.ownerType()),
                            i.binderName(),
                            map(i.methods(), this::function),
                            i.override(),
                            i.sealed(),
                            i.span());
            case PbsAst.ServiceDecl s ->
                    new PbsAst.ServiceDecl(
                            s.name(),
                            map(s.methods(), this::function),
                            map(s.constants(), c -> (PbsAst.ConstDecl) declaration(c)),
                            s.attributes(),
                            s.span());
            case PbsAst.HostDecl h ->
                    new PbsAst.HostDecl(
                            h.name(),
                            map(h.signatures(), this::signature),
                            h.attributes(),
                            h.span());
            case PbsAst.BuiltinTypeDecl b ->
                    new PbsAst.BuiltinTypeDecl(
                            b.name(),
                            map(
                                    b.fields(),
                                    f ->
                                            new PbsAst.BuiltinFieldDecl(
                                                    f.name(),
                                                    type(f.typeRef()),
                                                    f.isPublic(),
                                                    f.attributes(),
                                                    f.span())),
                            map(b.signatures(), this::signature),
                            b.attributes(),
                            b.span());
            case PbsAst.GlobalDecl g ->
                    new PbsAst.GlobalDecl(
                            g.name(),
                            type(g.explicitType()),
                            expression(g.initializer(), type(g.explicitType())),
                            g.span());
            case PbsAst.ConstDecl c ->
                    new PbsAst.ConstDecl(
                            c.name(),
                            type(c.explicitType()),
                            expression(c.initializer(), type(c.explicitType())),
                            c.attributes(),
                            c.span());
            case PbsAst.TypeBindingDecl b ->
                    new PbsAst.TypeBindingDecl(
                            b.name(), declaration(b.declaration()), b.span(), b.sameModule());
            case PbsAst.EnumDecl e -> e;
            case PbsAst.ErrorDecl e -> e;
            case PbsAst.RomDecl r ->
                    new PbsAst.RomDecl(
                            r.name(),
                            map(r.fields(), this::parameter),
                            r.attributes(),
                            r.fieldAttributes(),
                            r.fieldDefaults(),
                            r.span());
            case PbsAst.InvalidDecl i -> i;
        };
    }

    public PbsAst.File file(PbsAst.File f) {
        return new PbsAst.File(f.imports(), map(f.topDecls(), this::declaration), f.span());
    }

    public PbsAst.Block block(PbsAst.Block b) {
        return b == null
                ? null
                : new PbsAst.Block(
                        map(b.statements(), this::statement),
                        expression(b.tailExpression()),
                        b.span());
    }

    public PbsAst.Statement statement(PbsAst.Statement s) {
        return switch (s) {
            case PbsAst.LetStatement l ->
                    new PbsAst.LetStatement(
                            l.isConst(),
                            l.name(),
                            l.nameSpan(),
                            type(l.explicitType()),
                            expression(l.initializer(), type(l.explicitType())),
                            l.span());
            case PbsAst.AssignStatement a ->
                    new PbsAst.AssignStatement(
                            new PbsAst.LValue(
                                    a.target().rootName(),
                                    a.target().pathSegments(),
                                    a.target().span(),
                                    expression(a.target().expression())),
                            a.operator(),
                            expression(a.value()),
                            a.span());
            case PbsAst.ReturnStatement r ->
                    new PbsAst.ReturnStatement(expression(r.value()), r.span());
            case PbsAst.IfStatement i ->
                    new PbsAst.IfStatement(
                            expression(i.condition()),
                            block(i.thenBlock()),
                            i.elseIf() == null ? null : (PbsAst.IfStatement) statement(i.elseIf()),
                            block(i.elseBlock()),
                            i.span(),
                            i.bindingName(),
                            i.bindingSpan());
            case PbsAst.ForStatement f ->
                    new PbsAst.ForStatement(
                            f.iteratorName(),
                            type(f.iteratorType()),
                            expression(f.fromExpression()),
                            expression(f.untilExpression()),
                            expression(f.stepExpression()),
                            block(f.body()),
                            f.span());
            case PbsAst.WhileStatement w ->
                    new PbsAst.WhileStatement(expression(w.condition()), block(w.body()), w.span());
            case PbsAst.ExpressionStatement e ->
                    new PbsAst.ExpressionStatement(expression(e.expression()), e.span());
            case PbsAst.BreakStatement b -> b;
            case PbsAst.ContinueStatement c -> c;
        };
    }

    public PbsAst.Expression expression(PbsAst.Expression e) {
        return expression(e, null);
    }

    public PbsAst.Expression expression(PbsAst.Expression e, PbsAst.TypeRef expected) {
        if (e == null) return null;
        return switch (e) {
            case PbsAst.IdentifierExpr i ->
                    new PbsAst.IdentifierExpr(
                            i.name(),
                            map(i.typeArguments(), this::type),
                            i.applied(),
                            i.span(),
                            i.authoredName());
            case PbsAst.NewExpr n ->
                    new PbsAst.NewExpr(
                            n.typeName(),
                            n.ctorName(),
                            map(n.arguments(), this::expression),
                            type(n.explicitType()),
                            n.diamond(),
                            n.typeNameSpan(),
                            n.span(),
                            n.authoredTypeName());
            case PbsAst.LambdaExpr l ->
                    new PbsAst.LambdaExpr(
                            l.captures(),
                            map(l.parameters(), this::parameter),
                            type(l.returnType()),
                            block(l.body()),
                            l.span());
            case PbsAst.UnaryExpr u ->
                    new PbsAst.UnaryExpr(u.operator(), expression(u.expression()), u.span());
            case PbsAst.BinaryExpr b ->
                    new PbsAst.BinaryExpr(
                            b.operator(), expression(b.left()), expression(b.right()), b.span());
            case PbsAst.ApplyExpr a ->
                    new PbsAst.ApplyExpr(
                            expression(a.callee()), expression(a.argument()), a.span());
            case PbsAst.CallExpr c ->
                    new PbsAst.CallExpr(
                            expression(c.callee()),
                            map(c.arguments(), this::expression),
                            c.span(),
                            c.incomplete());
            case PbsAst.MemberExpr m ->
                    new PbsAst.MemberExpr(expression(m.receiver()), m.memberName(), m.span());
            case PbsAst.IndexExpr i ->
                    new PbsAst.IndexExpr(expression(i.receiver()), expression(i.index()), i.span());
            case PbsAst.ArrayLiteralExpr a ->
                    new PbsAst.ArrayLiteralExpr(map(a.elements(), this::expression), a.span());
            case PbsAst.GroupExpr g ->
                    new PbsAst.GroupExpr(expression(g.expression(), expected), g.span());
            case PbsAst.ElseExpr x ->
                    new PbsAst.ElseExpr(
                            expression(x.optionalExpression()),
                            expression(x.fallbackExpression(), expected),
                            x.span());
            case PbsAst.IfExpr i ->
                    new PbsAst.IfExpr(
                            expression(i.condition()),
                            block(i.thenBlock()),
                            expression(i.elseExpression(), expected),
                            i.span());
            case PbsAst.SwitchExpr s ->
                    new PbsAst.SwitchExpr(
                            expression(s.selector()),
                            map(
                                    s.arms(),
                                    a ->
                                            new PbsAst.SwitchArm(
                                                    a.pattern()
                                                                    instanceof
                                                                    PbsAst.LiteralSwitchPattern l
                                                            ? new PbsAst.LiteralSwitchPattern(
                                                                    expression(l.literal()),
                                                                    l.span())
                                                            : a.pattern(),
                                                    block(a.block()),
                                                    a.span())),
                            s.span());
            case PbsAst.HandleExpr h ->
                    new PbsAst.HandleExpr(
                            expression(h.value()),
                            map(
                                    h.arms(),
                                    a ->
                                            new PbsAst.HandleArm(
                                                    a.pattern(),
                                                    a.remapTarget(),
                                                    block(a.block()),
                                                    a.span())),
                            h.span());
            case PbsAst.AsExpr a ->
                    new PbsAst.AsExpr(expression(a.expression()), type(a.contractType()), a.span());
            case PbsAst.PropagateExpr p ->
                    new PbsAst.PropagateExpr(expression(p.expression()), p.span());
            case PbsAst.SomeExpr s -> new PbsAst.SomeExpr(expression(s.value()), s.span());
            case PbsAst.OkExpr o -> new PbsAst.OkExpr(expression(o.value()), o.span());
            case PbsAst.TupleExpr t ->
                    new PbsAst.TupleExpr(
                            map(
                                    t.items(),
                                    i ->
                                            new PbsAst.TupleItem(
                                                    i.label(),
                                                    expression(i.expression()),
                                                    i.span())),
                            t.span());
            case PbsAst.BlockExpr b -> new PbsAst.BlockExpr(block(b.block()), b.span());
            case PbsAst.IntLiteralExpr i -> i;
            case PbsAst.FloatLiteralExpr f -> f;
            case PbsAst.BoundedLiteralExpr b -> b;
            case PbsAst.StringLiteralExpr s -> s;
            case PbsAst.BoolLiteralExpr b -> b;
            case PbsAst.ThisExpr t -> t;
            case PbsAst.NoneExpr n -> n;
            case PbsAst.ErrExpr x -> x;
            case PbsAst.UnitExpr u -> u;
        };
    }
}
