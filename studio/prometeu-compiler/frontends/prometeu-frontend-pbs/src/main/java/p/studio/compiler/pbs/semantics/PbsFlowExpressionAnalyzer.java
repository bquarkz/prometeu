package p.studio.compiler.pbs.semantics;

import java.util.HashSet;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

final class PbsFlowExpressionAnalyzer {
    @FunctionalInterface
    interface BlockAnalyzer {
        TypeView analyze(
                PbsAst.Block block,
                Scope outerScope,
                TypeView returnType,
                String resultErrorName,
                TypeView receiverType,
                Model model,
                DiagnosticSink diagnostics,
                boolean valueContext,
                TypeView expectedType);
    }

    private final PbsFlowTypeOps typeOps;
    private final PbsFlowStructuralExpressionAnalyzer structuralExpressionAnalyzer;
    private final PbsFlowCallableResolutionAnalyzer callableResolutionAnalyzer;
    private final PbsFlowControlExpressionAnalyzer controlExpressionAnalyzer;
    private final PbsFlowBranchExpressionAnalyzer branchExpressionAnalyzer;

    PbsFlowExpressionAnalyzer(final PbsFlowTypeOps typeOps) {
        this.typeOps = typeOps;
        this.structuralExpressionAnalyzer =
                new PbsFlowStructuralExpressionAnalyzer(
                        typeOps, this::analyzeExpressionInternal, this::analyzeBlock);
        this.callableResolutionAnalyzer =
                new PbsFlowCallableResolutionAnalyzer(typeOps, this::analyzeExpressionInternal);
        this.controlExpressionAnalyzer =
                new PbsFlowControlExpressionAnalyzer(
                        typeOps, this::analyzeExpressionInternal, this::analyzeBlock);
        this.branchExpressionAnalyzer =
                new PbsFlowBranchExpressionAnalyzer(
                        typeOps, this::analyzeExpressionInternal, this::analyzeBlock);
    }

    ExprResult analyzeExpression(
            final PbsAst.Expression expression,
            final Scope scope,
            final TypeView expectedType,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model model,
            final DiagnosticSink diagnostics,
            final ExprUse use,
            final boolean valueContext,
            final BlockAnalyzer blockAnalyzer) {
        return analyzeExpressionInternal(
                expression,
                new PbsFlowExpressionContext(
                        scope,
                        expectedType,
                        returnType,
                        resultErrorName,
                        receiverType,
                        model,
                        diagnostics,
                        use,
                        valueContext,
                        blockAnalyzer));
    }

    private ExprResult analyzeExpressionInternal(
            final PbsAst.Expression expression, final PbsFlowExpressionContext context) {
        var result = analyzeExpressionUnchecked(expression, context);
        if (context.use() == ExprUse.VALUE
                && context.expectedType() != null
                && (context.model().isGenericStruct(result.type())
                        || context.model().isGenericStruct(context.expectedType()))
                && !typeOps.compatible(result.type(), context.expectedType())) {
            Diagnostics.error(
                    context.diagnostics(),
                    "E_SEM_GENERIC_TYPE_MISMATCH",
                    "Generic struct applications require the exact declared type arguments",
                    expression.span());
        }
        if (context.use() == ExprUse.VALUE
                && context.expectedType() != null
                && (context.model().isOpaqueBuiltin(result.type())
                        || context.model().isOpaqueBuiltin(context.expectedType()))
                && !typeOps.compatible(result.type(), context.expectedType())) {
            Diagnostics.error(
                    context.diagnostics(),
                    "E_SEM_OPAQUE_BUILTIN_TYPE_MISMATCH",
                    "Opaque builtin references require their exact declared type",
                    expression.span());
        }
        return result;
    }

    private ExprResult analyzeExpressionUnchecked(
            final PbsAst.Expression expression, final PbsFlowExpressionContext context) {
        if (expression instanceof PbsAst.LambdaExpr lambda) return analyzeLambda(lambda, context);
        final var structural = structuralExpressionAnalyzer.analyze(expression, context);
        if (structural != null) {
            return structural;
        }
        if (expression instanceof PbsAst.MemberExpr memberExpr) {
            return callableResolutionAnalyzer.analyzeMemberExpression(memberExpr, context);
        }
        if (expression instanceof PbsAst.CallExpr callExpr) {
            if (callExpr.incomplete()) return ExprResult.type(TypeView.unknown());
            return callableResolutionAnalyzer.analyzeCallExpression(callExpr, context);
        }
        if (expression instanceof PbsAst.ApplyExpr applyExpr) {
            return callableResolutionAnalyzer.analyzeApplyExpression(applyExpr, context);
        }
        if (expression instanceof PbsAst.IfExpr ifExpr) {
            return branchExpressionAnalyzer.analyzeIfExpression(ifExpr, context);
        }
        if (expression instanceof PbsAst.SwitchExpr switchExpr) {
            return ExprResult.type(
                    controlExpressionAnalyzer.analyzeSwitchExpression(switchExpr, context));
        }
        if (expression instanceof PbsAst.ElseExpr elseExpr) {
            return branchExpressionAnalyzer.analyzeElseExpression(elseExpr, context);
        }
        if (expression instanceof PbsAst.PropagateExpr propagateExpr) {
            return branchExpressionAnalyzer.analyzePropagateExpression(propagateExpr, context);
        }
        if (expression instanceof PbsAst.HandleExpr handleExpr) {
            return ExprResult.type(
                    controlExpressionAnalyzer.analyzeHandleExpression(handleExpr, context));
        }

        return ExprResult.type(TypeView.unknown());
    }

    private ExprResult analyzeLambda(PbsAst.LambdaExpr lambda, PbsFlowExpressionContext context) {
        var scope = new Scope();
        scope.rejectUnknown = true;
        var names = new HashSet<String>();
        for (var capture : lambda.captures()) {
            var type = context.scope().resolve(capture.name());
            if (type == null || !names.add(capture.name())) {
                Diagnostics.error(
                        context.diagnostics(),
                        "E_SEM_CAPTURE",
                        "Capture must name a unique outer local binding: " + capture.name(),
                        capture.span());
                type = TypeView.unknown();
            }
            scope.bind(capture.name(), type, false);
        }
        for (var parameter : lambda.parameters()) {
            if (!names.add(parameter.name()))
                Diagnostics.error(
                        context.diagnostics(),
                        "E_SEM_LAMBDA_PARAMETER",
                        "Duplicate parameter or capture name: " + parameter.name(),
                        parameter.span());
            scope.bind(
                    parameter.name(),
                    typeOps.typeFromTypeRef(
                            parameter.typeRef(), context.model(), context.receiverType()));
        }
        PbsTypeSurfaceSemanticsValidator.validateTypeSurfaceRecursive(
                List.of(lambda.functionType()),
                "lambda",
                context.receiverType() != null,
                context.diagnostics());
        var fn =
                typeOps.typeFromTypeRef(
                        lambda.functionType(), context.model(), context.receiverType());
        context.blockAnalyzer()
                .analyze(
                        lambda.body(),
                        scope,
                        fn.functionOutput(),
                        null,
                        null,
                        context.model(),
                        context.diagnostics(),
                        false,
                        null);
        new PbsFlowCompletionAnalyzer()
                .validateCallableCompletion(
                        lambda.body(),
                        new PbsFlowBodyContext(
                                scope,
                                fn.functionOutput(),
                                null,
                                null,
                                context.model(),
                                context.diagnostics()));
        if (lambda.body().tailExpression() != null)
            Diagnostics.error(
                    context.diagnostics(),
                    "E_SEM_LAMBDA_RETURN",
                    "Lambda bodies use explicit return statements",
                    lambda.body().tailExpression().span());
        return ExprResult.type(fn);
    }

    private TypeView analyzeBlock(
            final PbsAst.Block block,
            final PbsFlowExpressionContext context,
            final boolean valueContext) {
        return context.blockAnalyzer()
                .analyze(
                        block,
                        context.scope(),
                        context.returnType(),
                        context.resultErrorName(),
                        context.receiverType(),
                        context.model(),
                        context.diagnostics(),
                        valueContext,
                        context.expectedType());
    }
}
