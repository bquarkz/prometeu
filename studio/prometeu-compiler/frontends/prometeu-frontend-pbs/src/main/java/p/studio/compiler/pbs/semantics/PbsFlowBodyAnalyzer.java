package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.Set;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsGenericDiagnostics;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Model;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Scope;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.services.PbsInlineHintSurface;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFlowBodyAnalyzer {
    private final PbsFlowTypeOps typeOps = new PbsFlowTypeOps();
    private final PbsFlowExpressionAnalyzer expressionAnalyzer =
            new PbsFlowExpressionAnalyzer(typeOps);
    private final PbsFlowCompletionAnalyzer completionAnalyzer = new PbsFlowCompletionAnalyzer();
    private final PbsFlowAssignmentAnalyzer assignmentAnalyzer =
            new PbsFlowAssignmentAnalyzer(typeOps, expressionAnalyzer, this::analyzeBlock);
    private final PbsFlowCallableBodyAnalyzer callableBodyAnalyzer =
            new PbsFlowCallableBodyAnalyzer(typeOps, completionAnalyzer, this::analyzeBlock);
    private PbsFlowStatementAnalyzer.InlineHintCollector inlineHintCollector =
            PbsFlowStatementAnalyzer.InlineHintCollector.noop();

    public void validate(
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final DiagnosticSink diagnostics) {
        validate(ast, supplementalTopDecls, feSurfaceContext, diagnostics, () -> {});
    }

    public void validate(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext,
            DiagnosticSink diagnostics,
            Runnable check) {
        validate(ast, supplementalTopDecls, feSurfaceContext, diagnostics, check, null);
    }

    public void validate(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext,
            DiagnosticSink diagnostics,
            Runnable check,
            PbsSourceBindings bindings) {
        validate(
                ast,
                supplementalTopDecls,
                feSurfaceContext,
                diagnostics,
                check,
                bindings,
                Set.of());
    }

    public void validate(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext,
            DiagnosticSink diagnostics,
            Runnable check,
            PbsSourceBindings bindings,
            Set<PbsRejectedTypeOccurrence> rejectedTypes) {
        final var previousCollector = inlineHintCollector;
        inlineHintCollector = PbsFlowStatementAnalyzer.InlineHintCollector.noop();
        try {
            final var model =
                    Model.from(ast, supplementalTopDecls, feSurfaceContext, diagnostics, check);
            model.applySourceBindings(bindings, ast);
            model.rejectedTypes = Set.copyOf(rejectedTypes);

            for (final var topDecl : ast.topDecls()) {
                check.run();
                validateTopDecl(
                        topDecl, model, PbsGenericDiagnostics.forDeclaration(topDecl, diagnostics));
            }
        } finally {
            inlineHintCollector = previousCollector;
        }
    }

    public ReadOnlyList<PbsInlineHintSurface> collectInlineHints(
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final DiagnosticSink diagnostics) {
        final var collector = new InlineHintsCollector();
        final var previousCollector = inlineHintCollector;
        inlineHintCollector = collector;
        try {
            final var model = Model.from(ast, supplementalTopDecls, feSurfaceContext, diagnostics);
            collector.formatter = new PbsSourceTypeFormatter(model.contractTypes);
            for (final var topDecl : ast.topDecls()) {
                validateTopDecl(topDecl, model, diagnostics);
            }
        } finally {
            inlineHintCollector = previousCollector;
        }
        return collector.hints();
    }

    private PbsFlowStatementAnalyzer statementAnalyzer() {
        return new PbsFlowStatementAnalyzer(
                typeOps,
                expressionAnalyzer,
                assignmentAnalyzer::analyzeAssignmentStatement,
                inlineHintCollector);
    }

    private static final class InlineHintsCollector
            implements PbsFlowStatementAnalyzer.InlineHintCollector {
        private static final String TYPE_HINT_CATEGORY = "type";

        private final ArrayList<PbsInlineHintSurface> hints = new ArrayList<>();
        private PbsSourceTypeFormatter formatter = new PbsSourceTypeFormatter();

        @Override
        public void collect(final PbsAst.LetStatement letStatement, final TypeView inferredType) {
            final var label = formatter.format(inferredType);
            if (label == null
                    || letStatement.nameSpan() == null
                    || letStatement.nameSpan().isNone()) {
                return;
            }
            hints.add(new PbsInlineHintSurface(letStatement.nameSpan(), label, TYPE_HINT_CATEGORY));
        }

        ReadOnlyList<PbsInlineHintSurface> hints() {
            return ReadOnlyList.wrap(hints);
        }
    }

    private void validateTopDecl(
            final PbsAst.TopDecl topDecl, final Model model, final DiagnosticSink diagnostics) {
        if (topDecl instanceof PbsAst.GlobalDecl global && global.initializer() != null) {
            var expected = typeOps.typeFromTypeRef(global.explicitType(), model, null);
            var actual =
                    expressionAnalyzer
                            .analyzeExpression(
                                    global.initializer(),
                                    new Scope(),
                                    expected,
                                    TypeView.unit(),
                                    null,
                                    null,
                                    model,
                                    diagnostics,
                                    PbsFlowSemanticSupport.ExprUse.VALUE,
                                    true,
                                    this::analyzeBlock)
                            .type();
            if (!typeOps.compatible(actual, expected))
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_GLOBAL_TYPE_MISMATCH",
                        "Global initializer does not match its declared type",
                        global.span());
            return;
        }
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            validateFunction(functionDecl, model, diagnostics);
            return;
        }
        if (topDecl instanceof PbsAst.ImplementsDecl implementation) {
            var ownerType =
                    typeOps.typeFromTypeRef(
                            PbsAst.TypeRef.simple(
                                    implementation.ownerName(), implementation.span()),
                            model,
                            null);
            for (var method : implementation.methods()) {
                var parameters = new ArrayList<PbsAst.Parameter>();
                parameters.add(
                        new PbsAst.Parameter(
                                implementation.binderName(),
                                PbsAst.TypeRef.simple(
                                        implementation.ownerName(), implementation.span()),
                                implementation.span()));
                parameters.addAll(method.parameters().asList());
                validateCallableBody(
                        ReadOnlyList.wrap(parameters),
                        method.body(),
                        typeOps.callableReturnType(
                                method.returnKind(),
                                method.returnType(),
                                method.resultErrorType(),
                                model),
                        errorName(method.resultErrorType()),
                        ownerType,
                        model,
                        diagnostics);
            }
            return;
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            validateStruct(structDecl, model, diagnostics);
            return;
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            validateService(serviceDecl, model, diagnostics);
        }
    }

    private void validateFunction(
            final PbsAst.FunctionDecl functionDecl,
            final Model model,
            final DiagnosticSink diagnostics) {
        validateCallableBody(
                functionDecl.parameters(),
                functionDecl.body(),
                typeOps.callableReturnType(
                        functionDecl.returnKind(),
                        functionDecl.returnType(),
                        functionDecl.resultErrorType(),
                        model),
                errorName(functionDecl.resultErrorType()),
                null,
                model,
                diagnostics);
    }

    private void validateStruct(
            final PbsAst.StructDecl structDecl,
            final Model model,
            final DiagnosticSink diagnostics) {
        final var receiverType = TypeView.struct(structDecl.name());
        validateFieldDefaults(structDecl, model, diagnostics);
        for (final var method : structDecl.methods()) {
            validateCallableBody(
                    method.parameters(),
                    method.body(),
                    typeOps.callableReturnType(
                            method.returnKind(),
                            method.returnType(),
                            method.resultErrorType(),
                            model),
                    errorName(method.resultErrorType()),
                    receiverType,
                    model,
                    diagnostics);
        }
        for (final var ctor : structDecl.ctors()) {
            new PbsCtorInitializationAnalyzer(model).validate(structDecl, ctor, diagnostics);
            validateCallableBody(
                    ctor.parameters(),
                    ctor.body(),
                    TypeView.unit(),
                    null,
                    receiverType,
                    model,
                    diagnostics);
        }
    }

    void validateFieldDefaults(
            PbsAst.StructDecl structDecl, Model model, DiagnosticSink diagnostics) {
        final var receiverType = TypeView.struct(structDecl.name());
        for (var field : structDecl.fields()) {
            if (field.defaultValue() == null) continue;
            var value = field.defaultValue();
            if (!isFieldDefaultConstant(value)) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_FIELD_DEFAULT_CONSTANT",
                        "Field defaults must be literals",
                        value.span());
                continue;
            }
            var expected = typeOps.typeFromTypeRef(field.typeRef(), model, receiverType);
            var actual =
                    expressionAnalyzer
                            .analyzeExpression(
                                    value,
                                    new Scope(),
                                    expected,
                                    TypeView.unit(),
                                    null,
                                    null,
                                    model,
                                    diagnostics,
                                    PbsFlowSemanticSupport.ExprUse.VALUE,
                                    true,
                                    this::analyzeBlock)
                            .type();
            if (!typeOps.compatible(actual, expected)) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_FIELD_DEFAULT_TYPE",
                        "Field default does not match the declared type",
                        value.span());
            }
        }
    }

    private static boolean isFieldDefaultConstant(PbsAst.Expression expression) {
        while (expression instanceof PbsAst.GroupExpr group) expression = group.expression();
        if (expression instanceof PbsAst.UnaryExpr unary && "-".equals(unary.operator())) {
            expression = unary.expression();
            return expression instanceof PbsAst.IntLiteralExpr
                    || expression instanceof PbsAst.FloatLiteralExpr;
        }
        return expression instanceof PbsAst.IntLiteralExpr
                || expression instanceof PbsAst.FloatLiteralExpr
                || expression instanceof PbsAst.BoundedLiteralExpr
                || expression instanceof PbsAst.StringLiteralExpr
                || expression instanceof PbsAst.BoolLiteralExpr
                || expression instanceof PbsAst.NoneExpr;
    }

    private void validateService(
            final PbsAst.ServiceDecl serviceDecl,
            final Model model,
            final DiagnosticSink diagnostics) {
        final var receiverType = TypeView.service(serviceDecl.name());
        for (final var method : serviceDecl.methods()) {
            if (method.attributes().stream().anyMatch(a -> "IntrinsicCall".equals(a.name())))
                continue;
            validateCallableBody(
                    method.parameters(),
                    method.body(),
                    typeOps.callableReturnType(
                            method.returnKind(),
                            method.returnType(),
                            method.resultErrorType(),
                            model),
                    errorName(method.resultErrorType()),
                    receiverType,
                    model,
                    diagnostics);
        }
    }

    private PbsFlowBodyContext newCallableContext(
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model model,
            final DiagnosticSink diagnostics) {
        return new PbsFlowBodyContext(
                new Scope(), returnType, resultErrorName, receiverType, model, diagnostics);
    }

    private void validateCallableBody(
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.Block body,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model model,
            final DiagnosticSink diagnostics) {
        validateCallableBody(
                parameters,
                body,
                newCallableContext(returnType, resultErrorName, receiverType, model, diagnostics));
    }

    private String errorName(final PbsAst.TypeRef errorType) {
        return errorType == null ? null : errorType.name();
    }

    private void validateCallableBody(
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.Block body,
            final PbsFlowBodyContext context) {
        callableBodyAnalyzer.validateCallableBody(parameters, body, context);
    }

    private TypeView analyzeBlock(
            final PbsAst.Block block,
            final Scope outerScope,
            final TypeView returnType,
            final String resultErrorName,
            final TypeView receiverType,
            final Model model,
            final DiagnosticSink diagnostics,
            final boolean valueContext,
            final TypeView expectedType) {
        return statementAnalyzer()
                .analyzeBlock(
                        block,
                        new PbsFlowBodyContext(
                                outerScope,
                                returnType,
                                resultErrorName,
                                receiverType,
                                model,
                                diagnostics),
                        valueContext,
                        expectedType);
    }

    private TypeView analyzeBlock(
            final PbsAst.Block block,
            final PbsFlowBodyContext context,
            final boolean valueContext) {
        return statementAnalyzer().analyzeBlock(block, context, valueContext);
    }
}
