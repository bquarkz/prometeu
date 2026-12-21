package p.studio.compiler.pbs.semantics;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.ExprResult;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Kind;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

final class PbsFlowControlExpressionAnalyzer {
    @FunctionalInterface
    interface ExpressionAnalyzerDelegate {
        ExprResult analyze(PbsAst.Expression expression, PbsFlowExpressionContext context);
    }

    @FunctionalInterface
    interface BlockAnalysisDelegate {
        TypeView analyze(
                PbsAst.Block block, PbsFlowExpressionContext context, boolean valueContext);
    }

    private final PbsFlowTypeOps typeOps;
    private final ExpressionAnalyzerDelegate expressionAnalyzerDelegate;
    private final BlockAnalysisDelegate blockAnalysisDelegate;

    PbsFlowControlExpressionAnalyzer(
            final PbsFlowTypeOps typeOps,
            final ExpressionAnalyzerDelegate expressionAnalyzerDelegate,
            final BlockAnalysisDelegate blockAnalysisDelegate) {
        this.typeOps = typeOps;
        this.expressionAnalyzerDelegate = expressionAnalyzerDelegate;
        this.blockAnalysisDelegate = blockAnalysisDelegate;
    }

    TypeView analyzeSwitchExpression(
            final PbsAst.SwitchExpr switchExpr, final PbsFlowExpressionContext context) {
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        final var selector = analyzeValueExpression(switchExpr.selector(), context, null).type();

        final var selectorComparable =
                typeOps.isScalarComparable(selector) || selector.kind() == Kind.ENUM;
        if (!selectorComparable) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_SWITCH_SELECTOR_INVALID.name(),
                    "pbs.E_SEM_SWITCH_SELECTOR_INVALID",
                    Map.of(),
                    "Switch selector type is not supported",
                    switchExpr.selector().span());
        }

        final var seenPatterns = new HashSet<String>();
        boolean hasWildcard = false;
        PbsAst.WildcardSwitchKind wildcardKind = null;
        int wildcardCount = 0;
        TypeView armType = null;

        for (final var arm : switchExpr.arms()) {
            if (arm.pattern() instanceof PbsAst.WildcardSwitchPattern wildcardPattern) {
                hasWildcard = true;
                if (wildcardPattern.kind() != PbsAst.WildcardSwitchKind.RECOVERY) {
                    wildcardCount++;
                    if (wildcardCount == 1) {
                        wildcardKind = wildcardPattern.kind();
                    } else if (wildcardKind != wildcardPattern.kind()) {
                        diagnostics.error(
                                PbsSemanticsErrors.E_SEM_SWITCH_DUPLICATE_PATTERN.name(),
                                "pbs.semantic.E_SEM_SWITCH_DUPLICATE_PATTERN.32",
                                Map.of(),
                                "Switch wildcard arms cannot mix 'default' and '_'",
                                arm.pattern().span());
                    } else {
                        diagnostics.error(
                                PbsSemanticsErrors.E_SEM_SWITCH_DUPLICATE_PATTERN.name(),
                                "pbs.semantic.E_SEM_SWITCH_DUPLICATE_PATTERN.31",
                                Map.of(),
                                "Duplicate switch wildcard pattern",
                                arm.pattern().span());
                    }
                }
            } else {
                final var patternKey = switchPatternKey(arm.pattern());
                if (!seenPatterns.add(patternKey)) {
                    diagnostics.error(
                            PbsSemanticsErrors.E_SEM_SWITCH_DUPLICATE_PATTERN.name(),
                            "pbs.semantic.E_SEM_SWITCH_DUPLICATE_PATTERN.30",
                            Map.of(),
                            "Duplicate switch pattern",
                            arm.pattern().span());
                }
            }

            final var patternType = switchPatternType(arm.pattern(), model, diagnostics);
            if (patternType != null && !typeOps.compatible(patternType, selector)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_SWITCH_PATTERN_TYPE_MISMATCH.name(),
                        "pbs.semantic.E_SEM_SWITCH_PATTERN_TYPE_MISMATCH.33",
                        Map.of(),
                        "Switch pattern is not compatible with selector type",
                        arm.pattern().span());
            }

            final var currentArmType = blockAnalysisDelegate.analyze(arm.block(), context, true);
            if (armType == null) {
                armType = currentArmType;
            } else if (!typeOps.compatible(currentArmType, armType)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_SWITCH_ARM_TYPE_MISMATCH.name(),
                        "pbs.E_SEM_SWITCH_ARM_TYPE_MISMATCH",
                        Map.of(),
                        "Switch arm block types must be compatible",
                        arm.span());
            }
        }

        if (context.valueContext() && !hasWildcard) {
            var exhaustive = false;
            if (selector.kind() == Kind.ENUM) {
                final var allCases = model.enums.get(selector.name());
                if (allCases != null) {
                    final var covered = new HashSet<String>();
                    for (final var arm : switchExpr.arms()) {
                        if (arm.pattern() instanceof PbsAst.EnumCaseSwitchPattern enumCasePattern
                                && enumCasePattern.path().segments().size() == 2
                                && selector.name()
                                        .equals(enumCasePattern.path().segments().getFirst())) {
                            covered.add(enumCasePattern.path().segments().get(1));
                        }
                    }
                    exhaustive = covered.containsAll(allCases);
                }
            }
            if (!exhaustive) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_SWITCH_NON_EXHAUSTIVE.name(),
                        "pbs.E_SEM_SWITCH_NON_EXHAUSTIVE",
                        Map.of(),
                        "Switch expression in value position must be exhaustive",
                        switchExpr.span());
            }
        }

        if (armType == null) {
            return TypeView.unit();
        }
        if (context.expectedType() != null && typeOps.compatible(armType, context.expectedType())) {
            return context.expectedType();
        }
        return armType;
    }

    TypeView analyzeHandleExpression(
            final PbsAst.HandleExpr handleExpr, final PbsFlowExpressionContext context) {
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        final var resultErrorName = context.resultErrorName();
        final var sourceType = analyzeValueExpression(handleExpr.value(), context, null).type();
        if (sourceType.kind() != Kind.RESULT) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_HANDLE_NON_RESULT.name(),
                    "pbs.E_SEM_HANDLE_NON_RESULT",
                    Map.of(),
                    "Handle requires result expression",
                    handleExpr.value().span());
            return TypeView.unknown();
        }
        if (resultErrorName == null) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_HANDLE_ERROR_MISMATCH.name(),
                    "pbs.semantic.E_SEM_HANDLE_ERROR_MISMATCH.12",
                    Map.of(),
                    "Handle requires enclosing callable with result return",
                    handleExpr.span());
        }

        final var sourceErrorName =
                sourceType.errorType() == null ? null : sourceType.errorType().name();
        final var sourceCases = PbsErrorPathVisibility.cases(sourceType.errorType(), model);
        final var sourcePayloadType =
                sourceType.inner() == null ? TypeView.unknown() : sourceType.inner();
        final var matchedCases = new HashSet<String>();
        var hasWildcard = false;

        for (final var arm : handleExpr.arms()) {
            if (arm.pattern() instanceof PbsAst.WildcardHandlePattern) {
                hasWildcard = true;
            } else if (arm.pattern()
                    instanceof PbsAst.ErrorPathHandlePattern errorPathHandlePattern) {
                final var segments = errorPathHandlePattern.path().segments();
                if (segments.size() == 2) {
                    final var errorName = segments.getFirst();
                    final var caseName = segments.get(1);
                    if (!PbsErrorPathVisibility.sameError(errorName, sourceType.errorType(), model)
                            || !sourceCases.contains(caseName)) {
                        diagnostics.error(
                                PbsSemanticsErrors.E_SEM_HANDLE_ERROR_MISMATCH.name(),
                                "pbs.semantic.E_SEM_HANDLE_ERROR_MISMATCH.9",
                                Map.of(),
                                "Handle arm pattern does not match source result error type",
                                arm.pattern().span());
                    } else if (!matchedCases.add(caseName)) {
                        diagnostics.error(
                                PbsSemanticsErrors.E_SEM_HANDLE_ERROR_MISMATCH.name(),
                                "pbs.semantic.E_SEM_HANDLE_ERROR_MISMATCH.8",
                                Map.of(),
                                "Handle arm duplicates same error case pattern",
                                arm.pattern().span());
                    }
                }
            }

            if (arm.remapTarget() != null) {
                if (!matchesTargetError(
                        arm.remapTarget(), context.returnType().errorType(), model)) {
                    diagnostics.error(
                            PbsSemanticsErrors.E_SEM_HANDLE_ERROR_MISMATCH.name(),
                            "pbs.semantic.E_SEM_HANDLE_ERROR_MISMATCH.11",
                            Map.of(),
                            "Handle remap target must match enclosing callable result error type",
                            arm.remapTarget().span());
                }
                continue;
            }
            analyzeHandleBlockArm(arm, context, sourcePayloadType, model, diagnostics);
        }

        if (!hasWildcard && !sourceCases.isEmpty() && !matchedCases.containsAll(sourceCases)) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_HANDLE_ERROR_MISMATCH.name(),
                    "pbs.semantic.E_SEM_HANDLE_ERROR_MISMATCH.10",
                    Map.of(),
                    "Handle mapping is not exhaustive for source result error cases",
                    handleExpr.span());
        }

        return sourceType.inner() == null ? TypeView.unknown() : sourceType.inner();
    }

    private void analyzeHandleBlockArm(
            final PbsAst.HandleArm arm,
            final PbsFlowExpressionContext context,
            final TypeView sourcePayloadType,
            final PbsFlowSemanticSupport.Model model,
            final DiagnosticSink diagnostics) {
        final var resultErrorName = context.resultErrorName();
        if (arm.block() == null) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_HANDLE_ARM_TERMINAL_INVALID.name(),
                    "pbs.semantic.E_SEM_HANDLE_ARM_TERMINAL_INVALID.7",
                    Map.of(),
                    "Handle block arm must terminate with 'ok(...)' or 'err(E.case)'",
                    arm.span());
            return;
        }

        final var block = arm.block();
        final var terminal = unwrapGroup(block.tailExpression());
        if (terminal instanceof PbsAst.OkExpr okExpr) {
            final var payloadBlock =
                    new PbsAst.Block(block.statements(), okExpr.value(), block.span());
            final var actualPayloadType =
                    blockAnalysisDelegate.analyze(payloadBlock, context, true);
            if (!typeOps.compatible(actualPayloadType, sourcePayloadType)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_RESULT_OK_PAYLOAD_MISMATCH.name(),
                        "pbs.semantic.E_SEM_RESULT_OK_PAYLOAD_MISMATCH.28",
                        Map.of(),
                        "Handle arm 'ok(...)' payload is incompatible with source result payload type",
                        okExpr.value().span());
            }
            return;
        }

        if (terminal instanceof PbsAst.ErrExpr errExpr) {
            final var statementsOnly = new PbsAst.Block(block.statements(), null, block.span());
            blockAnalysisDelegate.analyze(statementsOnly, context, false);
            if (resultErrorName != null
                    && !matchesTargetError(
                            errExpr.errorPath(), context.returnType().errorType(), model)) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_RESULT_ERROR_LABEL_INVALID.name(),
                        "pbs.semantic.E_SEM_RESULT_ERROR_LABEL_INVALID.23",
                        Map.of(),
                        "Error label in handle arm 'err(...)' does not match enclosing result error type",
                        errExpr.errorPath().span());
            }
            return;
        }

        if (block.tailExpression() == null) {
            final var statementsOnly = new PbsAst.Block(block.statements(), null, block.span());
            blockAnalysisDelegate.analyze(statementsOnly, context, false);
        } else {
            blockAnalysisDelegate.analyze(block, context, true);
        }
        diagnostics.error(
                PbsSemanticsErrors.E_SEM_HANDLE_ARM_TERMINAL_INVALID.name(),
                "pbs.semantic.E_SEM_HANDLE_ARM_TERMINAL_INVALID.7",
                Map.of(),
                "Handle block arm must terminate with 'ok(...)' or 'err(E.case)'",
                block.span());
    }

    private String switchPatternKey(final PbsAst.SwitchPattern pattern) {
        if (pattern instanceof PbsAst.WildcardSwitchPattern) {
            return "<wildcard>";
        }
        if (pattern instanceof PbsAst.EnumCaseSwitchPattern enumCaseSwitchPattern) {
            return "enum:" + String.join(".", enumCaseSwitchPattern.path().segments().asList());
        }
        if (pattern instanceof PbsAst.LiteralSwitchPattern literalSwitchPattern) {
            return "lit:" + literalSwitchPattern.literal().toString();
        }
        return "<unknown>";
    }

    private TypeView switchPatternType(
            final PbsAst.SwitchPattern pattern,
            final PbsFlowSemanticSupport.Model model,
            final DiagnosticSink diagnostics) {
        if (pattern instanceof PbsAst.WildcardSwitchPattern) {
            return null;
        }
        if (pattern instanceof PbsAst.EnumCaseSwitchPattern enumCaseSwitchPattern) {
            final var segments = enumCaseSwitchPattern.path().segments();
            if (segments.size() != 2) {
                return TypeView.unknown();
            }
            final var enumName = segments.getFirst();
            final var caseName = segments.get(1);
            final var enumCases =
                    visible(enumName, model, PbsAst.EnumDecl.class)
                            ? model.enums.get(enumName)
                            : null;
            if (enumCases == null || !enumCases.contains(caseName)) {
                Diagnostics.error(
                        diagnostics,
                        PbsSemanticsErrors.E_SEM_SWITCH_PATTERN_TYPE_MISMATCH.name(),
                        "Enum case pattern '%s.%s' does not resolve".formatted(enumName, caseName),
                        enumCaseSwitchPattern.span());
                return TypeView.unknown();
            }
            return TypeView.enumType(enumName);
        }
        if (pattern instanceof PbsAst.LiteralSwitchPattern literalSwitchPattern) {
            final var literal = literalSwitchPattern.literal();
            if (literal instanceof PbsAst.IntLiteralExpr
                    || literal instanceof PbsAst.BoundedLiteralExpr) {
                return TypeView.intType();
            }
            if (literal instanceof PbsAst.FloatLiteralExpr) {
                return TypeView.floatType();
            }
            if (literal instanceof PbsAst.BoolLiteralExpr) {
                return TypeView.bool();
            }
            if (literal instanceof PbsAst.StringLiteralExpr) {
                return TypeView.str();
            }
        }
        return TypeView.unknown();
    }

    private boolean matchesTargetError(
            final PbsAst.ErrorPath path,
            final TypeView resultErrorType,
            final PbsFlowSemanticSupport.Model model) {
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

    private static boolean visible(String name, PbsFlowSemanticSupport.Model model, Class<?> kind) {
        return model.sourceBindings == null
                || model.sourceBindings.declarations().getOrDefault(name, List.of()).stream()
                        .anyMatch(kind::isInstance);
    }

    private PbsAst.Expression unwrapGroup(final PbsAst.Expression expression) {
        if (expression == null) {
            return null;
        }
        if (expression instanceof PbsAst.GroupExpr groupExpr) {
            return unwrapGroup(groupExpr.expression());
        }
        return expression;
    }

    private ExprResult analyzeValueExpression(
            final PbsAst.Expression expression,
            final PbsFlowExpressionContext context,
            final TypeView expectedType) {
        return expressionAnalyzerDelegate.analyze(
                expression,
                context.withExpectedType(expectedType)
                        .withUse(PbsFlowSemanticSupport.ExprUse.VALUE)
                        .withValueContext(true));
    }
}
