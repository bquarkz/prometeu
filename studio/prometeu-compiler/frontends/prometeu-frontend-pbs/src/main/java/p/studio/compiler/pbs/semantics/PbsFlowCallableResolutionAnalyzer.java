package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.PbsDiagnosticFacts;
import p.studio.compiler.pbs.PbsSdkNativeTransform;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.utilities.json.ImmutableJson;

final class PbsFlowCallableResolutionAnalyzer {
    @FunctionalInterface
    interface ExpressionAnalyzerDelegate {
        ExprResult analyze(PbsAst.Expression expression, PbsFlowExpressionContext context);
    }

    private final PbsFlowTypeOps typeOps;
    private final ExpressionAnalyzerDelegate expressionAnalyzerDelegate;

    PbsFlowCallableResolutionAnalyzer(
            final PbsFlowTypeOps typeOps,
            final ExpressionAnalyzerDelegate expressionAnalyzerDelegate) {
        this.typeOps = typeOps;
        this.expressionAnalyzerDelegate = expressionAnalyzerDelegate;
    }

    ExprResult analyzeCallExpression(
            final PbsAst.CallExpr callExpr, final PbsFlowExpressionContext context) {
        if (callExpr.callee() instanceof PbsAst.MemberExpr member
                && (member.memberName().equals("hasSome")
                        || member.memberName().equals("hasNone"))) {
            var receiver = analyzeValueExpression(member.receiver(), context, null).type();
            if (receiver.kind() == Kind.OPTIONAL) {
                if (!callExpr.arguments().isEmpty())
                    Diagnostics.error(
                            context.diagnostics(),
                            "E_SEM_OPTIONAL_PRESENCE_ARITY",
                            "Optional presence methods take no arguments",
                            callExpr.span());
                for (var argument : callExpr.arguments())
                    analyzeValueExpression(argument, context, null);
                return ExprResult.type(TypeView.bool());
            }
        }
        if (callExpr.callee() instanceof PbsAst.MemberExpr member
                && member.memberName().equals("clear")) {
            var receiver = analyzeValueExpression(member.receiver(), context, null).type();
            if (receiver.kind() == Kind.ROM_ARRAY) {
                Diagnostics.error(
                        context.diagnostics(),
                        "E_SEM_ROM_ARRAY_WRITE",
                        "ROM array elements are read-only",
                        callExpr.span());
                return ExprResult.type(TypeView.unit());
            }
            if (receiver.kind() == Kind.ROM_MAP || receiver.kind() == Kind.ROM_TABLE) {
                Diagnostics.error(
                        context.diagnostics(),
                        "E_SEM_ROM_MAP_WRITE",
                        "ROM map entries are read-only",
                        callExpr.span());
                return ExprResult.type(TypeView.unit());
            }
            if (receiver.kind() == Kind.ARRAY) {
                if (callExpr.arguments().size() != 1)
                    Diagnostics.error(
                            context.diagnostics(),
                            "E_SEM_ARRAY_CLEAR_ARITY",
                            "clear requires one index",
                            callExpr.span());
                for (var arg : callExpr.arguments()) {
                    var index =
                            analyzeValueExpression(
                                            arg,
                                            context,
                                            arg instanceof PbsAst.IntLiteralExpr
                                                    ? TypeView.longType()
                                                    : null)
                                    .type();
                    if (index.kind() != Kind.INT
                            && index.kind() != Kind.LONG
                            && index.kind() != Kind.UNKNOWN)
                        Diagnostics.error(
                                context.diagnostics(),
                                "E_SEM_ARRAY_INDEX_TYPE",
                                "Array index requires int or long",
                                arg.span());
                }
                return ExprResult.type(TypeView.unit());
            }
        }
        final boolean listIndexArgument =
                callExpr.callee() instanceof PbsAst.MemberExpr member
                        && Set.of("insert", "clearAt", "removeAt", "resize", "reserve")
                                .contains(member.memberName())
                        && context.model()
                                .isSdkIndexedCollection(
                                        analyzeValueExpression(member.receiver(), context, null)
                                                .type());
        final var callee = analyzeTargetExpression(callExpr.callee(), context, ExprUse.CALL_TARGET);

        final var expectedInputs =
                callee.callables().size() == 1
                        ? callee.callables().getFirst().inputTypes()
                        : List.<TypeView>of();
        final TypeView argumentType;
        if (callExpr.arguments().isEmpty()) {
            argumentType = TypeView.unit();
        } else if (callExpr.arguments().size() == 1) {
            var actual =
                    analyzeValueExpression(
                                    callExpr.arguments().getFirst(),
                                    context,
                                    expectedInputs.size() == 1 ? expectedInputs.getFirst() : null)
                            .type();
            argumentType =
                    listIndexArgument && actual.kind() == Kind.INT ? TypeView.longType() : actual;
        } else {
            final var fields = new ArrayList<TupleField>(callExpr.arguments().size());
            int argumentIndex = 0;
            for (final var argument : callExpr.arguments()) {
                final var expected =
                        argumentIndex < expectedInputs.size()
                                ? expectedInputs.get(argumentIndex)
                                : null;
                argumentIndex++;
                final var itemType = analyzeValueExpression(argument, context, expected).type();
                fields.add(
                        new TupleField(
                                null,
                                listIndexArgument
                                                && argumentIndex == 1
                                                && itemType.kind() == Kind.INT
                                        ? TypeView.longType()
                                        : itemType));
            }
            argumentType = TypeView.tuple(fields);
        }

        return resolveCallableApplication(
                callExpr.span(),
                callExpr.callee().span(),
                callee,
                argumentType,
                context.expectedType(),
                context.diagnostics(),
                context.model(),
                PbsDiagnosticFacts.symbol(callExpr.callee()));
    }

    ExprResult analyzeApplyExpression(
            final PbsAst.ApplyExpr applyExpr, final PbsFlowExpressionContext context) {
        final var callee =
                analyzeTargetExpression(applyExpr.callee(), context, ExprUse.APPLY_TARGET);
        boolean listIndex =
                applyExpr.callee() instanceof PbsAst.MemberExpr member
                        && Set.of("insert", "clearAt", "removeAt", "resize", "reserve")
                                .contains(member.memberName())
                        && context.model()
                                .isSdkIndexedCollection(
                                        analyzeValueExpression(member.receiver(), context, null)
                                                .type());
        TypeView argument;
        if (applyExpr.argument() instanceof PbsAst.TupleExpr tuple
                && !tuple.items().isEmpty()
                && tuple.items().getFirst().label() != null
                && callee.callables().size() == 1) {
            var candidate = callee.callables().getFirst();
            var byName = new HashMap<String, TypeView>();
            for (var item : tuple.items()) {
                var parameter =
                        candidate.parameters().stream()
                                .filter(p -> p.name().equals(item.label()))
                                .findFirst()
                                .orElse(null);
                if (parameter == null || byName.containsKey(item.label())) {
                    Diagnostics.error(
                            context.diagnostics(),
                            "E_SEM_NAMED_ARGUMENT",
                            "Unknown or duplicate named argument: " + item.label(),
                            item.span());
                }
                var actual =
                        analyzeValueExpression(
                                        item.expression(),
                                        context,
                                        parameter == null ? null : parameter.type())
                                .type();
                byName.put(
                        item.label(),
                        listIndex
                                        && parameter != null
                                        && parameter.order() == 0
                                        && actual.kind() == Kind.INT
                                ? TypeView.longType()
                                : actual);
            }
            var fields = new ArrayList<TupleField>();
            for (var parameter : candidate.parameters()) {
                if (!byName.containsKey(parameter.name()))
                    Diagnostics.error(
                            context.diagnostics(),
                            "E_SEM_NAMED_ARGUMENT",
                            "Missing named argument: " + parameter.name(),
                            applyExpr.span());
                fields.add(
                        new TupleField(
                                parameter.name(),
                                byName.getOrDefault(parameter.name(), TypeView.unknown())));
            }
            argument = TypeView.tuple(fields);
        } else {
            var inputs =
                    callee.callables().size() == 1
                            ? callee.callables().getFirst().inputTypes()
                            : List.<TypeView>of();
            var expected =
                    inputs.size() == 1
                            ? inputs.getFirst()
                            : inputs.isEmpty()
                                    ? null
                                    : TypeView.tuple(
                                            inputs.stream()
                                                    .map(t -> new TupleField(null, t))
                                                    .toList());
            argument = analyzeValueExpression(applyExpr.argument(), context, expected).type();
            if (listIndex && argument.kind() == Kind.INT) argument = TypeView.longType();
            else if (listIndex
                    && argument.kind() == Kind.TUPLE
                    && !argument.tupleFields().isEmpty()
                    && argument.tupleFields().getFirst().type().kind() == Kind.INT) {
                var fields = new ArrayList<>(argument.tupleFields());
                fields.set(0, new TupleField(fields.getFirst().label(), TypeView.longType()));
                argument = TypeView.tuple(fields);
            }
        }

        return resolveCallableApplication(
                applyExpr.span(),
                applyExpr.callee().span(),
                callee,
                argument,
                context.expectedType(),
                context.diagnostics(),
                context.model(),
                PbsDiagnosticFacts.symbol(applyExpr.callee()));
    }

    ExprResult analyzeMemberExpression(
            final PbsAst.MemberExpr memberExpr, final PbsFlowExpressionContext context) {
        final var assetReference = flattenAssetReference(memberExpr);
        if (assetReference != null && !hasRomAssetPrefix(assetReference, context.model())) {
            return resolveAssetReference(assetReference, memberExpr, context);
        }

        final var receiver = analyzeValueExpression(memberExpr.receiver(), context, null).type();
        final var model = context.model();
        final var diagnostics = context.diagnostics();
        final var receiverType = context.receiverType();
        final var use = context.use();

        if (receiver.kind() == Kind.ROM) {
            var declaration = model.romModels.declared(receiver.name());
            if (declaration != null)
                for (var field : declaration.fields()) {
                    if (field.name().equals(memberExpr.memberName()))
                        return ExprResult.type(model.typeFrom(field.typeRef()));
                }
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "Unknown ROM field " + receiver.name() + "." + memberExpr.memberName(),
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }
        if ((receiver.kind() == Kind.ARRAY || receiver.kind() == Kind.ROM_ARRAY)
                && memberExpr.memberName().equals("length")) {
            return ExprResult.type(TypeView.longType());
        }
        if (receiver.kind() == Kind.TYPE_REF) {
            final var enumCases = model.enums.get(receiver.name());
            if (enumCases != null && enumCases.contains(memberExpr.memberName())) {
                return ExprResult.type(TypeView.enumType(receiver.name()));
            }
            if (model.knownBuiltinTypeNames.contains(receiver.name())) {
                final var builtin = model.structInfo(receiver);
                if (builtin != null) {
                    final var methods = builtin.methods().get(memberExpr.memberName());
                    if (methods != null && !methods.isEmpty()) {
                        if (use == ExprUse.VALUE) {
                            diagnostics.error(
                                    PbsSemanticsErrors.E_SEM_BARE_METHOD_EXTRACTION.name(),
                                    "pbs.semantic.E_SEM_BARE_METHOD_EXTRACTION.4",
                                    Map.of(),
                                    "Bare method extraction is not allowed in PBS core",
                                    memberExpr.span());
                            return ExprResult.type(TypeView.unknown());
                        }
                        return ExprResult.callables(methods, true);
                    }
                }
            }
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "pbs.semantic.E_SEM_INVALID_MEMBER_ACCESS.17",
                    Map.of(),
                    "Invalid type member access",
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        if (receiver.kind() == Kind.TUPLE) {
            if (receiver.tupleFields().size() <= 1) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                        "pbs.semantic.E_SEM_INVALID_MEMBER_ACCESS.18",
                        Map.of(),
                        "Member projection is not defined for single-slot carrier values",
                        memberExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            for (final var field : receiver.tupleFields()) {
                if (memberExpr.memberName().equals(field.label())) {
                    return ExprResult.type(field.type());
                }
            }
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "Tuple label '%s' does not exist".formatted(memberExpr.memberName()),
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        if (receiver.kind() == Kind.STRUCT) {
            final var struct = model.structInfo(receiver);
            if (struct == null) {
                return ExprResult.type(TypeView.unknown());
            }
            final var field = struct.fields().get(memberExpr.memberName());
            if (field != null) {
                if (!canReadStructField(field, receiver, memberExpr.receiver(), receiverType)) {
                    Diagnostics.error(
                            diagnostics,
                            PbsSemanticsErrors.E_SEM_FIELD_READ_ACCESS_DENIED.name(),
                            "Read access to struct field '%s' is not permitted"
                                    .formatted(memberExpr.memberName()),
                            memberExpr.span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.type(field.type());
            }
            var sdkOwner =
                    model.contractTypes.declaration(
                            receiver.sourceType() == null
                                    ? PbsAst.TypeRef.simple(receiver.name(), memberExpr.span())
                                    : receiver.sourceType());
            boolean sdkSource =
                    memberExpr.memberName().startsWith("_iteration")
                            && sdkOwner != null
                            && sdkOwner.span().getFileId().equals(memberExpr.span().getFileId());
            boolean nativeTransformSibling =
                    PbsSdkNativeTransform.isTransform(sdkOwner)
                            && model.allowedFactoryOrigins.contains(sdkOwner.span());
            var callerOwner =
                    receiverType == null
                            ? null
                            : model.contractTypes.declaration(
                                    receiverType.sourceType() == null
                                            ? PbsAst.TypeRef.simple(
                                                    receiverType.name(), memberExpr.span())
                                            : receiverType.sourceType());
            boolean nativeSceneCleanup =
                    PbsSdkNativeTransform.isArena(sdkOwner)
                            && PbsSdkNativeTransform.isLiveScene(callerOwner)
                            && (memberExpr.memberName().equals("__snapshot_activation")
                                    || memberExpr.memberName().equals("__bind_scene")
                                    || memberExpr.memberName().equals("__cleanup_held")
                                    || memberExpr.memberName().equals("__cleanup_release")
                                    || memberExpr.memberName().equals("__prepare_managed_cleanup")
                                    || memberExpr.memberName().equals("__is_busy")
                                    || memberExpr.memberName().equals("__stage_validate")
                                    || memberExpr.memberName().equals("__mark_loading_attempt")
                                    || memberExpr.memberName().equals("__loading_attempt_reserved")
                                    || memberExpr.memberName().equals("__has_managed_binder")
                                    || memberExpr.memberName().equals("__complete_staged")
                                    || memberExpr.memberName().equals("__loading_in_progress"));
            boolean nativeSceneLoading =
                    PbsSdkNativeTransform.isLiveScene(sdkOwner)
                            && (PbsSdkNativeTransform.isArena(callerOwner)
                                    || callerOwner instanceof PbsAst.StructDecl loadingOwner
                                            && loadingOwner.name().equals("LoadingUI")
                                            && callerOwner
                                                    .span()
                                                    .getFileId()
                                                    .equals(sdkOwner.span().getFileId()))
                            && memberExpr.memberName().equals("__loading_should_stop");
            boolean arenaLowLookup =
                    PbsSdkNativeTransform.isArena(sdkOwner)
                            && sdkOwner.span().getFileId().equals(memberExpr.span().getFileId())
                            && (memberExpr.memberName().equals("__find_object")
                                    || memberExpr.memberName().equals("__find_behaviour"));
            boolean nativeOwner =
                    PbsSdkNativeTransform.isArena(sdkOwner)
                            || PbsSdkNativeTransform.isLiveScene(sdkOwner)
                            || PbsSdkNativeTransform.isLiveBehaviour(sdkOwner)
                            || PbsSdkNativeTransform.isTransform(sdkOwner);
            boolean sameOwner =
                    nativeOwner
                            ? sdkOwner != null
                                    && callerOwner != null
                                    && sdkOwner.span().equals(callerOwner.span())
                            : receiverType != null && receiver.name().equals(receiverType.name());
            boolean generatedIteration =
                    memberExpr.memberName().startsWith("_iteration")
                            && memberExpr.span().length() == 0;
            if (model.isSdkPrivateMember(receiver, memberExpr.memberName())
                    && !generatedIteration
                    && !sdkSource
                    && !nativeTransformSibling
                    && !nativeSceneCleanup
                    && !nativeSceneLoading
                    && !arenaLowLookup
                    && !sameOwner) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_SDK_PRIVATE_MEMBER",
                        "SDK storage adapters are private",
                        memberExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            final var methods = struct.methods().get(memberExpr.memberName());
            if (methods != null && !methods.isEmpty()) {
                if (use == ExprUse.VALUE) {
                    diagnostics.error(
                            PbsSemanticsErrors.E_SEM_BARE_METHOD_EXTRACTION.name(),
                            "pbs.semantic.E_SEM_BARE_METHOD_EXTRACTION.4",
                            Map.of(),
                            "Bare method extraction is not allowed in PBS core",
                            memberExpr.span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.callables(methods, true);
            }
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "Struct member '%s' does not exist".formatted(memberExpr.memberName()),
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        if (receiver.kind() == Kind.SERVICE) {
            final var service = model.services.get(receiver.name());
            if (service == null) {
                return ExprResult.type(TypeView.unknown());
            }
            var constant = model.constTypes.get(receiver.name() + "." + memberExpr.memberName());
            if (constant != null) return ExprResult.type(constant);
            final var methods = service.methods().get(memberExpr.memberName());
            if (methods != null && !methods.isEmpty()) {
                if (use == ExprUse.VALUE) {
                    diagnostics.error(
                            PbsSemanticsErrors.E_SEM_BARE_METHOD_EXTRACTION.name(),
                            "pbs.semantic.E_SEM_BARE_METHOD_EXTRACTION.4",
                            Map.of(),
                            "Bare method extraction is not allowed in PBS core",
                            memberExpr.span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.callables(methods, true);
            }
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "Service member '%s' does not exist".formatted(memberExpr.memberName()),
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        if (receiver.kind() == Kind.CONTRACT) {
            final var contract = model.contractInfo(receiver);
            if (contract == null) {
                return ExprResult.type(TypeView.unknown());
            }
            final var methods = contract.methods().get(memberExpr.memberName());
            if (methods != null && !methods.isEmpty()) {
                if (use == ExprUse.VALUE) {
                    diagnostics.error(
                            PbsSemanticsErrors.E_SEM_BARE_METHOD_EXTRACTION.name(),
                            "pbs.semantic.E_SEM_BARE_METHOD_EXTRACTION.4",
                            Map.of(),
                            "Bare method extraction is not allowed in PBS core",
                            memberExpr.span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.callables(methods, true);
            }
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    "Contract member '%s' does not exist".formatted(memberExpr.memberName()),
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        diagnostics.error(
                PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                "pbs.semantic.E_SEM_INVALID_MEMBER_ACCESS.16",
                Map.of(),
                "Invalid member access target",
                memberExpr.span());
        return ExprResult.type(TypeView.unknown());
    }

    private ExprResult resolveCallableApplication(
            final Span wholeSpan,
            final Span calleeSpan,
            final ExprResult callee,
            final TypeView argumentType,
            final TypeView expectedType,
            final DiagnosticSink diagnostics,
            final PbsFlowSemanticSupport.Model model,
            final String requestedSymbol) {
        final var candidates = callee.callables();
        if (candidates.isEmpty()) {
            PbsDiagnosticFacts.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_APPLY_NON_CALLABLE_TARGET.name(),
                    "Apply/call target is not callable",
                    calleeSpan,
                    "pbs.flow.call-target",
                    ImmutableJson.fields(
                            "construction",
                            "application",
                            "requestedSymbol",
                            requestedSymbol,
                            "calleeClassification",
                            callee.type().kind().name(),
                            "argumentType",
                            argumentType.kind().name(),
                            "resolutionConstraints",
                            expectedType == null ? null : expectedType.kind().name(),
                            "candidateCount",
                            candidates.size(),
                            "scopeFileId",
                            calleeSpan.getFileId().getId()),
                    FailureKind.PROGRAM_REJECTION);
            return ExprResult.type(TypeView.unknown());
        }

        final var compatible = new ArrayList<CallableSymbol>();
        for (final var candidate : candidates) {
            if (typeOps.inputCompatible(candidate.inputTypes(), argumentType)) {
                compatible.add(candidate);
            }
        }

        if (compatible.isEmpty()) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_APPLY_UNRESOLVED_OVERLOAD.name(),
                    "pbs.E_SEM_APPLY_UNRESOLVED_OVERLOAD",
                    Map.of(),
                    "No callable overload matches the provided argument; numeric carriers require explicit conversion",
                    wholeSpan);
            return ExprResult.type(TypeView.unknown());
        }

        if (compatible.size() > 1 && expectedType != null) {
            final var narrowed =
                    compatible.stream()
                            .filter(candidate ->
                                    typeOps.compatible(candidate.outputType(), expectedType))
                            .toList();
            if (narrowed.size() == 1) {
                if (model.callableSelection != null)
                    model.callableSelection.accept(calleeSpan, narrowed.getFirst().span());
                return narrowed.getFirst().callResult();
            }
            if (!narrowed.isEmpty()) {
                if (model.callableAmbiguity != null)
                    model.callableAmbiguity.accept(
                            calleeSpan, narrowed.stream().map(CallableSymbol::span).toList());
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_APPLY_AMBIGUOUS_OVERLOAD.name(),
                        "pbs.semantic.E_SEM_APPLY_AMBIGUOUS_OVERLOAD.2",
                        Map.of(),
                        "Callable overload resolution remains ambiguous",
                        wholeSpan);
                return ExprResult.type(TypeView.unknown());
            }
        }

        if (compatible.size() > 1) {
            if (model.callableAmbiguity != null)
                model.callableAmbiguity.accept(
                        calleeSpan, compatible.stream().map(CallableSymbol::span).toList());
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_APPLY_AMBIGUOUS_OVERLOAD.name(),
                    "pbs.semantic.E_SEM_APPLY_AMBIGUOUS_OVERLOAD.1",
                    Map.of(),
                    "Callable overload resolution is ambiguous",
                    wholeSpan);
            return ExprResult.type(TypeView.unknown());
        }

        if (model.callableSelection != null)
            model.callableSelection.accept(calleeSpan, compatible.getFirst().span());
        return compatible.getFirst().callResult();
    }

    private boolean canReadStructField(
            final PbsFlowSemanticSupport.StructFieldInfo field,
            final TypeView receiver,
            final PbsAst.Expression receiverExpr,
            final TypeView currentReceiverType) {
        if (field.isPublic()) {
            return true;
        }
        return receiverExpr instanceof PbsAst.ThisExpr
                && currentReceiverType != null
                && currentReceiverType.kind() == Kind.STRUCT
                && receiver.kind() == Kind.STRUCT
                && receiver.name().equals(currentReceiverType.name());
    }

    private ExprResult resolveAssetReference(
            final String assetReference,
            final PbsAst.MemberExpr memberExpr,
            final PbsFlowExpressionContext context) {
        final var diagnostics = context.diagnostics();
        final var model = context.model();
        if (model.integerAssetMembers.contains(assetReference))
            return ExprResult.type(TypeView.intType());
        final var resolvedAssetId = model.resolveAssetId(assetReference);
        if (resolvedAssetId != null) {
            var modelName = model.romAssets.get(assetReference);
            if (modelName != null) return ExprResult.type(TypeView.rom(modelName));
            return ExprResult.type(TypeView.addressable(assetReference));
        }
        int separator = assetReference.indexOf('/');
        if (separator > 0) {
            String owner = assetReference.substring(0, separator);
            String message =
                    model.resolveAssetId(owner) == null
                            ? "Bank '%s' is absent from the published surface".formatted(owner)
                            : "Bank '%s' does not publish member '%s'"
                                    .formatted(owner, assetReference.substring(separator + 1));
            Diagnostics.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                    message,
                    memberExpr.span());
            return ExprResult.type(TypeView.unknown());
        }
        if (model.isAssetNamespace(assetReference)) {
            if (context.use() == ExprUse.VALUE) {
                Diagnostics.error(
                        diagnostics,
                        PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                        "Asset namespace '%s' is not a terminal Addressable value"
                                .formatted(assetReference),
                        memberExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            return ExprResult.type(TypeView.assetNamespace(assetReference));
        }
        Diagnostics.error(
                diagnostics,
                PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS.name(),
                "Asset reference '%s' does not resolve in the backend-provided surface"
                        .formatted(assetReference),
                memberExpr.span());
        return ExprResult.type(TypeView.unknown());
    }

    private boolean hasRomAssetPrefix(String path, Model model) {
        for (int end = path.lastIndexOf('.'); end > 0; end = path.lastIndexOf('.', end - 1)) {
            if (model.romAssets.containsKey(path.substring(0, end))) return true;
        }
        return false;
    }

    static String flattenAssetReference(final PbsAst.Expression expression) {
        if (expression instanceof PbsAst.IdentifierExpr identifierExpr) {
            return "assets".equals(identifierExpr.name()) ? "assets" : null;
        }
        if (!(expression instanceof PbsAst.MemberExpr memberExpr)) {
            return null;
        }
        final var receiverPath = flattenAssetReference(memberExpr.receiver());
        if (receiverPath == null || receiverPath.isBlank()) {
            return null;
        }
        return receiverPath + "." + memberExpr.memberName();
    }

    private ExprResult analyzeValueExpression(
            final PbsAst.Expression expression,
            final PbsFlowExpressionContext context,
            final TypeView expectedType) {
        return expressionAnalyzerDelegate.analyze(
                expression,
                context.withExpectedType(expectedType)
                        .withUse(ExprUse.VALUE)
                        .withValueContext(true));
    }

    private ExprResult analyzeTargetExpression(
            final PbsAst.Expression expression,
            final PbsFlowExpressionContext context,
            final ExprUse use) {
        return expressionAnalyzerDelegate.analyze(
                expression, context.withExpectedType(null).withUse(use).withValueContext(true));
    }
}
