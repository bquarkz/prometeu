package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Map;
import p.studio.compiler.pbs.PbsDiagnosticFacts;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

final class PbsFlowStatementAnalyzer {
    @FunctionalInterface
    interface AssignmentStatementAnalyzer {
        void analyze(PbsAst.AssignStatement assignStatement, PbsFlowBodyContext context);
    }

    @FunctionalInterface
    interface InlineHintCollector {
        void collect(PbsAst.LetStatement letStatement, TypeView inferredType);

        static InlineHintCollector noop() {
            return (letStatement, inferredType) -> {};
        }
    }

    private final PbsFlowTypeOps typeOps;
    private final PbsFlowExpressionAnalyzer expressionAnalyzer;
    private final AssignmentStatementAnalyzer assignmentStatementAnalyzer;
    private final InlineHintCollector inlineHintCollector;

    PbsFlowStatementAnalyzer(
            final PbsFlowTypeOps typeOps,
            final PbsFlowExpressionAnalyzer expressionAnalyzer,
            final AssignmentStatementAnalyzer assignmentStatementAnalyzer,
            final InlineHintCollector inlineHintCollector) {
        this.typeOps = typeOps;
        this.expressionAnalyzer = expressionAnalyzer;
        this.assignmentStatementAnalyzer = assignmentStatementAnalyzer;
        this.inlineHintCollector = inlineHintCollector;
    }

    TypeView analyzeBlock(
            final PbsAst.Block block,
            final PbsFlowBodyContext context,
            final boolean valueContext) {
        return analyzeBlock(block, context, valueContext, null);
    }

    TypeView analyzeBlock(
            PbsAst.Block block,
            PbsFlowBodyContext context,
            boolean valueContext,
            TypeView expectedType) {
        final var scope = context.scope().copy();
        final var scopedContext = context.withScope(scope);
        for (final var statement : block.statements()) {
            analyzeStatement(statement, scopedContext);
        }
        if (block.tailExpression() == null) {
            return TypeView.unit();
        }
        return expressionAnalyzer
                .analyzeExpression(
                        block.tailExpression(),
                        scope,
                        expectedType,
                        context.returnType(),
                        context.resultErrorName(),
                        context.receiverType(),
                        context.model(),
                        context.diagnostics(),
                        ExprUse.VALUE,
                        valueContext,
                        this::analyzeNestedBlock)
                .type();
    }

    private TypeView analyzeNestedBlock(
            final PbsAst.Block block,
            final Scope outerScope,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model model,
            final DiagnosticSink diagnostics,
            final boolean valueContext,
            final TypeView expectedType) {
        return analyzeBlock(
                block,
                new PbsFlowBodyContext(
                        outerScope, returnType, resultErrorName, receiverType, model, diagnostics),
                valueContext,
                expectedType);
    }

    private void analyzeStatement(
            final PbsAst.Statement statement, final PbsFlowBodyContext context) {
        final var scope = context.scope();
        final var returnType = context.returnType();
        final var resultErrorName = context.resultErrorName();
        final var receiverType = context.receiverType();
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        if (statement instanceof PbsAst.LetStatement letStatement) {
            if (letStatement.explicitType() != null)
                PbsTypeSurfaceSemanticsValidator.validateTypeSurfaceRecursive(
                        List.of(letStatement.explicitType()),
                        "local " + letStatement.name(),
                        receiverType != null,
                        diagnostics);
            final var expected =
                    letStatement.explicitType() == null
                            ? null
                            : typeOps.typeFromTypeRef(
                                    letStatement.explicitType(), model, receiverType);
            final var initializer =
                    expressionAnalyzer.analyzeExpression(
                            letStatement.initializer(),
                            scope,
                            expected,
                            returnType,
                            resultErrorName,
                            receiverType,
                            model,
                            diagnostics,
                            ExprUse.VALUE,
                            true,
                            this::analyzeNestedBlock);
            if (expected != null
                    && (expected.kind() == Kind.ARRAY
                            || initializer.type().kind() == Kind.ARRAY
                            || expected.kind() == Kind.FN
                            || initializer.type().kind() == Kind.FN
                            || expected.kind() == Kind.CONTRACT)
                    && !typeOps.compatible(initializer.type(), expected)) {
                Diagnostics.error(
                        diagnostics,
                        expected.kind() == Kind.CONTRACT
                                ? "E_SEM_CONTRACT_COERCION"
                                : "E_SEM_ARRAY_TYPE_MISMATCH",
                        expected.kind() == Kind.CONTRACT
                                ? "Initializer does not supply the selected contract application"
                                : "Assignment requires the exact declared type",
                        letStatement.span());
            }
            final var resolvedType = expected == null ? initializer.type() : expected;
            scope.bind(letStatement.name(), resolvedType, !letStatement.isConst());
            if (letStatement.explicitType() == null) {
                inlineHintCollector.collect(letStatement, resolvedType);
            }
            return;
        }
        if (statement instanceof PbsAst.ReturnStatement returnStatement) {
            if (returnStatement.value() != null) {
                analyzeReturnStatement(returnStatement.value(), context);
            }
            return;
        }
        if (statement instanceof PbsAst.IfStatement ifStatement) {
            final var condition =
                    expressionAnalyzer
                            .analyzeExpression(
                                    ifStatement.condition(),
                                    scope,
                                    ifStatement.bindingName() == null ? TypeView.bool() : null,
                                    returnType,
                                    resultErrorName,
                                    receiverType,
                                    model,
                                    diagnostics,
                                    ExprUse.VALUE,
                                    true,
                                    this::analyzeNestedBlock)
                            .type();
            if (ifStatement.bindingName() == null && !typeOps.isBool(condition)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_IF_NON_BOOL_CONDITION.name(),
                        "pbs.semantic.E_SEM_IF_NON_BOOL_CONDITION.14",
                        Map.of(),
                        "If statement condition must have bool type",
                        ifStatement.condition().span());
            }
            var successContext = context;
            if (ifStatement.bindingName() != null) {
                var successScope = scope.copy();
                if (condition.kind() != Kind.OPTIONAL) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_IF_LET_OPTIONAL",
                            "if let requires optional T",
                            ifStatement.condition().span());
                }
                successScope.bind(
                        ifStatement.bindingName(),
                        condition.kind() == Kind.OPTIONAL ? condition.inner() : TypeView.unknown(),
                        true);
                successContext = context.withScope(successScope);
            }
            analyzeBlock(ifStatement.thenBlock(), successContext, false);
            if (ifStatement.elseBlock() != null) {
                analyzeBlock(ifStatement.elseBlock(), context, false);
            }
            if (ifStatement.elseIf() != null) {
                analyzeStatement(ifStatement.elseIf(), context);
            }
            return;
        }
        if (statement
                instanceof
                PbsAst.ForStatement(
                        String iteratorName,
                        PbsAst.TypeRef type,
                        PbsAst.Expression fromExpression,
                        PbsAst.Expression untilExpression,
                        PbsAst.Expression stepExpression,
                        PbsAst.Block body,
                        Span span)) {
            analyzeForStatement(
                    iteratorName,
                    type,
                    fromExpression,
                    untilExpression,
                    stepExpression,
                    body,
                    span,
                    context);
            return;
        }
        if (statement instanceof PbsAst.WhileStatement whileStatement) {
            final var condition =
                    expressionAnalyzer
                            .analyzeExpression(
                                    whileStatement.condition(),
                                    scope,
                                    TypeView.bool(),
                                    returnType,
                                    resultErrorName,
                                    receiverType,
                                    model,
                                    diagnostics,
                                    ExprUse.VALUE,
                                    true,
                                    this::analyzeNestedBlock)
                            .type();
            if (!typeOps.isBool(condition)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_WHILE_NON_BOOL_CONDITION.name(),
                        "pbs.E_SEM_WHILE_NON_BOOL_CONDITION",
                        Map.of(),
                        "While condition must have bool type",
                        whileStatement.condition().span());
            }
            analyzeBlock(whileStatement.body(), context, false);
            return;
        }
        if (statement instanceof PbsAst.ExpressionStatement expressionStatement) {
            final var result =
                    expressionAnalyzer.analyzeExpression(
                            expressionStatement.expression(),
                            scope,
                            null,
                            returnType,
                            resultErrorName,
                            receiverType,
                            model,
                            diagnostics,
                            ExprUse.VALUE,
                            false,
                            this::analyzeNestedBlock);
            if (typeOps.isMaterializedValue(result.type()) && !result.discardableResult()) {
                final var callee =
                        switch (unwrapGroup(expressionStatement.expression())) {
                            case PbsAst.CallExpr call -> call.callee();
                            case PbsAst.ApplyExpr apply -> apply.callee();
                            default -> null;
                        };
                diagnostics.warning(
                        PbsSemanticsErrors.W_SEM_IGNORED_VALUE.name(),
                        callee == null ? "pbs.ignored-value.expression" : "pbs.ignored-value.call",
                        callee == null
                                ? Map.of()
                                : Map.of("callee", PbsDiagnosticFacts.symbol(callee)),
                        callee == null
                                ? "The value of this expression is unused"
                                : "The return value of '%s' is unused"
                                        .formatted(PbsDiagnosticFacts.symbol(callee)),
                        expressionStatement.span());
            }
            return;
        }
        if (statement instanceof PbsAst.AssignStatement assignStatement) {
            assignmentStatementAnalyzer.analyze(assignStatement, context);
        }
    }

    private void analyzeForStatement(
            final String iteratorName,
            final PbsAst.TypeRef type,
            final PbsAst.Expression fromExpression,
            final PbsAst.Expression untilExpression,
            final PbsAst.Expression stepExpression,
            final PbsAst.Block body,
            final Span span,
            final PbsFlowBodyContext context) {
        final var scope = context.scope();
        final var returnType = context.returnType();
        final var resultErrorName = context.resultErrorName();
        final var receiverType = context.receiverType();
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        final var iteratorType = typeOps.typeFromTypeRef(type, model, receiverType);
        final var fromType =
                expressionAnalyzer
                        .analyzeExpression(
                                fromExpression,
                                scope,
                                iteratorType,
                                returnType,
                                resultErrorName,
                                receiverType,
                                model,
                                diagnostics,
                                ExprUse.VALUE,
                                true,
                                this::analyzeNestedBlock)
                        .type();
        final var untilType =
                expressionAnalyzer
                        .analyzeExpression(
                                untilExpression,
                                scope,
                                iteratorType,
                                returnType,
                                resultErrorName,
                                receiverType,
                                model,
                                diagnostics,
                                ExprUse.VALUE,
                                true,
                                this::analyzeNestedBlock)
                        .type();
        if (!typeOps.compatible(fromType, iteratorType)
                || !typeOps.compatible(untilType, iteratorType)) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_FOR_TYPE_MISMATCH.name(),
                    "pbs.semantic.E_SEM_FOR_TYPE_MISMATCH.5",
                    Map.of(),
                    "For-loop bounds must match declared iterator type",
                    span);
        }
        if (stepExpression != null) {
            final var stepType =
                    expressionAnalyzer
                            .analyzeExpression(
                                    stepExpression,
                                    scope,
                                    iteratorType,
                                    returnType,
                                    resultErrorName,
                                    receiverType,
                                    model,
                                    diagnostics,
                                    ExprUse.VALUE,
                                    true,
                                    this::analyzeNestedBlock)
                            .type();
            if (!typeOps.compatible(stepType, iteratorType)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_FOR_TYPE_MISMATCH.name(),
                        "pbs.semantic.E_SEM_FOR_TYPE_MISMATCH.6",
                        Map.of(),
                        "For-loop step must match declared iterator type",
                        stepExpression.span());
            }
        }
        final var bodyScope = scope.copy();
        bodyScope.bind(iteratorName, iteratorType);
        analyzeBlock(body, context.withScope(bodyScope), false);
    }

    private void analyzeReturnStatement(
            final PbsAst.Expression value, final PbsFlowBodyContext context) {
        final var root = unwrapGroup(value);
        if (root instanceof PbsAst.OkExpr okExpr) {
            analyzeReturnOk(okExpr, context);
            return;
        }
        if (root instanceof PbsAst.ErrExpr errExpr) {
            analyzeReturnErr(errExpr, context);
            return;
        }
        final var actual =
                expressionAnalyzer
                        .analyzeExpression(
                                value,
                                context.scope(),
                                context.returnType(),
                                context.returnType(),
                                context.resultErrorName(),
                                context.receiverType(),
                                context.model(),
                                context.diagnostics(),
                                ExprUse.VALUE,
                                true,
                                this::analyzeNestedBlock)
                        .type();
        if (!typeOps.compatible(actual, context.returnType())) {
            context.diagnostics()
                    .error(
                            "E_SEM_RETURN_TYPE_MISMATCH",
                            "pbs.E_SEM_RETURN_TYPE_MISMATCH",
                            Map.of(),
                            "Returned value does not match the declared result type",
                            value.span());
        }
    }

    private void analyzeReturnOk(final PbsAst.OkExpr okExpr, final PbsFlowBodyContext context) {
        final var returnType = context.returnType();
        final var resultErrorName = context.resultErrorName();
        final var diagnostics = context.diagnostics();
        if (returnType.kind() != Kind.RESULT || resultErrorName == null) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_FLOW_INVALID_POSITION.name(),
                    "pbs.semantic.E_SEM_RESULT_FLOW_INVALID_POSITION.27",
                    Map.of(),
                    "'ok(...)' is only allowed when returning from a result callable",
                    okExpr.span());
            expressionAnalyzer.analyzeExpression(
                    okExpr.value(),
                    context.scope(),
                    null,
                    returnType,
                    resultErrorName,
                    context.receiverType(),
                    context.model(),
                    diagnostics,
                    ExprUse.VALUE,
                    true,
                    this::analyzeNestedBlock);
            return;
        }

        final var payloadType = returnType.inner();
        final var actualType =
                expressionAnalyzer
                        .analyzeExpression(
                                okExpr.value(),
                                context.scope(),
                                payloadType,
                                returnType,
                                resultErrorName,
                                context.receiverType(),
                                context.model(),
                                diagnostics,
                                ExprUse.VALUE,
                                true,
                                this::analyzeNestedBlock)
                        .type();
        if (!typeOps.compatible(actualType, payloadType)) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_OK_PAYLOAD_MISMATCH.name(),
                    "pbs.semantic.E_SEM_RESULT_OK_PAYLOAD_MISMATCH.29",
                    Map.of(),
                    "Payload in 'ok(...)' is incompatible with result payload type",
                    okExpr.value().span());
        }
    }

    private void analyzeReturnErr(final PbsAst.ErrExpr errExpr, final PbsFlowBodyContext context) {
        final var returnType = context.returnType();
        final var resultErrorName = context.resultErrorName();
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        if (returnType.kind() != Kind.RESULT || resultErrorName == null) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_FLOW_INVALID_POSITION.name(),
                    "pbs.semantic.E_SEM_RESULT_FLOW_INVALID_POSITION.25",
                    Map.of(),
                    "'err(...)' is only allowed when returning from a result callable",
                    errExpr.span());
            return;
        }

        if (!matchesTargetError(errExpr.errorPath(), returnType.errorType(), model)) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_ERROR_LABEL_INVALID.name(),
                    "pbs.semantic.E_SEM_RESULT_ERROR_LABEL_INVALID.22",
                    Map.of(),
                    "Error label in 'err(...)' does not match enclosing result error type",
                    errExpr.errorPath().span());
        }
    }

    private PbsAst.Expression unwrapGroup(final PbsAst.Expression expression) {
        if (expression instanceof PbsAst.GroupExpr groupExpr) {
            return unwrapGroup(groupExpr.expression());
        }
        return expression;
    }

    private boolean matchesTargetError(
            final PbsAst.ErrorPath path, final TypeView resultErrorType, final Model model) {
        if (path == null || resultErrorType == null || path.segments().size() != 2) {
            return false;
        }
        final var errorName = path.segments().getFirst();
        final var caseName = path.segments().get(1);
        final var targetCases = PbsErrorPathVisibility.cases(resultErrorType, model);
        return PbsErrorPathVisibility.sameError(errorName, resultErrorType, model)
                && targetCases != null
                && targetCases.contains(caseName);
    }
}
