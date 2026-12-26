package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsLambdaTraversal;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialScope {
    private final PbsAst.File ast;
    private final PbsAst.File semanticAst;
    private final Model model;
    private final PbsFlowTypeOps typeOps;
    private final PbsFlowExpressionAnalyzer expressionAnalyzer;
    private final UnaryOperator<PbsAst.TypeRef> expandAlias;

    PbsEditorialScope(
            PbsAst.File ast,
            PbsAst.File semanticAst,
            Model model,
            PbsFlowTypeOps typeOps,
            PbsFlowExpressionAnalyzer expressionAnalyzer,
            UnaryOperator<PbsAst.TypeRef> expandAlias) {
        this.ast = ast;
        this.semanticAst = semanticAst;
        this.model = model;
        this.typeOps = typeOps;
        this.expressionAnalyzer = expressionAnalyzer;
        this.expandAlias = expandAlias;
    }

    ScopeState scopeStateAt(final int offset) {
        final CallableFrame callableFrame = callableFrameAt(offset);
        if (callableFrame == null) {
            return new ScopeState(new Scope(), null, TypeView.unit(), null, Set.of(), null);
        }
        final Scope scope = new Scope();
        if (callableFrame.implementation() != null) {
            scope.bind(
                    callableFrame.implementation().binderName(), callableFrame.receiverType());
        }
        for (final var parameter : callableFrame.parameters()) {
            scope.bindParameter(
                    parameter.name(),
                    typeOps.typeFromTypeRef(
                            parameter.typeRef(), model, callableFrame.receiverType()));
        }
        final Scope resolvedScope =
                populateScopeUntilOffset(callableFrame.body(), scope, callableFrame, offset);
        return new ScopeState(
                resolvedScope,
                callableFrame.receiverType(),
                callableFrame.returnType(),
                callableFrame.resultErrorName(),
                callableFrame.parameterNames(),
                callableFrame.implementation());
    }

    private Scope populateScopeUntilOffset(
            final PbsAst.Block block,
            final Scope seedScope,
            final CallableFrame frame,
            final int offset) {
        final Scope scope = seedScope.copy();
        for (final var statement : block.statements()) {
            if (statement.span().getStart() >= offset) {
                break;
            }
            if (statement.span().contains(offset)) {
                var lambda = PbsLambdaTraversal.enclosing(statement, offset);
                if (lambda != null
                        && (lambda.body().span().contains(offset)
                                || lambda.parameters().stream()
                                        .anyMatch(p -> p.span().contains(offset)))) {
                    var captured = new Scope();
                    for (var capture : lambda.captures()) {
                        var type = scope.resolve(capture.name());
                        if (type != null) captured.bind(capture.name(), type, false);
                    }
                    for (var parameter : lambda.parameters())
                        captured.bindParameter(
                                parameter.name(),
                                typeOps.typeFromTypeRef(
                                        parameter.typeRef(), model, frame.receiverType()));
                    return lambda.body().span().contains(offset)
                            ? populateScopeUntilOffset(lambda.body(), captured, frame, offset)
                            : captured;
                }
                if (statement instanceof PbsAst.IfStatement ifStatement) {
                    if (ifStatement.thenBlock().span().contains(offset)
                            || (ifStatement.bindingSpan() != null
                                    && ifStatement.bindingSpan().contains(offset))) {
                        var successScope = scope.copy();
                        if (ifStatement.bindingName() != null) {
                            var optional =
                                    analyzeExpressionType(
                                            ifStatement.condition(),
                                            scope,
                                            null,
                                            frame.returnType(),
                                            frame.resultErrorName(),
                                            frame.receiverType());
                            if (optional.kind() == Kind.OPTIONAL)
                                successScope.bind(ifStatement.bindingName(), optional.inner());
                        }
                        if (ifStatement.bindingSpan() != null
                                && ifStatement.bindingSpan().contains(offset))
                            return successScope;
                        return populateScopeUntilOffset(
                                ifStatement.thenBlock(), successScope, frame, offset);
                    }
                    if (ifStatement.elseBlock() != null
                            && ifStatement.elseBlock().span().contains(offset)) {
                        return populateScopeUntilOffset(
                                ifStatement.elseBlock(), scope, frame, offset);
                    }
                    if (ifStatement.elseIf() != null
                            && ifStatement.elseIf().span().contains(offset)) {
                        final var nestedBlock =
                                new PbsAst.Block(
                                        ReadOnlyList.wrap(List.of(ifStatement.elseIf())),
                                        null,
                                        ifStatement.elseIf().span());
                        return populateScopeUntilOffset(nestedBlock, scope, frame, offset);
                    }
                } else if (statement instanceof PbsAst.ForStatement forStatement) {
                    if (forStatement.body().span().contains(offset)) {
                        final Scope loopScope = scope.copy();
                        loopScope.bind(
                                forStatement.iteratorName(),
                                typeOps.typeFromTypeRef(
                                        forStatement.iteratorType(),
                                        model,
                                        frame.receiverType()));
                        return populateScopeUntilOffset(
                                forStatement.body(), loopScope, frame, offset);
                    }
                } else if (statement instanceof PbsAst.WhileStatement whileStatement
                        && whileStatement.body().span().contains(offset)) {
                    return populateScopeUntilOffset(
                            whileStatement.body(), scope, frame, offset);
                }
                return scope;
            }
            applyStatementEffects(statement, scope, frame);
        }
        return scope;
    }

    private void applyStatementEffects(
            final PbsAst.Statement statement, final Scope scope, final CallableFrame frame) {
        if (statement instanceof PbsAst.LetStatement letStatement) {
            final PbsAst.TypeRef explicitType =
                    expandAlias.apply(letStatement.explicitType());
            final TypeView expectedType =
                    explicitType == null
                            ? null
                            : typeOps.typeFromTypeRef(
                                    explicitType, model, frame.receiverType());
            final TypeView inferredType =
                    analyzeExpressionType(
                            letStatement.initializer(),
                            scope,
                            expectedType,
                            frame.returnType(),
                            frame.resultErrorName(),
                            frame.receiverType());
            final TypeView resolvedType = expectedType == null ? inferredType : expectedType;
            scope.bind(letStatement.name(), resolvedType, !letStatement.isConst());
        }
    }

    TypeView analyzeExpressionType(
            final PbsAst.Expression expression,
            final Scope scope,
            final TypeView expectedType,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType) {
        return expressionAnalyzer
                .analyzeExpression(
                        expression,
                        scope,
                        expectedType,
                        returnType,
                        resultErrorName,
                        receiverType,
                        model,
                        DiagnosticSink.empty(),
                        ExprUse.VALUE,
                        true,
                        this::analyzeNestedBlock)
                .type();
    }

    TypeView analyzeNestedBlock(
            final PbsAst.Block block,
            final Scope outerScope,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model ignoredModel,
            final DiagnosticSink diagnostics,
            final boolean valueContext,
            final TypeView blockExpectedType) {
        final Scope scoped = outerScope.copy();
        for (final var statement : block.statements()) {
            if (statement instanceof PbsAst.LetStatement letStatement) {
                final PbsAst.TypeRef explicitType =
                        expandAlias.apply(letStatement.explicitType());
                final TypeView expectedType =
                        explicitType == null
                                ? null
                                : typeOps.typeFromTypeRef(explicitType, model, receiverType);
                final TypeView inferredType =
                        expressionAnalyzer
                                .analyzeExpression(
                                        letStatement.initializer(),
                                        scoped,
                                        expectedType,
                                        returnType,
                                        resultErrorName,
                                        receiverType,
                                        model,
                                        diagnostics,
                                        ExprUse.VALUE,
                                        true,
                                        this::analyzeNestedBlock)
                                .type();
                scoped.bind(
                        letStatement.name(),
                        expectedType == null ? inferredType : expectedType,
                        !letStatement.isConst());
            }
        }
        if (block.tailExpression() == null) {
            return TypeView.unit();
        }
        return expressionAnalyzer
                .analyzeExpression(
                        block.tailExpression(),
                        scoped,
                        blockExpectedType,
                        returnType,
                        resultErrorName,
                        receiverType,
                        model,
                        diagnostics,
                        ExprUse.VALUE,
                        valueContext,
                        this::analyzeNestedBlock)
                .type();
    }

    CallableFrame callableFrameAt(final int offset) {
        return callableFrameAt(offset, false);
    }

    CallableFrame callableFrameAt(
            final int offset, final boolean includeImplementationHeaders) {
        for (var declaration : ast.topDecls()) {
            if (!(declaration instanceof PbsAst.ImplementsDecl implementation)
                    || !implementation.span().contains(offset)) {
                continue;
            }
            for (var method : implementation.methods()) {
                if (method.body() != null
                        && (includeImplementationHeaders ? method.span() : method.body().span())
                                .contains(offset)) {
                    return new CallableFrame(
                            method.parameters(),
                            method.body(),
                            TypeView.struct(implementation.ownerType().name()),
                            typeOps.callableReturnType(
                                    method.returnKind(),
                                    method.returnType(),
                                    method.resultErrorType(),
                                    model),
                            errorName(method.resultErrorType()),
                            implementation);
                }
            }
        }
        var declarations = new ArrayList<PbsAst.TopDecl>();
        for (var d : ast.topDecls())
            if (!PbsGenericInstantiation.parameters(d).isEmpty()) declarations.add(d);
        declarations.addAll(semanticAst.topDecls().asList());
        for (final var topDecl : declarations) {
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl
                    && functionDecl.span().contains(offset)) {
                return new CallableFrame(
                        functionDecl.parameters(),
                        functionDecl.body(),
                        null,
                        typeOps.callableReturnType(
                                functionDecl.returnKind(),
                                functionDecl.returnType(),
                                functionDecl.resultErrorType(),
                                model),
                        errorName(functionDecl.resultErrorType()));
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl
                    && structDecl.span().contains(offset)) {
                final TypeView receiverType = TypeView.struct(structDecl.name());
                for (final var method : structDecl.methods()) {
                    if (method.span().getFileId().equals(ast.span().getFileId())
                            && method.span().contains(offset)) {
                        return new CallableFrame(
                                method.parameters(),
                                method.body(),
                                receiverType,
                                typeOps.callableReturnType(
                                        method.returnKind(),
                                        method.returnType(),
                                        method.resultErrorType(),
                                        model),
                                errorName(method.resultErrorType()));
                    }
                }
                for (final var ctor : structDecl.ctors()) {
                    if (ctor.span().contains(offset)) {
                        return new CallableFrame(
                                ctor.parameters(),
                                ctor.body(),
                                receiverType,
                                TypeView.unit(),
                                null);
                    }
                }
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl
                    && serviceDecl.span().contains(offset)) {
                final TypeView receiverType = TypeView.service(serviceDecl.name());
                for (final var method : serviceDecl.methods()) {
                    if (method.span().getFileId().equals(ast.span().getFileId())
                            && method.span().contains(offset)) {
                        return new CallableFrame(
                                method.parameters(),
                                method.body(),
                                receiverType,
                                typeOps.callableReturnType(
                                        method.returnKind(),
                                        method.returnType(),
                                        method.resultErrorType(),
                                        model),
                                errorName(method.resultErrorType()));
                    }
                }
            }
        }
        return null;
    }

    private static String errorName(final PbsAst.TypeRef typeRef) {
        return typeRef == null ? null : typeRef.name();
    }

    record CallableFrame(
            ReadOnlyList<PbsAst.Parameter> parameters,
            PbsAst.Block body,
            TypeView receiverType,
            TypeView returnType,
            String resultErrorName,
            PbsAst.ImplementsDecl implementation) {
        private CallableFrame(
                ReadOnlyList<PbsAst.Parameter> parameters,
                PbsAst.Block body,
                TypeView receiverType,
                TypeView returnType,
                String resultErrorName) {
            this(parameters, body, receiverType, returnType, resultErrorName, null);
        }

        Set<String> parameterNames() {
            final Set<String> names = new LinkedHashSet<>();
            for (final var parameter : parameters) {
                names.add(parameter.name());
            }
            return Set.copyOf(names);
        }
    }

    record ScopeState(
            Scope scope,
            TypeView receiverType,
            TypeView returnType,
            String resultErrorName,
            Set<String> parameterNames,
            PbsAst.ImplementsDecl implementation) {}
}
