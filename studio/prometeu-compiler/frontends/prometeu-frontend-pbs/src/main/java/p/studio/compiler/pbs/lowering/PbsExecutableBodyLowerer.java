package p.studio.compiler.pbs.lowering;

import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;
import static p.studio.compiler.pbs.lowering.PbsExecutableLoweringModels.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRReservedMetadata.BuiltinConstSurface;
import p.studio.compiler.models.IRReservedMetadata.HostMethodBinding;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.pbs.PbsCallableSlotCounter;
import p.studio.compiler.pbs.PbsDiagnosticFacts;
import p.studio.compiler.pbs.PbsFieldDefaults;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.PbsSdkMemcard;
import p.studio.compiler.pbs.PbsSdkNativeTransform;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.PbsTypeSubstitution;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsSemanticsErrors;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticPhase;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.identifiers.NameId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.IntrinsicTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.json.ImmutableJson;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsExecutableBodyLowerer {
    private final PbsExecutableCallsiteEmitter callsiteEmitter = new PbsExecutableCallsiteEmitter();
    private final PbsExecutableStackAnalyzer stackAnalyzer = new PbsExecutableStackAnalyzer();

    PbsLoweredExecutableBody lower(
            final PbsAst.FunctionDecl functionDecl,
            final String callableName,
            final String closureNamespace,
            final DiagnosticSink diagnostics,
            final NameTable nameTable,
            final PbsExecutableMetadataIndex metadataIndex,
            final PbsExecutableCallableRegistry callableRegistry,
            final IntrinsicTable intrinsicIdTable) {
        final var localSlotByNameId =
                initialLocalSlots(functionDecl, nameTable, metadataIndex.types());
        final var localOwnerByNameId = initialLocalOwners(functionDecl, nameTable, metadataIndex);
        final var context =
                new PbsExecutableLoweringContext(
                        diagnostics,
                        nameTable,
                        metadataIndex,
                        callableRegistry,
                        intrinsicIdTable,
                        closureNamespace,
                        localSlotByNameId,
                        localOwnerByNameId,
                        functionDecl.parameters().stream()
                                .mapToInt(p -> metadataIndex.types().slots(p.typeRef()))
                                .sum());
        int debugParameterSlot = 0;
        for (var parameter : functionDecl.parameters()) {
            context.localTypes.put(parameter.name(), parameter.typeRef());
            int width = metadataIndex.types().slots(parameter.typeRef());
            context.debugLocals.add(
                    ImmutableJson.fields(
                            "name",
                            parameter.name(),
                            "slot",
                            debugParameterSlot,
                            "width",
                            width,
                            "type",
                            metadataIndex.types().canonical(parameter.typeRef()),
                            "start",
                            functionDecl.span().getStart(),
                            "end",
                            functionDecl.span().getEnd()));
            debugParameterSlot += width;
        }
        var separator = callableName.indexOf('.');
        if (separator > 0
                && metadataIndex.types().services.containsKey(callableName.substring(0, separator)))
            context.serviceOwner = callableName.substring(0, separator);
        context.returnType = functionDecl.returnType();
        context.returnKind = functionDecl.returnKind();
        context.resultErrorType = functionDecl.resultErrorType();
        int captureIndex = 0;
        for (var capture :
                metadataIndex
                        .types()
                        .capturesByFunction
                        .getOrDefault(functionDecl.name(), List.of())) {
            var type = capture.typeRef();
            for (var part : context.types().results(type))
                registry(
                        GET_CAPTURE,
                        null,
                        captureIndex++,
                        0,
                        registryWidth(part, context),
                        capture.span(),
                        context);
            context.localTypes.put(capture.label(), type);
            int slot = context.declareLocalSlots(capture.label(), context.types().slots(type));
            emitStoreLocalSlots(slot, context.types().slots(type), capture.span(), context);
        }
        var binding =
                functionDecl.attributes().stream()
                        .filter(a -> "IntrinsicCall".equals(a.name()))
                        .findFirst();
        final boolean terminated;
        var storageBinding =
                PbsSdkCollections.attribute(functionDecl.attributes(), "StoragePrimitive");
        var identityBinding =
                PbsSdkCollections.attribute(functionDecl.attributes(), "IdentityPrimitive");
        if (identityBinding != null) {
            lowerIdentityPrimitive(functionDecl, identityBinding, context);
            terminated = true;
        } else if (storageBinding != null) {
            lowerStoragePrimitive(functionDecl, storageBinding, context);
            terminated = true;
        } else if (binding.isPresent()) {
            var attribute = binding.get();
            var name =
                    attribute.arguments().stream()
                            .filter(a -> "name".equals(a.name()))
                            .map(a -> ((PbsAst.AttributeStringValue) a.value()).value())
                            .findFirst()
                            .orElseThrow();
            if (name.startsWith("\"")) name = name.substring(1, name.length() - 1);
            long version =
                    attribute.arguments().stream()
                            .filter(a -> "version".equals(a.name()))
                            .mapToLong(a -> ((PbsAst.AttributeIntValue) a.value()).value())
                            .findFirst()
                            .orElseThrow();
            int slots = 0;
            for (var parameter : functionDecl.parameters()) {
                int width = context.types().slots(parameter.typeRef());
                emitLoadLocalSlots(slots, width, parameter.span(), context);
                slots += width;
            }
            context.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.CALL_INTRINSIC,
                                    "",
                                    null,
                                    new IRBackendExecutableFunction.IntrinsicCallMetadata(
                                            name,
                                            version,
                                            intrinsicIdTable.register(name, version)),
                                    slots,
                                    context.types().slots(functionDecl.returnType()),
                                    functionDecl.span()));
            context.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.RET,
                                    "",
                                    null,
                                    null,
                                    null,
                                    functionDecl.span()));
            terminated = true;
        } else terminated = lowerBlock(functionDecl.body(), context);
        finalizeFunctionInstructions(functionDecl, context, terminated);

        final var returnSlots =
                context.types().returnSlots(functionDecl.returnKind(), functionDecl.returnType());
        final int maxStackSlots;
        try {
            maxStackSlots =
                    stackAnalyzer.analyzeMaxStackSlots(
                            ReadOnlyList.wrap(context.instructions()), returnSlots);
        } catch (PbsExecutableStackAnalyzer.ExecutableLoweringAnalysisException e) {
            PbsDiagnosticFacts.error(
                    diagnostics,
                    PbsSemanticsErrors.E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE.name(),
                    e.getMessage(),
                    functionDecl.span(),
                    "pbs.lowering.stack-shape",
                    ImmutableJson.fields(
                            "construction",
                            "function",
                            "symbol",
                            functionDecl.name(),
                            "declaredTypes",
                            context.types().canonical(functionDecl.returnType()),
                            "declaredResultSlots",
                            returnSlots,
                            "instructionCount",
                            context.instructions().size(),
                            "condition",
                            e.getMessage()),
                    FailureKind.INTERNAL_FAILURE);
            return null;
        }
        final var localSlots =
                Math.max(
                        0,
                        context.nextLocalSlot()
                                - functionDecl.parameters().stream()
                                        .mapToInt(p -> context.types().slots(p.typeRef()))
                                        .sum());
        return new PbsLoweredExecutableBody(
                ReadOnlyList.wrap(context.instructions()),
                localSlots,
                maxStackSlots,
                List.copyOf(context.debugLocals));
    }

    private Map<NameId, Integer> initialLocalSlots(
            final PbsAst.FunctionDecl functionDecl,
            final NameTable nameTable,
            final PbsRuntimeTypes types) {
        final var localSlotByNameId = new HashMap<NameId, Integer>();
        int slot = 0;
        for (var parameter : functionDecl.parameters()) {
            localSlotByNameId.put(nameTable.register(parameter.name()), slot);
            slot += types.slots(parameter.typeRef());
        }
        return localSlotByNameId;
    }

    private Map<NameId, String> initialLocalOwners(
            final PbsAst.FunctionDecl functionDecl,
            final NameTable nameTable,
            final PbsExecutableMetadataIndex metadataIndex) {
        final var localOwnerByNameId = new HashMap<NameId, String>();
        for (final var parameter : functionDecl.parameters()) {
            final var ownerCanonical =
                    resolveBuiltinOwnerCanonical(parameter.typeRef(), metadataIndex);
            if (!ownerCanonical.isBlank()) {
                localOwnerByNameId.put(nameTable.register(parameter.name()), ownerCanonical);
            }
        }
        return localOwnerByNameId;
    }

    private int returnSlotsFor(final PbsAst.FunctionDecl functionDecl) {
        return PbsCallableSlotCounter.returnSlots(
                functionDecl.returnKind(), functionDecl.returnType());
    }

    private void finalizeFunctionInstructions(
            final PbsAst.FunctionDecl functionDecl,
            final PbsExecutableLoweringContext context,
            final boolean terminated) {
        if (terminated) {
            return;
        }
        var returnType = PbsRuntimeTypes.unwrap(context.returnType);
        if (returnType != null && returnType.kind() == PbsAst.TypeRefKind.OPTIONAL) {
            emitDefault(context.types().registryType(returnType), 1, functionDecl.span(), context);
        }
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                null,
                                functionDecl.span()));
    }

    private boolean lowerBlock(
            final PbsAst.Block block, final PbsExecutableLoweringContext context) {
        if (block == null) {
            return false;
        }
        final var scope = context.snapshotScope();
        context.debugScopeEnds.push(block.span().getEnd());
        var terminated = false;
        for (final var statement : block.statements()) {
            if (terminated) {
                break;
            }
            terminated = lowerStatement(statement, context);
        }
        if (!terminated && block.tailExpression() != null) {
            lowerExpression(block.tailExpression(), context);
        }
        context.debugScopeEnds.pop();
        context.restoreScope(scope);
        return terminated;
    }

    private boolean lowerStatement(
            final PbsAst.Statement statement, final PbsExecutableLoweringContext context) {
        if (statement == null) {
            return false;
        }
        return switch (statement) {
            case PbsAst.LetStatement letStatement -> lowerLetStatement(letStatement, context);
            case PbsAst.AssignStatement assignStatement ->
                    lowerAssignStatement(assignStatement, context);
            case PbsAst.ReturnStatement returnStatement ->
                    lowerReturnStatement(returnStatement, context);
            case PbsAst.IfStatement ifStatement -> lowerIfStatement(ifStatement, context);
            case PbsAst.ForStatement forStatement -> lowerForStatement(forStatement, context);
            case PbsAst.WhileStatement whileStatement ->
                    lowerWhileStatement(whileStatement, context);
            case PbsAst.ExpressionStatement expressionStatement -> {
                lowerExpression(expressionStatement.expression(), context);
                discardIgnoredValueSlots(expressionStatement.expression(), context);
                yield false;
            }
            case PbsAst.BreakStatement breakStatement ->
                    lowerBreakStatement(breakStatement, context);
            case PbsAst.ContinueStatement continueStatement ->
                    lowerContinueStatement(continueStatement, context);
        };
    }

    private boolean lowerLetStatement(
            final PbsAst.LetStatement letStatement, final PbsExecutableLoweringContext context) {
        final var inferredOwner =
                callsiteEmitter.resolveExpressionOwnerForLowering(
                        letStatement.initializer(), context);
        final var tupleProjection = tupleProjectionOf(letStatement.initializer(), context);
        final var localType =
                letStatement.explicitType() != null
                        ? letStatement.explicitType()
                        : expressionType(letStatement.initializer(), context);
        final var valueSlots =
                localType != null
                        ? context.types().slots(localType)
                        : Math.max(1, materializedValueSlots(letStatement.initializer(), context));
        lowerExpected(letStatement.initializer(), localType, context);
        context.localTypes.put(letStatement.name(), localType);
        context.localSlotByNameId().remove(context.nameTable().register(letStatement.name()));
        final var localSlot = context.declareLocalSlots(letStatement.name(), valueSlots);
        if (!context.debugScopeEnds.isEmpty())
            context.debugLocals.add(
                    ImmutableJson.fields(
                            "name",
                            letStatement.name(),
                            "slot",
                            localSlot,
                            "width",
                            valueSlots,
                            "type",
                            localType == null ? "" : context.types().canonical(localType),
                            "start",
                            letStatement.span().getEnd(),
                            "end",
                            context.debugScopeEnds.peek()));
        final var localOwner =
                inferredOwner.isBlank()
                        ? resolveBuiltinOwnerCanonical(localType, context.metadataIndex())
                        : inferredOwner;
        context.bindLocalOwner(letStatement.name(), localOwner);
        context.bindLocalTupleProjection(letStatement.name(), tupleProjection);
        emitStoreLocalSlots(localSlot, valueSlots, letStatement.span(), context);
        return false;
    }

    private boolean lowerAssignStatement(
            final PbsAst.AssignStatement assignStatement,
            final PbsExecutableLoweringContext context) {
        final var target = assignStatement.target();
        if (target.expression() instanceof PbsAst.IndexExpr index) {
            lowerArrayWrite(index, assignStatement.value(), context);
            return false;
        }
        if (target == null || target.rootName() == null || target.rootName().isBlank()) {
            reportUnsupportedLowering(
                    "assignment target requires a local root name",
                    assignStatement.span(),
                    context);
            return false;
        }
        if (target.pathSegments() != null && !target.pathSegments().isEmpty()) {
            lowerFieldAssignment(assignStatement, context);
            return false;
        }
        final var targetLocalSlot = context.resolveLocalSlot(target.rootName());
        final var targetGlobalSlot =
                targetLocalSlot == null ? context.resolveGlobalSlot(target.rootName()) : null;
        if (targetLocalSlot == null && targetGlobalSlot == null) {
            reportUnsupportedLowering(
                    "assignment target is not a known local or global: " + target.rootName(),
                    assignStatement.span(),
                    context);
            return false;
        }
        if (assignStatement.operator() == PbsAst.AssignOperator.ASSIGN) {
            final var localOwner =
                    callsiteEmitter.resolveExpressionOwnerForLowering(
                            assignStatement.value(), context);
            final var tupleProjection = tupleProjectionOf(assignStatement.value(), context);
            final var valueSlots =
                    Math.max(1, materializedValueSlots(assignStatement.value(), context));
            lowerExpected(
                    assignStatement.value(),
                    context.localTypes.getOrDefault(
                            target.rootName(), context.types().values.get(target.rootName())),
                    context);
            if (targetLocalSlot != null) {
                context.bindLocalOwner(
                        target.rootName(),
                        localOwner.isBlank()
                                ? resolveBuiltinOwnerCanonical(
                                        context.localTypes.get(target.rootName()),
                                        context.metadataIndex())
                                : localOwner);
                context.bindLocalTupleProjection(target.rootName(), tupleProjection);
                emitStoreLocalSlots(targetLocalSlot, valueSlots, assignStatement.span(), context);
            } else {
                var type = context.types().values.get(target.rootName());
                if (context.types().slots(type) > 1)
                    wrapOptional(type, assignStatement.span(), context);
                emitSetGlobal(targetGlobalSlot, assignStatement.span(), context);
            }
            return false;
        }
        if (targetLocalSlot != null) {
            emitGetLocal(targetLocalSlot, assignStatement.span(), context);
        } else {
            emitGetGlobal(targetGlobalSlot, assignStatement.span(), context);
        }
        lowerExpected(
                assignStatement.value(),
                context.localTypes.getOrDefault(
                        target.rootName(), context.types().values.get(target.rootName())),
                context);
        emitBinaryOperatorInstruction(
                compoundAssignBinaryOperator(assignStatement.operator()),
                assignStatement.span(),
                context);
        if (targetLocalSlot != null) {
            context.bindLocalOwner(target.rootName(), "");
            emitSetLocal(targetLocalSlot, assignStatement.span(), context);
        } else {
            emitSetGlobal(targetGlobalSlot, assignStatement.span(), context);
        }
        return false;
    }

    private String resolveBuiltinOwnerCanonical(
            final PbsAst.TypeRef typeRef, final PbsExecutableMetadataIndex metadataIndex) {
        final var unwrapped = unwrapGroup(typeRef);
        if (unwrapped == null || unwrapped.kind() != PbsAst.TypeRefKind.SIMPLE) {
            return "";
        }
        return metadataIndex.builtinCanonicalBySourceType().getOrDefault(unwrapped.name(), "");
    }

    private PbsAst.TypeRef unwrapGroup(final PbsAst.TypeRef typeRef) {
        if (typeRef == null) {
            return null;
        }
        if (typeRef.kind() != PbsAst.TypeRefKind.GROUP) {
            return typeRef;
        }
        return unwrapGroup(typeRef.inner());
    }

    private boolean lowerReturnStatement(
            final PbsAst.ReturnStatement returnStatement,
            final PbsExecutableLoweringContext context) {
        if (returnStatement.value() != null) {
            lowerExpected(returnStatement.value(), context.returnType, context);
        }
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                null,
                                returnStatement.span()));
        return true;
    }

    private boolean lowerIfStatement(
            final PbsAst.IfStatement ifStatement, final PbsExecutableLoweringContext context) {
        if (ifStatement.bindingName() != null) return lowerIfLet(ifStatement, context);
        lowerExpression(ifStatement.condition(), context);
        final var elseLabel = context.nextLabel("if_else");
        final var endLabel = context.nextLabel("if_end");
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                elseLabel,
                ifStatement.span(),
                context);
        final var thenTerminated = lowerBlock(ifStatement.thenBlock(), context);
        if (!thenTerminated) {
            emitJump(
                    IRBackendExecutableFunction.InstructionKind.JMP,
                    endLabel,
                    ifStatement.span(),
                    context);
        }
        emitLabel(elseLabel, ifStatement.span(), context);
        final var elseTerminated = lowerElseBranch(ifStatement, context);
        if (!thenTerminated || !elseTerminated) {
            emitLabel(endLabel, ifStatement.span(), context);
        }
        return hasElseBranch(ifStatement) && thenTerminated && elseTerminated;
    }

    private boolean lowerElseBranch(
            final PbsAst.IfStatement ifStatement, final PbsExecutableLoweringContext context) {
        if (ifStatement.elseIf() != null) {
            return lowerStatement(ifStatement.elseIf(), context);
        }
        if (ifStatement.elseBlock() != null) {
            return lowerBlock(ifStatement.elseBlock(), context);
        }
        return false;
    }

    private boolean hasElseBranch(final PbsAst.IfStatement ifStatement) {
        return ifStatement.elseIf() != null || ifStatement.elseBlock() != null;
    }

    private boolean lowerForStatement(
            final PbsAst.ForStatement forStatement, final PbsExecutableLoweringContext context) {
        final var outerScope = context.snapshotScope();
        context.localSlotByNameId()
                .remove(context.nameTable().register(forStatement.iteratorName()));
        final var iteratorSlot = context.declareLocalSlot(forStatement.iteratorName());
        context.debugLocals.add(
                ImmutableJson.fields(
                        "name",
                        forStatement.iteratorName(),
                        "slot",
                        iteratorSlot,
                        "width",
                        1,
                        "type",
                        context.types().canonical(forStatement.iteratorType()),
                        "start",
                        forStatement.body().span().getStart(),
                        "end",
                        forStatement.body().span().getEnd()));
        context.localTypes.put(forStatement.iteratorName(), forStatement.iteratorType());
        lowerExpression(forStatement.fromExpression(), context);
        emitSetLocal(iteratorSlot, forStatement.span(), context);
        final var loopStart = context.nextLabel("for_start");
        final var loopExit = context.nextLabel("for_exit");
        final var loopContinue = context.nextLabel("for_continue");
        emitLabel(loopStart, forStatement.span(), context);
        emitGetLocal(iteratorSlot, forStatement.span(), context);
        lowerExpression(forStatement.untilExpression(), context);
        emitBinaryOperatorInstruction("<", forStatement.span(), context);
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                loopExit,
                forStatement.span(),
                context);
        context.pushLoop(loopContinue, loopExit);
        lowerBlock(forStatement.body(), context);
        context.popLoop();
        emitLabel(loopContinue, forStatement.span(), context);
        emitGetLocal(iteratorSlot, forStatement.span(), context);
        if (forStatement.stepExpression() != null) {
            lowerExpression(forStatement.stepExpression(), context);
        } else {
            emitPushI32(1, forStatement.span(), context);
        }
        emitBinaryOperatorInstruction("+", forStatement.span(), context);
        emitSetLocal(iteratorSlot, forStatement.span(), context);
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP,
                loopStart,
                forStatement.span(),
                context);
        emitLabel(loopExit, forStatement.span(), context);
        context.restoreScope(outerScope);
        return false;
    }

    private boolean lowerWhileStatement(
            final PbsAst.WhileStatement whileStatement,
            final PbsExecutableLoweringContext context) {
        final var loopStart = context.nextLabel("while_start");
        final var loopExit = context.nextLabel("while_exit");
        emitLabel(loopStart, whileStatement.span(), context);
        lowerExpression(whileStatement.condition(), context);
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                loopExit,
                whileStatement.span(),
                context);
        context.pushLoop(loopStart, loopExit);
        lowerBlock(whileStatement.body(), context);
        context.popLoop();
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP,
                loopStart,
                whileStatement.span(),
                context);
        emitLabel(loopExit, whileStatement.span(), context);
        return false;
    }

    private boolean lowerBreakStatement(
            final PbsAst.BreakStatement breakStatement,
            final PbsExecutableLoweringContext context) {
        if (context.loopTargets().isEmpty()) {
            reportUnsupportedLowering(
                    "break statement outside loop", breakStatement.span(), context);
            return true;
        }
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP,
                context.loopTargets().peek().breakLabel(),
                breakStatement.span(),
                context);
        return true;
    }

    private boolean lowerContinueStatement(
            final PbsAst.ContinueStatement continueStatement,
            final PbsExecutableLoweringContext context) {
        if (context.loopTargets().isEmpty()) {
            reportUnsupportedLowering(
                    "continue statement outside loop", continueStatement.span(), context);
            return true;
        }
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP,
                context.loopTargets().peek().continueLabel(),
                continueStatement.span(),
                context);
        return true;
    }

    private void lowerExpression(
            final PbsAst.Expression expression, final PbsExecutableLoweringContext context) {
        if (expression == null) {
            return;
        }
        switch (expression) {
            case PbsAst.LambdaExpr lambda -> lowerLambda(lambda, context);
            case PbsAst.ArrayLiteralExpr literal -> lowerArrayLiteral(literal, context);
            case PbsAst.IndexExpr index -> lowerArrayRead(index, context);
            case PbsAst.CallExpr callExpr -> lowerCallExpression(callExpr, context);
            case PbsAst.ApplyExpr applyExpr -> lowerApply(applyExpr, context);
            case PbsAst.BinaryExpr binaryExpr -> {
                // Comparison result context belongs to the comparison, not its operands.
                boolean comparison =
                        Set.of("==", "!=", "<", "<=", ">", ">=").contains(binaryExpr.operator());
                if (comparison) {
                    var previous = context.expectedType;
                    PbsAst.TypeRef leftType, rightType;
                    context.expectedType = null;
                    try {
                        leftType = expressionType(binaryExpr.left(), context);
                        rightType = expressionType(binaryExpr.right(), context);
                    } finally {
                        context.expectedType = previous;
                    }
                    lowerExpected(
                            binaryExpr.left(), leftType != null ? leftType : rightType, context);
                    lowerExpected(
                            binaryExpr.right(), rightType != null ? rightType : leftType, context);
                } else {
                    lowerExpression(binaryExpr.left(), context);
                    lowerExpression(binaryExpr.right(), context);
                }
                emitBinaryOperatorInstruction(binaryExpr.operator(), binaryExpr.span(), context);
            }
            case PbsAst.UnaryExpr unaryExpr -> {
                lowerExpression(unaryExpr.expression(), context);
                emitUnaryOperatorInstruction(unaryExpr.operator(), unaryExpr.span(), context);
            }
            case PbsAst.ElseExpr elseExpr -> lowerOptionalFallback(elseExpr, context);
            case PbsAst.IfExpr ifExpr -> lowerIfExpression(ifExpr, context);
            case PbsAst.SwitchExpr switchExpr -> lowerSwitch(switchExpr, context);
            case PbsAst.HandleExpr handleExpr -> lowerHandle(handleExpr, context);
            case PbsAst.AsExpr asExpr -> lowerConversion(asExpr, context);
            case PbsAst.MemberExpr memberExpr -> lowerMemberExpression(memberExpr, context);
            case PbsAst.PropagateExpr propagateExpr -> lowerPropagate(propagateExpr, context);
            case PbsAst.GroupExpr groupExpr -> lowerExpression(groupExpr.expression(), context);
            case PbsAst.NewExpr newExpr -> {
                if (newExpr.typeName().equals("array")) {
                    lowerArrayIndex(newExpr.arguments().getFirst(), context);
                    registry(
                            ARRAY_NEW,
                            context.types().arrayStorage(),
                            0,
                            1,
                            1,
                            newExpr.span(),
                            context);
                    break;
                }
                if (context.types().struct(context.types().sourceType(newExpr.typeName()))
                        != null) {
                    lowerStructNew(newExpr, context);
                    break;
                }
                var fields =
                        context.types()
                                .builtinFields(context.types().sourceType(newExpr.typeName()));
                for (int i = 0; i < newExpr.arguments().size(); i++)
                    lowerExpected(
                            newExpr.arguments().get(i),
                            fields != null && i < fields.size() ? fields.get(i).typeRef() : null,
                            context);
            }

            case PbsAst.SomeExpr someExpr -> {
                var optional = PbsRuntimeTypes.unwrap(context.expectedType);
                var payload =
                        optional != null && optional.kind() == PbsAst.TypeRefKind.OPTIONAL
                                ? optional.inner()
                                : expressionType(someExpr.value(), context);
                lowerExpected(someExpr.value(), payload, context);
                wrapOptional(payload, someExpr.span(), context);
            }
            case PbsAst.OkExpr okExpr -> {
                lowerExpected(okExpr.value(), context.returnType, context);
                int payload =
                        save(context.types().slots(context.returnType), okExpr.span(), context);
                emitPushI32(0, okExpr.span(), context);
                emitLoadLocalSlots(
                        payload, context.types().slots(context.returnType), okExpr.span(), context);
            }
            case PbsAst.TupleExpr tupleExpr -> {
                var expected = context.expectedType;
                for (int index = 0; index < tupleExpr.items().size(); index++) {
                    var item = tupleExpr.items().get(index);
                    var fieldType =
                            expected != null
                                            && expected.kind() == PbsAst.TypeRefKind.NAMED_TUPLE
                                            && index < expected.fields().size()
                                    ? expected.fields().get(index).typeRef()
                                    : null;
                    lowerExpected(item.expression(), fieldType, context);
                }
            }
            case PbsAst.BlockExpr blockExpr -> lowerBlock(blockExpr.block(), context);
            case PbsAst.IdentifierExpr identifierExpr ->
                    lowerIdentifierExpression(identifierExpr, context);
            case PbsAst.IntLiteralExpr intLiteralExpr -> lowerIntLiteral(intLiteralExpr, context);
            case PbsAst.FloatLiteralExpr literal ->
                    emitLiteral(
                            IRBackendExecutableFunction.InstructionKind.PUSH_F64,
                            Double.toString(literal.value()),
                            literal.span(),
                            context);
            case PbsAst.BoundedLiteralExpr literal ->
                    emitPushI32(literal.value(), literal.span(), context);
            case PbsAst.StringLiteralExpr stringLiteralExpr ->
                    emitPushConst(stringLiteralExpr.value(), stringLiteralExpr.span(), context);
            case PbsAst.BoolLiteralExpr boolLiteralExpr ->
                    emitPushBool(boolLiteralExpr.value(), boolLiteralExpr.span(), context);
            case PbsAst.ThisExpr value -> {
                if (context.resolveLocalSlot("this") != null)
                    emitGetLocal(context.resolveLocalSlot("this"), value.span(), context);
                else lowerServiceValue(context.serviceOwner, value.span(), context);
            }
            case PbsAst.NoneExpr value ->
                    emitDefault(
                            context.types().registryType(context.expectedType),
                            1,
                            value.span(),
                            context);
            case PbsAst.ErrExpr error -> emitResultError(error.errorPath(), error.span(), context);
            case PbsAst.UnitExpr ignored -> {}
        }
    }

    private boolean isDirectFunction(PbsAst.Expression callee, PbsExecutableLoweringContext c) {
        if (callee instanceof PbsAst.GroupExpr group)
            return isDirectFunction(group.expression(), c);
        return callee instanceof PbsAst.IdentifierExpr id
                && !c.localTypes.containsKey(id.name())
                && !c.types().values.containsKey(id.name())
                && c.types().functions.containsKey(id.name());
    }

    private void makeClosure(
            IRRegistry.TypeRef type,
            CallableId target,
            int captures,
            Span span,
            PbsExecutableLoweringContext c) {
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.REGISTRY,
                                null,
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                captures,
                                1,
                                span,
                                new IRRegistryInstruction(MAKE_CLOSURE, type, null, target, 0)));
    }

    private void lowerLambda(PbsAst.LambdaExpr lambda, PbsExecutableLoweringContext c) {
        var captures = new ArrayList<PbsAst.NamedTypeField>();
        int slots = 0;
        for (var capture : lambda.captures()) {
            var type = c.localTypes.get(capture.name());
            if (type == null)
                throw new IllegalStateException("Unresolved capture: " + capture.name());
            captures.add(new PbsAst.NamedTypeField(capture.name(), type, capture.span()));
            lowerExpected(capture, type, c);
            slots += c.types().slots(type);
        }
        // Instantiated and composed bodies can share a source span but capture different concrete
        // types.
        var name = "$lambda." + c.closureNamespace + "." + lambda.span().getStart();
        var function =
                new PbsAst.FunctionDecl(
                        name,
                        lambda.parameters(),
                        lambda.returnType().kind() == PbsAst.TypeRefKind.UNIT
                                ? PbsAst.ReturnKind.EXPLICIT_UNIT
                                : PbsAst.ReturnKind.PLAIN,
                        lambda.returnType(),
                        null,
                        ReadOnlyList.empty(),
                        PbsAst.LifecycleMarker.NONE,
                        lambda.body(),
                        lambda.span());
        var callable = new PbsLowerableCallable(name, function);
        var registry = c.callableRegistry();
        var id = registry.callableIdByDeclaration().get(callable);
        if (id == null) {
            id = new CallableId(registry.callableSignatureByCallableId().size());
            registry.callableIdByDeclaration().put(callable, id);
            var module =
                    registry.callableSignatures().isEmpty()
                            ? ModuleId.none()
                            : registry.callableSignatures().getFirst().moduleId();
            registry.callableSignatureByCallableId()
                    .put(
                            id,
                            new CallableSignatureRef(
                                    module,
                                    name,
                                    lambda.parameters().size(),
                                    new PbsCallableShapeSurfaceService()
                                            .callableShapeSurfaceOf(function)));
            c.types().capturesByFunction.put(name, List.copyOf(captures));
            c.types()
                    .closureBodies
                    .add(new PbsRuntimeTypes.ClosureBody(function, List.copyOf(captures)));
        }
        makeClosure(c.types().registryType(lambda.functionType()), id, slots, lambda.span(), c);
    }

    private void lowerCallExpression(
            final PbsAst.CallExpr callExpr, final PbsExecutableLoweringContext context) {
        var functionType =
                isDirectFunction(callExpr.callee(), context)
                        ? null
                        : PbsRuntimeTypes.unwrap(expressionType(callExpr.callee(), context));
        if (functionType != null && functionType.kind() == PbsAst.TypeRefKind.FN) {
            lowerExpected(callExpr.callee(), functionType, context);
            int closureSlot = save(1, callExpr.callee().span(), context);
            int argumentSlots = 0;
            for (int i = 0; i < callExpr.arguments().size(); i++) {
                var type = functionType.fields().get(i).typeRef();
                lowerExpected(callExpr.arguments().get(i), type, context);
                argumentSlots += context.types().slots(type);
            }
            emitGetLocal(closureSlot, callExpr.span(), context);
            registry(
                    CALL_CLOSURE,
                    context.types().registryType(functionType),
                    0,
                    argumentSlots + 1,
                    context.types().slots(functionType.inner()),
                    callExpr.span(),
                    context);
            return;
        }
        if (lowerStructuredCall(callExpr, context)) return;
        final var failedStructuredCallFacts = context.lastCallFacts;
        if (callExpr.callee() instanceof PbsAst.MemberExpr member) {
            var receiverType = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), context));
            if (receiverType != null
                    && receiverType.kind() == PbsAst.TypeRefKind.OPTIONAL
                    && (member.memberName().equals("hasSome")
                            || member.memberName().equals("hasNone"))) {
                lowerExpected(member.receiver(), receiverType, context);
                int slot = save(1, callExpr.span(), context);
                optionalPresence(slot, receiverType, callExpr.span(), context);
                if (member.memberName().equals("hasNone")) {
                    emitPushBool(false, callExpr.span(), context);
                    emitBinaryOperatorInstruction("==", callExpr.span(), context);
                }
                return;
            }
            if (receiverType != null
                    && receiverType.kind() == PbsAst.TypeRefKind.ARRAY
                    && member.memberName().equals("clear")) {
                lowerExpression(member.receiver(), context);
                lowerArrayIndex(callExpr.arguments().getFirst(), context);
                emitDefault(context.types().dynamic(), 2, callExpr.span(), context);
                registry(
                        ARRAY_SET,
                        context.types().arrayStorage(),
                        0,
                        4,
                        0,
                        callExpr.span(),
                        context);
                return;
            }
        }
        lowerCallsiteReceiver(callExpr.callee(), context);
        lowerCallArguments(callExpr, context);
        context.lastCallFacts = failedStructuredCallFacts;
        callsiteEmitter.emitCallsite(callExpr, context);
    }

    private void lowerCallArguments(
            final PbsAst.CallExpr callExpr, final PbsExecutableLoweringContext context) {
        final var hostBinding = callsiteEmitter.resolveUniqueHostBinding(callExpr, context);
        if (hostBinding == null || hostBinding.assetLoweringParam() == null) {
            final var signature =
                    context.types()
                            .signatures
                            .get(
                                    PbsRuntimeTypes.path(callExpr.callee())
                                            + "#"
                                            + callExpr.arguments().size());
            for (int i = 0; i < callExpr.arguments().size(); i++) {
                lowerExpected(
                        callExpr.arguments().get(i),
                        signature != null && i < signature.parameters().size()
                                ? signature.parameters().get(i).typeRef()
                                : null,
                        context);
            }
            return;
        }
        for (int i = 0; i < callExpr.arguments().size(); i++) {
            final var argument = callExpr.arguments().get(i);
            if (i == hostBinding.assetLoweringParam()) {
                lowerAssetFacingArgument(argument, hostBinding, context);
                continue;
            }
            lowerExpression(argument, context);
        }
    }

    private void lowerExpressionList(
            final ReadOnlyList<PbsAst.Expression> expressions,
            final PbsExecutableLoweringContext context) {
        for (final var expression : expressions) {
            lowerExpression(expression, context);
        }
    }

    private void discardIgnoredValueSlots(
            final PbsAst.Expression expression, final PbsExecutableLoweringContext context) {
        final var slots = materializedValueSlots(expression, context);
        for (int i = 0; i < slots; i++) {
            context.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.POP,
                                    "",
                                    null,
                                    null,
                                    null,
                                    expression == null ? Span.none() : expression.span()));
        }
    }

    private void lowerMemberExpression(
            final PbsAst.MemberExpr memberExpr, final PbsExecutableLoweringContext context) {
        var memberValue = context.resolveIntegerMember(flattenAssetReference(memberExpr));
        if (memberValue != null) {
            emitPushI32(memberValue, memberExpr.span(), context);
            return;
        }
        var receiverType = PbsRuntimeTypes.unwrap(expressionType(memberExpr.receiver(), context));
        var rom = context.types().romModels.resolve(receiverType);
        if (rom != null) {
            int index = 0;
            for (var field : rom.fields()) {
                if (field.name().equals(memberExpr.memberName())) {
                    lowerExpression(memberExpr.receiver(), context);
                    var read =
                            switch (field.typeRef().surface()) {
                                case "str" ->
                                        IRBackendExecutableFunction.InstructionKind.ROM_READ_STR;
                                case "rom_array<int>" ->
                                        IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_I32;
                                case "rom_map<str, int>" ->
                                        IRBackendExecutableFunction.InstructionKind.ROM_MAP_STR_I32;
                                case "int" ->
                                        IRBackendExecutableFunction.InstructionKind.ROM_READ_I32;
                                default ->
                                        switch (field.typeRef().kind()) {
                                            case ROM_ARRAY ->
                                                    IRBackendExecutableFunction.InstructionKind
                                                            .ROM_ARRAY_REF;
                                            case ROM_TABLE, ROM_MAP ->
                                                    IRBackendExecutableFunction.InstructionKind
                                                            .ROM_MAP_STR_REF;
                                            default ->
                                                    IRBackendExecutableFunction.InstructionKind
                                                            .ROM_READ_REF;
                                        };
                            };
                    emitImmediate(read, rom.fieldOffset(index), memberExpr.span(), context);
                    return;
                }
                index++;
            }
        }
        var service = receiverType == null ? null : context.types().service(receiverType);
        if (service != null) {
            var key = service.name() + "." + memberExpr.memberName();
            if (context.types().constants.containsKey(key)) {
                boolean staticOwner =
                        memberExpr.receiver() instanceof PbsAst.IdentifierExpr name
                                && !context.localTypes.containsKey(name.name())
                                && context.types().services.containsKey(name.name());
                if (!staticOwner && !(memberExpr.receiver() instanceof PbsAst.ThisExpr)) {
                    lowerExpected(memberExpr.receiver(), receiverType, context);
                    context.instructions()
                            .add(
                                    new IRBackendExecutableFunction.Instruction(
                                            IRBackendExecutableFunction.InstructionKind.POP,
                                            "",
                                            null,
                                            null,
                                            memberExpr.span()));
                }
                lowerConstant(key, memberExpr.span(), context);
                return;
            }
        }
        if (receiverType != null
                && receiverType.kind() == PbsAst.TypeRefKind.ROM_ARRAY
                && memberExpr.memberName().equals("length")) {
            lowerExpression(memberExpr.receiver(), context);
            context.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_LEN,
                                    "",
                                    null,
                                    null,
                                    memberExpr.span()));
            return;
        }
        if (receiverType != null
                && receiverType.kind() == PbsAst.TypeRefKind.ARRAY
                && memberExpr.memberName().equals("length")) {
            lowerExpected(memberExpr.receiver(), receiverType, context);
            registry(
                    ARRAY_LEN, context.types().arrayStorage(), 0, 1, 1, memberExpr.span(), context);
            return;
        }
        if (receiverType != null && receiverType.kind() == PbsAst.TypeRefKind.NAMED_TUPLE) {
            lowerExpected(memberExpr.receiver(), receiverType, context);
            int slot = save(context.types().slots(receiverType), memberExpr.span(), context);
            int offset = 0;
            for (var field : receiverType.fields()) {
                int width = context.types().slots(field.typeRef());
                if (field.label().equals(memberExpr.memberName())) {
                    emitLoadLocalSlots(slot + offset, width, memberExpr.span(), context);
                    return;
                }
                offset += width;
            }
        }
        var nativeFields =
                receiverType == null ? null : context.types().builtinFields(receiverType);
        if (nativeFields != null) {
            lowerExpected(memberExpr.receiver(), receiverType, context);
            int slot = save(context.types().slots(receiverType), memberExpr.span(), context),
                    offset = 0;
            for (var field : nativeFields) {
                int width = context.types().slots(field.typeRef());
                if (field.name().equals(memberExpr.memberName())) {
                    emitLoadLocalSlots(slot + offset, width, memberExpr.span(), context);
                    return;
                }
                offset += width;
            }
            reportUnsupportedLowering("Unknown native field", memberExpr.span(), context);
            return;
        }
        var struct = receiverType == null ? null : context.types().struct(receiverType);
        if (struct != null) {
            for (int i = 0; i < struct.fields().size(); i++)
                if (struct.fields().get(i).name().equals(memberExpr.memberName())) {
                    lowerExpected(memberExpr.receiver(), receiverType, context);
                    registry(
                            STRUCT_GET,
                            context.types().registryType(receiverType),
                            i,
                            1,
                            storageWidth(struct.fields().get(i).typeRef(), context),
                            memberExpr.span(),
                            context);
                    unpackStorage(struct.fields().get(i).typeRef(), memberExpr.span(), context);
                    return;
                }
        }

        if (memberExpr.receiver() instanceof PbsAst.IdentifierExpr owner) {
            final var enumValue = context.types().enumValue(owner.name(), memberExpr.memberName());
            if (enumValue != null) {
                emitPushI32(enumValue, memberExpr.span(), context);
                return;
            }
        }
        final var assetReference = flattenAssetReference(memberExpr);
        if (assetReference != null) {
            final var assetId = context.resolveAssetId(assetReference);
            if (assetId == null) {
                reportUnsupportedLowering(
                        "asset reference does not resolve in backend-owned surface: "
                                + assetReference,
                        memberExpr.span(),
                        context);
                return;
            }
            var asset = context.addressableByAddress().get(assetReference);
            if (asset.romModel() != null) {
                emitImmediate(
                        IRBackendExecutableFunction.InstructionKind.ROM_ASSET,
                        assetId,
                        memberExpr.span(),
                        context);
            } else {
                emitPushI32(assetId, memberExpr.span(), context);
            }
            return;
        }
        if (memberExpr.receiver() instanceof PbsAst.IdentifierExpr identifierExpr) {
            final var tupleProjection = context.resolveLocalTupleProjection(identifierExpr.name());
            final var localSlot = context.resolveLocalSlot(identifierExpr.name());
            var type = context.localTypes.get(identifierExpr.name());
            var fields = type == null ? null : context.types().builtinFields(type);
            if (fields != null && localSlot != null) {
                int offset = 0;
                for (var field : fields) {
                    if (field.name().equals(memberExpr.memberName())) {
                        emitLoadLocalSlots(
                                localSlot + offset,
                                context.types().slots(field.typeRef()),
                                memberExpr.span(),
                                context);
                        return;
                    }
                    offset += context.types().slots(field.typeRef());
                }
            }
            if (tupleProjection != null && localSlot != null) {
                final var fieldProjection =
                        tupleProjection.fieldsByLabel().get(memberExpr.memberName());
                if (fieldProjection != null) {
                    emitLoadLocalSlots(
                            localSlot + fieldProjection.slotOffset(),
                            fieldProjection.slotCount(),
                            memberExpr.span(),
                            context);
                    return;
                }
            }
        }
        lowerExpected(memberExpr.receiver(), receiverType, context);
    }

    private void lowerAssetFacingArgument(
            final PbsAst.Expression expression,
            final HostMethodBinding hostBinding,
            final PbsExecutableLoweringContext context) {
        final var assetReference = flattenAssetReference(expression);
        if (assetReference == null) {
            lowerExpression(expression, context);
            return;
        }
        final var assetId = context.resolveAssetId(assetReference);
        if (assetId == null) {
            reportUnsupportedLowering(
                    "asset-facing host parameter does not resolve in backend-owned surface: "
                            + assetReference,
                    expression.span(),
                    context);
            return;
        }
        emitPushI32(assetId, expression.span(), context);
    }

    private void lowerIfExpression(
            final PbsAst.IfExpr ifExpr, final PbsExecutableLoweringContext context) {
        lowerExpression(ifExpr.condition(), context);
        final var elseLabel = context.nextLabel("ifexpr_else");
        final var endLabel = context.nextLabel("ifexpr_end");
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                elseLabel,
                ifExpr.span(),
                context);
        final var thenTerminated = lowerBlock(ifExpr.thenBlock(), context);
        if (!thenTerminated) {
            emitJump(
                    IRBackendExecutableFunction.InstructionKind.JMP,
                    endLabel,
                    ifExpr.span(),
                    context);
        }
        emitLabel(elseLabel, ifExpr.span(), context);
        lowerExpression(ifExpr.elseExpression(), context);
        if (!thenTerminated) {
            emitLabel(endLabel, ifExpr.span(), context);
        }
    }

    private void lowerUnsupportedExpression(
            final PbsAst.Expression nestedExpression,
            final String message,
            final Span span,
            final PbsExecutableLoweringContext context) {
        lowerExpression(nestedExpression, context);
        reportUnsupportedLowering(message, span, context);
    }

    private void lowerIdentifierExpression(
            final PbsAst.IdentifierExpr identifierExpr,
            final PbsExecutableLoweringContext context) {
        if (!context.localTypes.containsKey(identifierExpr.name())
                && !context.types().values.containsKey(identifierExpr.name())) {
            var type = PbsRuntimeTypes.unwrap(expressionType(identifierExpr, context));
            if (type != null && type.kind() == PbsAst.TypeRefKind.FN) {
                var id =
                        context.exactLocalCallable(
                                identifierExpr.name(),
                                type.fields().stream().map(PbsAst.NamedTypeField::typeRef).toList(),
                                type.inner());
                if (id == null) {
                    reportUnsupportedLowering(
                            "Unresolved function reference: " + identifierExpr.name(),
                            identifierExpr.span(),
                            context);
                    return;
                }
                makeClosure(
                        context.types().registryType(type), id, 0, identifierExpr.span(), context);
                return;
            }
        }
        if (context.types().services.containsKey(identifierExpr.name())) {
            lowerServiceValue(identifierExpr.name(), identifierExpr.span(), context);
            return;
        }
        if ("assets".equals(identifierExpr.name())) {
            return;
        }
        final var slot =
                context.localSlotByNameId()
                        .get(context.nameTable().register(identifierExpr.name()));
        if (slot != null) {
            final var tupleProjection = context.resolveLocalTupleProjection(identifierExpr.name());
            if (tupleProjection != null) {
                emitLoadLocalSlots(
                        slot, tupleProjection.slotCount(), identifierExpr.span(), context);
            } else {
                emitLoadLocalSlots(
                        slot,
                        Math.max(
                                1,
                                context.types()
                                        .slots(context.localTypes.get(identifierExpr.name()))),
                        identifierExpr.span(),
                        context);
            }
            return;
        }
        var memberKey = context.serviceOwner + "." + identifierExpr.name();
        if (context.types().constants.containsKey(memberKey)) {
            lowerConstant(memberKey, identifierExpr.span(), context);
            return;
        }
        final var globalSlot = context.resolveGlobalSlot(identifierExpr.name());
        if (globalSlot != null) {
            emitGetGlobal(globalSlot, identifierExpr.span(), context);
            var type = context.types().values.get(identifierExpr.name());
            if (context.types().slots(type) > 1) {
                int value = save(1, identifierExpr.span(), context);
                unwrapOptional(
                        value,
                        PbsAst.TypeRef.optional(type, identifierExpr.span()),
                        identifierExpr.span(),
                        context);
            }
            return;
        }
        final var constDecl = context.resolveConstDecl(identifierExpr.name());
        if (constDecl != null && constDecl.initializer() != null) {
            lowerConstExpression(constDecl.initializer(), context);
            return;
        }
        final var builtinConst =
                context.builtinConstByNameId()
                        .get(context.nameTable().register(identifierExpr.name()));
        if (builtinConst != null) {
            emitBuiltinConstFetch(builtinConst, identifierExpr.span(), context);
        }
    }

    private void lowerConstant(String key, Span span, PbsExecutableLoweringContext context) {
        var constant = context.types().constants.get(key);
        var previousOwner = context.serviceOwner;
        var previousExpected = context.expectedType;
        try {
            context.serviceOwner = key.contains(".") ? key.substring(0, key.lastIndexOf('.')) : "";
            context.expectedType = constant.explicitType();
            if (constant.initializer() != null)
                lowerConstExpression(constant.initializer(), context);
            else {
                var builtin = context.builtinConstByNameId().get(context.nameTable().register(key));
                if (builtin == null)
                    reportUnsupportedLowering("Missing builtin constant: " + key, span, context);
                else emitBuiltinConstFetch(builtin, span, context);
            }
        } finally {
            context.serviceOwner = previousOwner;
            context.expectedType = previousExpected;
        }
    }

    private void emitBuiltinConstFetch(
            final BuiltinConstSurface builtinConst,
            final Span span,
            final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.BUILTIN_CONST,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                builtinConst.canonicalTarget()
                                        + "."
                                        + builtinConst.canonicalName()
                                        + "@"
                                        + builtinConst.canonicalVersion(),
                                "",
                                null,
                                context.types()
                                        .slots(
                                                context.types()
                                                        .values
                                                        .get(builtinConst.sourceConstName())),
                                span));
    }

    private String flattenAssetReference(final PbsAst.Expression expression) {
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

    private int materializedValueSlots(
            final PbsAst.Expression expression, final PbsExecutableLoweringContext context) {
        if (expression == null) {
            return 0;
        }
        var resultSignature = resultSignature(expression, context);
        if (resultSignature != null)
            return context.types()
                    .returnSlots(resultSignature.returnKind(), resultSignature.returnType());
        var resolvedType = expressionType(expression, context);
        if (resolvedType != null) return context.types().slots(resolvedType);
        return switch (expression) {
            case PbsAst.ArrayLiteralExpr ignored -> 1;
            case PbsAst.IndexExpr ignored -> 1;
            case PbsAst.CallExpr callExpr -> callsiteEmitter.returnSlotsOf(callExpr, context);
            case PbsAst.ApplyExpr apply -> callsiteEmitter.returnSlotsOf(applyCall(apply), context);
            case PbsAst.BinaryExpr ignored -> 1;
            case PbsAst.UnaryExpr ignored -> 1;
            case PbsAst.ElseExpr elseExpr ->
                    Math.max(
                            materializedValueSlots(elseExpr.optionalExpression(), context),
                            materializedValueSlots(elseExpr.fallbackExpression(), context));
            case PbsAst.IfExpr ifExpr ->
                    Math.max(
                            blockValueSlots(ifExpr.thenBlock(), context),
                            materializedValueSlots(ifExpr.elseExpression(), context));
            case PbsAst.SwitchExpr sw ->
                    sw.arms().isEmpty()
                            ? 0
                            : blockValueSlots(sw.arms().getFirst().block(), context);
            case PbsAst.HandleExpr ignored -> 0;
            case PbsAst.AsExpr asExpr -> materializedValueSlots(asExpr.expression(), context);
            case PbsAst.MemberExpr memberExpr -> {
                final var assetReference = flattenAssetReference(memberExpr);
                if (assetReference != null
                        && (context.resolveAssetId(assetReference) != null
                                || context.resolveIntegerMember(assetReference) != null)) {
                    yield 1;
                }
                if (memberExpr.receiver() instanceof PbsAst.IdentifierExpr identifierExpr) {
                    var type = context.localTypes.get(identifierExpr.name());
                    var fields = type == null ? null : context.types().builtinFields(type);
                    if (fields != null)
                        for (var field : fields)
                            if (field.name().equals(memberExpr.memberName()))
                                yield context.types().slots(field.typeRef());
                    final var tupleProjection =
                            context.resolveLocalTupleProjection(identifierExpr.name());
                    if (tupleProjection != null) {
                        final var fieldProjection =
                                tupleProjection.fieldsByLabel().get(memberExpr.memberName());
                        if (fieldProjection != null) {
                            yield fieldProjection.slotCount();
                        }
                    }
                }
                if (memberExpr.receiver() instanceof PbsAst.IdentifierExpr owner
                        && context.types().enumValue(owner.name(), memberExpr.memberName()) != null)
                    yield 1;
                yield materializedValueSlots(memberExpr.receiver(), context);
            }
            case PbsAst.PropagateExpr propagateExpr ->
                    materializedValueSlots(propagateExpr.expression(), context);
            case PbsAst.GroupExpr groupExpr ->
                    materializedValueSlots(groupExpr.expression(), context);
            case PbsAst.NewExpr newExpr -> expressionListValueSlots(newExpr.arguments(), context);
            case PbsAst.LambdaExpr lambda -> 1;

            case PbsAst.SomeExpr someExpr -> materializedValueSlots(someExpr.value(), context);
            case PbsAst.OkExpr okExpr -> materializedValueSlots(okExpr.value(), context);
            case PbsAst.TupleExpr tupleExpr -> {
                var slots = 0;
                for (final var item : tupleExpr.items()) {
                    slots += materializedValueSlots(item.expression(), context);
                }
                yield slots;
            }
            case PbsAst.BlockExpr blockExpr -> blockValueSlots(blockExpr.block(), context);
            case PbsAst.IdentifierExpr identifierExpr ->
                    identifierValueSlots(identifierExpr, context);
            case PbsAst.IntLiteralExpr ignored -> 1;
            case PbsAst.StringLiteralExpr ignoredString -> 1;
            case PbsAst.BoolLiteralExpr ignoredBool -> 1;
            case PbsAst.FloatLiteralExpr ignoredFloat -> 1;
            case PbsAst.BoundedLiteralExpr ignoredBounded -> 1;
            case PbsAst.ThisExpr ignoredThis -> 0;
            case PbsAst.NoneExpr ignoredNone -> 0;
            case PbsAst.ErrExpr ignoredErr -> 0;
            case PbsAst.UnitExpr ignoredUnit -> 0;
        };
    }

    private int blockValueSlots(
            final PbsAst.Block block, final PbsExecutableLoweringContext context) {
        if (block == null || block.tailExpression() == null) {
            return 0;
        }
        return materializedValueSlots(block.tailExpression(), context);
    }

    private int expressionListValueSlots(
            final ReadOnlyList<PbsAst.Expression> expressions,
            final PbsExecutableLoweringContext context) {
        var slots = 0;
        for (final var expression : expressions) {
            slots += materializedValueSlots(expression, context);
        }
        return slots;
    }

    private boolean producesIdentifierValue(
            final PbsAst.IdentifierExpr identifierExpr,
            final PbsExecutableLoweringContext context) {
        var valueType = PbsRuntimeTypes.unwrap(expressionType(identifierExpr, context));
        if (valueType != null && valueType.kind() == PbsAst.TypeRefKind.FN) return true;
        if (context.types().services.containsKey(identifierExpr.name())) {
            return true;
        }
        if ("assets".equals(identifierExpr.name())) {
            return false;
        }
        return context.resolveLocalSlot(identifierExpr.name()) != null
                || context.resolveGlobalSlot(identifierExpr.name()) != null
                || context.resolveConstDecl(identifierExpr.name()) != null
                || context.types()
                        .constants
                        .containsKey(context.serviceOwner + "." + identifierExpr.name());
    }

    private int identifierValueSlots(
            final PbsAst.IdentifierExpr identifierExpr,
            final PbsExecutableLoweringContext context) {
        var constant =
                context.builtinConstByNameId()
                        .get(context.nameTable().register(identifierExpr.name()));
        if (constant != null)
            return context.types().slots(context.types().values.get(identifierExpr.name()));
        if (!producesIdentifierValue(identifierExpr, context)) return 0;
        final var tupleProjection = context.resolveLocalTupleProjection(identifierExpr.name());
        return tupleProjection == null
                ? Math.max(1, context.types().slots(expressionType(identifierExpr, context)))
                : tupleProjection.slotCount();
    }

    private PbsTupleProjection tupleProjectionOf(
            final PbsAst.Expression expression, final PbsExecutableLoweringContext context) {
        if (expression instanceof PbsAst.CallExpr callExpr) {
            final var callableId = callsiteEmitter.resolveUniqueCallableId(callExpr, context);
            if (callableId != null) {
                return context.tupleProjectionByCallableId().get(callableId);
            }
        }
        if (expression instanceof PbsAst.IdentifierExpr identifierExpr) {
            return context.resolveLocalTupleProjection(identifierExpr.name());
        }
        return null;
    }

    private void lowerConstExpression(
            final PbsAst.Expression expression, final PbsExecutableLoweringContext context) {
        if (expression == null) {
            return;
        }
        switch (expression) {
            case PbsAst.IntLiteralExpr intLiteralExpr -> lowerIntLiteral(intLiteralExpr, context);
            case PbsAst.BoundedLiteralExpr boundedLiteralExpr ->
                    lowerIntLiteral(
                            new PbsAst.IntLiteralExpr(
                                    boundedLiteralExpr.value(), boundedLiteralExpr.span()),
                            context);
            case PbsAst.StringLiteralExpr stringLiteralExpr ->
                    emitPushConst(stringLiteralExpr.value(), stringLiteralExpr.span(), context);
            case PbsAst.BoolLiteralExpr boolLiteralExpr ->
                    emitPushBool(boolLiteralExpr.value(), boolLiteralExpr.span(), context);
            case PbsAst.FloatLiteralExpr literal -> lowerExpression(literal, context);
            case PbsAst.MemberExpr member -> lowerMemberExpression(member, context);
            case PbsAst.GroupExpr groupExpr ->
                    lowerConstExpression(groupExpr.expression(), context);
            case PbsAst.UnaryExpr unaryExpr -> {
                lowerConstExpression(unaryExpr.expression(), context);
                emitUnaryOperatorInstruction(unaryExpr.operator(), unaryExpr.span(), context);
            }
            case PbsAst.BinaryExpr binaryExpr -> {
                lowerConstExpression(binaryExpr.left(), context);
                lowerConstExpression(binaryExpr.right(), context);
                emitBinaryOperatorInstruction(binaryExpr.operator(), binaryExpr.span(), context);
            }
            case PbsAst.IdentifierExpr identifierExpr -> {
                var key = context.serviceOwner + "." + identifierExpr.name();
                if (!context.types().constants.containsKey(key)) key = identifierExpr.name();
                if (context.types().constants.containsKey(key)) {
                    lowerConstant(key, identifierExpr.span(), context);
                } else {
                    reportUnsupportedLowering(
                            "const identifier is not lowerable: " + identifierExpr.name(),
                            identifierExpr.span(),
                            context);
                }
            }
            default ->
                    reportUnsupportedLowering(
                            "const expression is not lowerable in executable lowering v1",
                            expression.span(),
                            context);
        }
    }

    private void lowerIntLiteral(
            final PbsAst.IntLiteralExpr intLiteralExpr,
            final PbsExecutableLoweringContext context) {
        if (context.expectedType != null
                && "long".equals(context.types().canonical(context.expectedType))) {
            emitLiteral(
                    IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                    Long.toString(intLiteralExpr.value()),
                    intLiteralExpr.span(),
                    context);
            return;
        }
        if (intLiteralExpr.value() < Integer.MIN_VALUE
                || intLiteralExpr.value() > Integer.MAX_VALUE) {
            reportUnsupportedLowering(
                    "int literal exceeds i32 lowering range: " + intLiteralExpr.value(),
                    intLiteralExpr.span(),
                    context);
            return;
        }
        emitPushI32((int) intLiteralExpr.value(), intLiteralExpr.span(), context);
    }

    private PbsAst.CallExpr applyCall(PbsAst.ApplyExpr apply) {
        var argument = apply.argument();
        while (argument instanceof PbsAst.GroupExpr group) argument = group.expression();
        var values =
                argument instanceof PbsAst.TupleExpr tuple
                        ? tuple.items().stream().map(PbsAst.TupleItem::expression).toList()
                        : argument instanceof PbsAst.UnitExpr
                                ? List.<PbsAst.Expression>of()
                                : List.of(argument);
        return new PbsAst.CallExpr(apply.callee(), ReadOnlyList.wrap(values), apply.span());
    }

    private void lowerApply(PbsAst.ApplyExpr apply, PbsExecutableLoweringContext c) {
        var call = applyCall(apply);
        var argument = apply.argument();
        while (argument instanceof PbsAst.GroupExpr group) argument = group.expression();
        if (!(argument instanceof PbsAst.TupleExpr tuple)
                || tuple.items().isEmpty()
                || tuple.items().getFirst().label() == null) {
            lowerCallExpression(call, c);
            return;
        }
        if (lowerNamedStructApply(apply, tuple, c)) return;
        var signature =
                c.types()
                        .signatures
                        .get(PbsRuntimeTypes.path(call.callee()) + "#" + call.arguments().size());
        if (signature == null) {
            reportUnsupportedLowering(
                    "Named application requires a resolved signature", apply.span(), c);
            return;
        }
        var slots = new HashMap<String, Integer>();
        for (var item : tuple.items()) {
            var parameter =
                    signature.parameters().stream()
                            .filter(p -> p.name().equals(item.label()))
                            .findFirst()
                            .orElse(null);
            if (parameter == null || slots.containsKey(item.label())) {
                reportUnsupportedLowering(
                        "Unknown or duplicate named argument: " + item.label(), item.span(), c);
                return;
            }
            // Evaluate source order once, then reorder complete value groups, never expressions.
            lowerExpected(item.expression(), parameter.typeRef(), c);
            int width = c.types().slots(parameter.typeRef());
            int slot = c.declareLocalSlots(c.nextLabel("argument"), width);
            emitStoreLocalSlots(slot, width, item.span(), c);
            slots.put(item.label(), slot);
        }
        for (var parameter : signature.parameters()) {
            var slot = slots.get(parameter.name());
            if (slot == null) {
                reportUnsupportedLowering(
                        "Missing named argument: " + parameter.name(), apply.span(), c);
                return;
            }
            emitLoadLocalSlots(slot, c.types().slots(parameter.typeRef()), apply.span(), c);
        }
        if (call.callee() instanceof PbsAst.MemberExpr member) {
            var owner = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
            var service = owner == null ? null : c.types().service(owner);
            if (service != null) {
                var methods =
                        service.methods().stream()
                                .filter(m ->
                                        m.name().equals(member.memberName())
                                                && m.parameters().size()
                                                        == signature.parameters().size()
                                                && PbsSdkCollections.attribute(
                                                                m.attributes(), "HostForward")
                                                        != null)
                                .toList();
                if (methods.size() == 1) {
                    emitHostForward(
                            methods.getFirst(),
                            call,
                            signature.parameters().stream()
                                    .mapToInt(p -> c.types().slots(p.typeRef()))
                                    .sum(),
                            c);
                    return;
                }
            }
        }
        callsiteEmitter.emitCallsite(call, c);
    }

    private boolean lowerNamedStructApply(
            PbsAst.ApplyExpr apply, PbsAst.TupleExpr tuple, PbsExecutableLoweringContext c) {
        if (!(apply.callee() instanceof PbsAst.MemberExpr member)) return false;
        var owner = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
        var declaration = owner == null ? null : c.types().struct(owner);
        if (declaration == null) return false;
        var methods =
                declaration.methods().stream()
                        .filter(m ->
                                m.name().equals(member.memberName())
                                        && m.parameters().size() == tuple.items().size())
                        .toList();
        if (methods.size() != 1) return false;
        var method = methods.getFirst();
        boolean listIndex =
                PbsSdkCollections.isIndexedCollection(declaration)
                        && Set.of("insert", "clearAt", "removeAt", "resize", "reserve")
                                .contains(member.memberName());
        var receiverName = c.nextLabel("named_receiver");
        lowerExpected(member.receiver(), owner, c);
        int receiver = c.declareLocalSlots(receiverName, 1);
        c.localTypes.put(receiverName, owner);
        emitStoreLocalSlots(receiver, 1, member.span(), c);
        var values = new HashMap<String, String>();
        for (var item : tuple.items()) {
            int ordinal = -1;
            for (int i = 0; i < method.parameters().size(); i++)
                if (method.parameters().get(i).name().equals(item.label())) ordinal = i;
            if (ordinal < 0 || values.containsKey(item.label())) {
                reportUnsupportedLowering("Unknown or duplicate named argument", item.span(), c);
                return true;
            }
            var type =
                    PbsTypeSubstitution.replaceSelf(
                            method.parameters().get(ordinal).typeRef(), owner.name());
            if (listIndex && ordinal == 0) lowerArrayIndex(item.expression(), c);
            else lowerExpected(item.expression(), type, c);
            var name = c.nextLabel("named_argument");
            int slot = c.declareLocalSlots(name, c.types().slots(type));
            c.localTypes.put(name, type);
            emitStoreLocalSlots(slot, c.types().slots(type), item.span(), c);
            values.put(item.label(), name);
        }
        var arguments = new ArrayList<PbsAst.Expression>();
        for (var parameter : method.parameters()) {
            var name = values.get(parameter.name());
            if (name == null) {
                reportUnsupportedLowering("Missing named argument", apply.span(), c);
                return true;
            }
            arguments.add(new PbsAst.IdentifierExpr(name, apply.span()));
        }
        var callee =
                new PbsAst.MemberExpr(
                        new PbsAst.IdentifierExpr(receiverName, member.span()),
                        member.memberName(),
                        member.span());
        if (!lowerStructuredCall(
                new PbsAst.CallExpr(callee, ReadOnlyList.wrap(arguments), apply.span()), c))
            reportUnsupportedLowering("Named method requires its exact signature", apply.span(), c);
        return true;
    }

    private void lowerExpected(
            PbsAst.Expression expression,
            PbsAst.TypeRef expected,
            PbsExecutableLoweringContext context) {
        var previous = context.expectedType;
        context.expectedType = expected;
        try {
            var target = PbsRuntimeTypes.unwrap(expected);
            var actual = PbsRuntimeTypes.unwrap(expressionType(expression, context));
            if (target != null
                    && actual != null
                    && context.types().isContract(target)
                    && !context.types().key(target).equals(context.types().key(actual)))
                lowerConversion(new PbsAst.AsExpr(expression, target, expression.span()), context);
            else lowerExpression(expression, context);
        } finally {
            context.expectedType = previous;
        }
    }

    private PbsAst.TypeRef expressionType(PbsAst.Expression e, PbsExecutableLoweringContext c) {
        if (e == null) return null;
        if (e instanceof PbsAst.PropagateExpr p) return expressionType(p.expression(), c);
        if (e instanceof PbsAst.HandleExpr h) return expressionType(h.value(), c);
        if (e instanceof PbsAst.LambdaExpr lambda) return lambda.functionType();
        if (e instanceof PbsAst.ArrayLiteralExpr || e instanceof PbsAst.NoneExpr)
            return c.expectedType;
        if (e instanceof PbsAst.TupleExpr tuple)
            return PbsAst.TypeRef.namedTuple(
                    ReadOnlyList.wrap(
                            tuple.items().stream()
                                    .map(item ->
                                            new PbsAst.NamedTypeField(
                                                    item.label(),
                                                    expressionType(item.expression(), c),
                                                    item.span()))
                                    .toList()),
                    tuple.span());
        if (e instanceof PbsAst.BlockExpr block)
            return expressionType(block.block().tailExpression(), c);
        if (e instanceof PbsAst.ThisExpr)
            return c.localTypes.getOrDefault(
                    "this", c.serviceOwner == null ? null : PbsRuntimeTypes.type(c.serviceOwner));
        if (e instanceof PbsAst.SomeExpr some)
            return PbsAst.TypeRef.optional(expressionType(some.value(), c), some.span());
        if (e instanceof PbsAst.ElseExpr fallback) {
            var opt = PbsRuntimeTypes.unwrap(expressionType(fallback.optionalExpression(), c));
            return opt == null ? null : opt.inner();
        }
        if (e instanceof PbsAst.IndexExpr index) {
            var array = PbsRuntimeTypes.unwrap(expressionType(index.receiver(), c));
            if (array == null) return null;
            if (array.kind() == PbsAst.TypeRefKind.ROM_ARRAY) return array.inner();
            if (array.kind() == PbsAst.TypeRefKind.ROM_TABLE)
                return PbsAst.TypeRef.optional(
                        c.types().romModels.tableKey(index.index()), index.span());
            if (array.kind() == PbsAst.TypeRefKind.ROM_MAP)
                return PbsAst.TypeRef.optional(array.inner(), index.span());
            var declaration = c.types().struct(array);
            return PbsSdkCollections.hasIndexer(declaration)
                    ? declaration.methods().stream()
                            .filter(m -> m.name().equals("_at"))
                            .findFirst()
                            .orElseThrow()
                            .returnType()
                    : PbsAst.TypeRef.optional(array.inner(), index.span());
        }
        if (e instanceof PbsAst.MemberExpr member) {
            String address = flattenAssetReference(member);
            if (c.resolveIntegerMember(address) != null) return PbsRuntimeTypes.type("int");
            var asset = c.addressableByAddress().get(address);
            if (asset != null)
                return PbsRuntimeTypes.type(
                        asset.romModel() == null ? "Addressable" : asset.romModel());
            var ownerType = expressionType(member.receiver(), c);
            var rom = c.types().romModels.resolve(ownerType);
            if (rom != null)
                for (var field : rom.fields()) {
                    if (field.name().equals(member.memberName())) return field.typeRef();
                }
            var service = ownerType == null ? null : c.types().service(ownerType);
            if (service != null) {
                var constant = c.types().constants.get(service.name() + "." + member.memberName());
                if (constant != null) return constant.explicitType();
            }
            var receiver = PbsRuntimeTypes.unwrap(ownerType);
            if (receiver != null
                    && (receiver.kind() == PbsAst.TypeRefKind.ARRAY
                            || receiver.kind() == PbsAst.TypeRefKind.ROM_ARRAY)
                    && member.memberName().equals("length")) return PbsRuntimeTypes.type("long");
            if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
                for (var field : receiver.fields())
                    if (field.label().equals(member.memberName())) return field.typeRef();
            var struct = receiver == null ? null : c.types().struct(receiver);
            if (struct != null)
                for (var field : struct.fields())
                    if (field.name().equals(member.memberName())) return field.typeRef();
            var builtinFields = receiver == null ? null : c.types().builtinFields(receiver);
            if (builtinFields != null)
                for (var field : builtinFields)
                    if (field.name().equals(member.memberName())) return field.typeRef();
        }
        if (e instanceof PbsAst.IdentifierExpr i) {
            if (c.types().services.containsKey(i.name())) return PbsRuntimeTypes.type(i.name());
            var local =
                    c.localTypes.getOrDefault(
                            i.name(),
                            c.types()
                                    .values
                                    .getOrDefault(
                                            c.serviceOwner + "." + i.name(),
                                            c.types().values.get(i.name())));
            if (local != null) return local;
            var functions = c.types().functions.get(i.name());
            if (functions != null && !functions.isEmpty()) {
                var expected = PbsRuntimeTypes.unwrap(c.expectedType);
                if (expected != null && expected.kind() == PbsAst.TypeRefKind.FN) return expected;
                if (functions.size() == 1) {
                    var f = functions.getFirst();
                    return PbsAst.TypeRef.function(
                            ReadOnlyList.wrap(
                                    f.parameters().stream()
                                            .map(p ->
                                                    new PbsAst.NamedTypeField(
                                                            null, p.typeRef(), p.span()))
                                            .toList()),
                            f.returnType(),
                            f.span());
                }
            }
            return null;
        }
        if (e instanceof PbsAst.GroupExpr g) return expressionType(g.expression(), c);
        if (e instanceof PbsAst.AsExpr a) return a.contractType();
        if (e instanceof PbsAst.UnaryExpr u)
            return Set.of("!", "not").contains(u.operator())
                    ? PbsRuntimeTypes.type("bool")
                    : expressionType(u.expression(), c);
        if (e instanceof PbsAst.BinaryExpr b)
            return Set.of("==", "!=", "<", "<=", ">", ">=", "&&", "||", "and", "or")
                            .contains(b.operator())
                    ? PbsRuntimeTypes.type("bool")
                    : expressionType(b.left(), c);
        if (e instanceof PbsAst.IfExpr branch)
            return expressionType(branch.thenBlock().tailExpression(), c);
        if (e instanceof PbsAst.SwitchExpr branch && !branch.arms().isEmpty())
            return expressionType(branch.arms().getFirst().block().tailExpression(), c);
        if (e instanceof PbsAst.ApplyExpr apply) return expressionType(applyCall(apply), c);
        if (e instanceof PbsAst.NewExpr value)
            return value.typeName().equals("array")
                    ? (value.explicitType() != null ? value.explicitType() : c.expectedType)
                    : c.types().sourceType(value.typeName());
        if (e instanceof PbsAst.CallExpr call) {
            var fn =
                    isDirectFunction(call.callee(), c)
                            ? null
                            : PbsRuntimeTypes.unwrap(expressionType(call.callee(), c));
            if (fn != null && fn.kind() == PbsAst.TypeRefKind.FN) return fn.inner();
            var sourceFunction = sourceFunction(call, c);
            if (sourceFunction != null) return sourceFunction.returnType();
            if (call.callee() instanceof PbsAst.MemberExpr member
                    && member.memberName().equals("clear")) {
                var receiver = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
                if (receiver != null && receiver.kind() == PbsAst.TypeRefKind.ARRAY)
                    return PbsAst.TypeRef.unit(call.span());
            }
            if (call.callee() instanceof PbsAst.MemberExpr member) {
                var owner = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
                if (owner != null) {
                    if (owner.kind() == PbsAst.TypeRefKind.OPTIONAL
                            && (member.memberName().equals("hasSome")
                                    || member.memberName().equals("hasNone")))
                        return PbsRuntimeTypes.type("bool");
                    var contract = c.types().contract(owner);
                    if (contract != null) {
                        var candidates =
                                contract.signatures().stream()
                                        .filter(method ->
                                                method.name().equals(member.memberName())
                                                        && parametersMatch(
                                                                method.parameters(),
                                                                call.arguments(),
                                                                c))
                                        .toList();
                        if (candidates.size() == 1) return candidates.getFirst().returnType();
                        for (var method : candidates)
                            if (returnMatches(method.returnType(), owner.name(), c))
                                return method.returnType();
                    }
                    var struct = c.types().struct(owner);
                    var service = c.types().service(owner);
                    var methods =
                            struct != null
                                    ? struct.methods()
                                    : service != null
                                            ? service.methods()
                                            : ReadOnlyList.<PbsAst.FunctionDecl>empty();
                    var applicable =
                            methods.stream()
                                    .filter(candidate ->
                                            candidate.name().equals(member.memberName())
                                                    && parametersMatch(
                                                            candidate.parameters(),
                                                            call.arguments(),
                                                            c))
                                    .toList();
                    // A chained receiver has its own result type; the outer call's expected
                    // bool (for example hasSome) cannot erase a uniquely resolved optional.
                    if (applicable.size() == 1)
                        return PbsTypeSubstitution.replaceSelf(
                                applicable.getFirst().returnType(), owner.name());
                    for (var candidate : methods)
                        if (candidate.name().equals(member.memberName())
                                && parametersMatch(candidate.parameters(), call.arguments(), c)
                                && returnMatches(candidate.returnType(), owner.name(), c))
                            return PbsTypeSubstitution.replaceSelf(
                                    candidate.returnType(), owner.name());
                    var method =
                            c.types()
                                    .signatures
                                    .get(
                                            owner.name()
                                                    + "."
                                                    + member.memberName()
                                                    + "#"
                                                    + call.arguments().size());
                    if (method != null)
                        return PbsTypeSubstitution.replaceSelf(method.returnType(), owner.name());
                }
            }
            var sig =
                    c.types()
                            .signatures
                            .get(
                                    PbsRuntimeTypes.path(call.callee())
                                            + "#"
                                            + call.arguments().size());
            return sig == null ? null : sig.returnType();
        }
        if (e instanceof PbsAst.MemberExpr m && m.receiver() instanceof PbsAst.IdentifierExpr i) {
            if (!c.localTypes.containsKey(i.name())) {
                var key = c.types().aliases.getOrDefault(i.name(), i.name()) + "." + m.memberName();
                if (c.types().constants.containsKey(key))
                    return c.types().constants.get(key).explicitType();
            }
            if (c.types().enums.containsKey(i.name())) return PbsRuntimeTypes.type(i.name());
            var owner = c.localTypes.get(i.name());
            var fields = owner == null ? null : c.types().builtinFields(owner);
            if (fields != null)
                for (var field : fields)
                    if (field.name().equals(m.memberName())) return field.typeRef();
            if (owner != null && owner.kind() == PbsAst.TypeRefKind.NAMED_TUPLE)
                for (var field : owner.fields())
                    if (field.label().equals(m.memberName())) return field.typeRef();
        }
        if (e instanceof PbsAst.IntLiteralExpr || e instanceof PbsAst.BoundedLiteralExpr)
            return PbsRuntimeTypes.type("int");
        if (e instanceof PbsAst.FloatLiteralExpr) return PbsRuntimeTypes.type("float");
        if (e instanceof PbsAst.BoolLiteralExpr) return PbsRuntimeTypes.type("bool");
        if (e instanceof PbsAst.StringLiteralExpr) return PbsRuntimeTypes.type("str");
        return null;
    }

    private void lowerConversion(PbsAst.AsExpr expr, PbsExecutableLoweringContext c) {
        var sourceType = expressionType(expr.expression(), c);
        var source = c.types().canonical(sourceType);
        var target = expr.contractName();
        if (c.types().isContract(expr.contractType())) {
            lowerExpected(expr.expression(), null, c);
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.REGISTRY,
                                    null,
                                    "",
                                    null,
                                    null,
                                    null,
                                    "",
                                    "",
                                    c.types().slots(sourceType),
                                    2,
                                    expr.span(),
                                    new IRRegistryInstruction(
                                            REF_TO_TRAIT,
                                            c.types().registryType(sourceType),
                                            c.types().registryType(expr.contractType()),
                                            null,
                                            0)));
            return;
        }
        lowerExpected(expr.expression(), null, c);
        if (source.equals(target)) return;
        String name =
                switch (source + "->" + target) {
                    case "int->long" -> "math.i32.to_i64";
                    case "long->int" -> "math.i64.to_i32";
                    case "int->float" -> "math.i32.to_float";
                    case "long->float" -> "math.i64.to_float";
                    case "float->int" -> "mathf.to_i32";
                    case "float->long" -> "mathf.to_i64";
                    default -> null;
                };
        if (name == null) {
            reportUnsupportedLowering(
                    "Unsupported conversion " + source + " -> " + target, expr.span(), c);
            return;
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_INTRINSIC,
                                "",
                                null,
                                new IRBackendExecutableFunction.IntrinsicCallMetadata(
                                        name, 1, c.intrinsicIdTable().register(name, 1)),
                                1,
                                1,
                                expr.span()));
    }

    private void lowerSwitch(PbsAst.SwitchExpr expr, PbsExecutableLoweringContext c) {
        var slot = c.declareLocalSlot(c.nextLabel("switch_value"));
        lowerExpected(expr.selector(), null, c);
        emitSetLocal(slot, expr.span(), c);
        var end = c.nextLabel("switch_end");
        var selectorType = expressionType(expr.selector(), c);
        var enumDecl = selectorType == null ? null : c.types().enums.get(selectorType.name());
        var coveredCases = new HashSet<String>();
        var coveredBooleans = new HashSet<Boolean>();
        for (var arm : expr.arms()) {
            if (arm.pattern() instanceof PbsAst.EnumCaseSwitchPattern pattern)
                coveredCases.add(pattern.path().segments().get(1));
            if (arm.pattern() instanceof PbsAst.LiteralSwitchPattern pattern
                    && pattern.literal() instanceof PbsAst.BoolLiteralExpr literal)
                coveredBooleans.add(literal.value());
        }
        boolean exhaustive =
                enumDecl != null
                                && enumDecl.cases().stream()
                                        .allMatch(item -> coveredCases.contains(item.name()))
                        || coveredBooleans.size() == 2;
        for (int i = 0; i < expr.arms().size(); i++) {
            var arm = expr.arms().get(i);
            var next = c.nextLabel("switch_next");
            boolean last = i == expr.arms().size() - 1;
            boolean checked =
                    !(arm.pattern() instanceof PbsAst.WildcardSwitchPattern)
                            && !(last && exhaustive);
            if (checked) {
                emitGetLocal(slot, expr.span(), c);
                if (arm.pattern() instanceof PbsAst.EnumCaseSwitchPattern pattern) {
                    var value =
                            c.types()
                                    .enumValue(
                                            pattern.path().segments().get(0),
                                            pattern.path().segments().get(1));
                    emitPushI32(value, pattern.span(), c);
                } else if (arm.pattern() instanceof PbsAst.LiteralSwitchPattern literal)
                    lowerExpected(literal.literal(), expressionType(expr.selector(), c), c);
                emitBinaryOperatorInstruction("==", expr.span(), c);
                emitJump(
                        IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                        next,
                        expr.span(),
                        c);
            }
            lowerBlock(arm.block(), c);
            if (!last)
                emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, arm.span(), c);
            if (checked) emitLabel(next, arm.span(), c);
        }
        emitLabel(end, expr.span(), c);
    }

    private void emitLiteral(
            IRBackendExecutableFunction.InstructionKind kind,
            String value,
            Span span,
            PbsExecutableLoweringContext c) {
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                kind,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                value,
                                "",
                                null,
                                null,
                                span));
    }

    private void lowerCallsiteReceiver(
            final PbsAst.Expression callee, final PbsExecutableLoweringContext context) {
        if (callee == null) {
            return;
        }
        switch (callee) {
            case PbsAst.MemberExpr memberExpr ->
                    lowerExpected(
                            memberExpr.receiver(),
                            expressionType(memberExpr.receiver(), context),
                            context);
            case PbsAst.GroupExpr groupExpr ->
                    lowerCallsiteReceiver(groupExpr.expression(), context);
            default -> {}
        }
    }

    private void emitJump(
            final IRBackendExecutableFunction.InstructionKind jumpKind,
            final String targetLabel,
            final Span span,
            final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                jumpKind,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                targetLabel,
                                null,
                                null,
                                span));
    }

    private void emitLabel(
            final String label, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.LABEL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                label,
                                "",
                                null,
                                null,
                                span));
    }

    private void emitPushI32(
            final int value, final Span span, final PbsExecutableLoweringContext context) {
        emitImmediate(IRBackendExecutableFunction.InstructionKind.PUSH_I32, value, span, context);
    }

    private void emitImmediate(
            IRBackendExecutableFunction.InstructionKind kind,
            int value,
            Span span,
            PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                kind,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                Integer.toString(value),
                                "",
                                null,
                                null,
                                span));
    }

    private void emitPushBool(
            final boolean value, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.PUSH_BOOL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                value ? "true" : "false",
                                "",
                                null,
                                null,
                                span));
    }

    private void emitPushConst(
            final String value, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.PUSH_CONST,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                value == null ? "" : value,
                                "",
                                null,
                                null,
                                span));
    }

    private void emitSetLocal(
            final int slot, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.SET_LOCAL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                slot,
                                null,
                                span));
    }

    private void emitStoreLocalSlots(
            final int firstSlot,
            final int slotCount,
            final Span span,
            final PbsExecutableLoweringContext context) {
        for (int i = slotCount - 1; i >= 0; i--) {
            emitSetLocal(firstSlot + i, span, context);
        }
    }

    private void emitSetGlobal(
            final int slot, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.SET_GLOBAL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                slot,
                                null,
                                span));
    }

    private String compoundAssignBinaryOperator(final PbsAst.AssignOperator operator) {
        return switch (operator) {
            case ADD_ASSIGN -> "+";
            case SUB_ASSIGN -> "-";
            case MUL_ASSIGN -> "*";
            case DIV_ASSIGN -> "/";
            case MOD_ASSIGN -> "%";
            case ASSIGN -> "=";
        };
    }

    private void emitUnaryOperatorInstruction(
            final String operator, final Span span, final PbsExecutableLoweringContext context) {
        final var normalized = operator == null ? "" : operator;
        final IRBackendExecutableFunction.InstructionKind instructionKind =
                switch (normalized) {
                    case "-", "neg" -> IRBackendExecutableFunction.InstructionKind.NEG;
                    case "!", "not" -> IRBackendExecutableFunction.InstructionKind.NOT;
                    default -> null;
                };
        if (instructionKind == null) {
            reportUnsupportedLowering(
                    "unsupported unary operator in executable lowering: " + normalized,
                    span,
                    context);
            return;
        }
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                instructionKind,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                null,
                                null,
                                span));
    }

    private void emitBinaryOperatorInstruction(
            final String operator, final Span span, final PbsExecutableLoweringContext context) {
        final var normalized = operator == null ? "" : operator;
        final IRBackendExecutableFunction.InstructionKind instructionKind =
                switch (normalized) {
                    case "+" -> IRBackendExecutableFunction.InstructionKind.ADD;
                    case "-" -> IRBackendExecutableFunction.InstructionKind.SUB;
                    case "*" -> IRBackendExecutableFunction.InstructionKind.MUL;
                    case "/" -> IRBackendExecutableFunction.InstructionKind.DIV;
                    case "%" -> IRBackendExecutableFunction.InstructionKind.MOD;
                    case "==" -> IRBackendExecutableFunction.InstructionKind.EQ;
                    case "!=" -> IRBackendExecutableFunction.InstructionKind.NEQ;
                    case "<" -> IRBackendExecutableFunction.InstructionKind.LT;
                    case "<=" -> IRBackendExecutableFunction.InstructionKind.LTE;
                    case ">" -> IRBackendExecutableFunction.InstructionKind.GT;
                    case ">=" -> IRBackendExecutableFunction.InstructionKind.GTE;
                    case "&&", "and" -> IRBackendExecutableFunction.InstructionKind.AND;
                    case "||", "or" -> IRBackendExecutableFunction.InstructionKind.OR;
                    default -> null;
                };
        if (instructionKind == null) {
            reportUnsupportedLowering(
                    "unsupported binary operator in executable lowering: " + normalized,
                    span,
                    context);
            return;
        }
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                instructionKind,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                null,
                                null,
                                span));
    }

    private void emitGetLocal(
            final int slot, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.GET_LOCAL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                slot,
                                null,
                                span));
    }

    private void emitLoadLocalSlots(
            final int firstSlot,
            final int slotCount,
            final Span span,
            final PbsExecutableLoweringContext context) {
        for (int i = 0; i < slotCount; i++) {
            emitGetLocal(firstSlot + i, span, context);
        }
    }

    private void emitGetGlobal(
            final int slot, final Span span, final PbsExecutableLoweringContext context) {
        context.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.GET_GLOBAL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                slot,
                                null,
                                span));
    }

    private void reportUnsupportedLowering(
            final String message, final Span span, final PbsExecutableLoweringContext context) {
        context.diagnostics()
                .error(
                        DiagnosticPhase.STATIC_SEMANTICS,
                        PbsSemanticsErrors.E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE.name(),
                        PbsSemanticsErrors.E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE.name(),
                        Map.of(),
                        message,
                        span);
    }

    private void lowerIdentityPrimitive(
            PbsAst.FunctionDecl function,
            PbsAst.Attribute binding,
            PbsExecutableLoweringContext c) {
        var operation = PbsSdkCollections.argument(binding, "name");
        boolean equality = operation.equals("referenceEquals") || operation.equals("defaultEquals");
        boolean fallback = operation.equals("defaultHash") || operation.equals("defaultEquals");
        if (!fallback && !operation.equals("referenceHash") && !operation.equals("referenceEquals"))
            throw new IllegalArgumentException("Unknown identity binding: " + operation);
        var type = PbsRuntimeTypes.unwrap(function.parameters().getFirst().typeRef());
        var span = function.span();
        int width = c.types().slots(type);
        boolean reference = c.types().identitySource(type);
        var scalar = c.types().canonical(type);
        if (!reference
                && (!fallback || !Set.of("int", "long", "bool", "float", "str").contains(scalar))) {
            // Explicit strategy Sets instantiate this unreachable default branch too.
            // Public reference queries always reject ineligible source applications.
            if (!fallback)
                Diagnostics.error(
                        c.diagnostics(),
                        "E_SEM_IDENTITY_REFERENCE_TYPE",
                        "Reference identity requires Struct, Array, Fn, contract or Random",
                        function.applicationOrigin() == null
                                ? span
                                : function.applicationOrigin().requestedAt());
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.TRAP,
                                    "",
                                    null,
                                    null,
                                    span));
            return;
        }
        emitLoadLocalSlots(0, width * (equality ? 2 : 1), span, c);
        if (reference) {
            var source = c.types().registryType(type);
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.REGISTRY,
                                    null,
                                    "",
                                    null,
                                    null,
                                    null,
                                    "",
                                    "",
                                    width * (equality ? 2 : 1),
                                    1,
                                    span,
                                    new IRRegistryInstruction(
                                            equality ? REF_IDENTITY_EQ : REF_IDENTITY_HASH,
                                            source,
                                            equality ? source : null,
                                            null,
                                            0)));
        } else if (equality) {
            emitBinaryOperatorInstruction("==", span, c);
        } else {
            String intrinsic;
            switch (scalar) {
                case "int" -> {
                    identityIntrinsic("math.i32.to_i64", span, c);
                    intrinsic = "hash.i64";
                }
                case "long" -> intrinsic = "hash.i64";
                case "float" -> intrinsic = "hash.float";
                case "str" -> intrinsic = "hash.string";
                case "bool" -> {
                    var zero = c.nextLabel("bool_hash_zero");
                    var done = c.nextLabel("bool_hash_done");
                    emitJump(
                            IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                            zero,
                            span,
                            c);
                    emitIdentityLong(1, span, c);
                    emitJump(IRBackendExecutableFunction.InstructionKind.JMP, done, span, c);
                    emitLabel(zero, span, c);
                    emitIdentityLong(0, span, c);
                    emitLabel(done, span, c);
                    intrinsic = "hash.i64";
                }
                default -> throw new AssertionError(scalar);
            }
            identityIntrinsic(intrinsic, span, c);
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                span));
    }

    private void identityIntrinsic(String name, Span span, PbsExecutableLoweringContext c) {
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_INTRINSIC,
                                "",
                                null,
                                new IRBackendExecutableFunction.IntrinsicCallMetadata(
                                        name, 1, c.intrinsicIdTable().register(name, 1)),
                                1,
                                1,
                                span));
    }

    private void emitIdentityLong(long value, Span span, PbsExecutableLoweringContext c) {
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                                null,
                                "",
                                null,
                                null,
                                null,
                                Long.toString(value),
                                "",
                                null,
                                null,
                                span));
    }

    private void lowerStoragePrimitive(
            PbsAst.FunctionDecl function,
            PbsAst.Attribute binding,
            PbsExecutableLoweringContext c) {
        var operation = PbsSdkCollections.argument(binding, "name");
        var span = function.span();
        switch (operation) {
            case "memcard_buffer_capacity" -> {
                emitGetLocal(0, span, c);
                registry(ARRAY_LEN, c.types().memcardBufferStorage(), 0, 1, 1, span, c);
                identityIntrinsic("math.i64.to_i32", span, c);
            }
            case "memcard_buffer_read" -> {
                emitGetLocal(0, span, c);
                emitGetLocal(1, span, c);
                identityIntrinsic("math.i32.to_i64", span, c);
                registry(ARRAY_GET, c.types().memcardBufferStorage(), 0, 2, 1, span, c);
            }
            case "memcard_buffer_write" -> {
                requireMemcardRange(2, 255, span, c);
                emitGetLocal(0, span, c);
                emitGetLocal(1, span, c);
                identityIntrinsic("math.i32.to_i64", span, c);
                emitGetLocal(2, span, c);
                registry(ARRAY_SET, c.types().memcardBufferStorage(), 0, 3, 0, span, c);
            }
            case "fail" -> {
                if (!function.parameters().isEmpty())
                    throw new IllegalArgumentException("SDK failure binding takes no operands");
                c.instructions()
                        .add(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.TRAP,
                                        "",
                                        null,
                                        null,
                                        span));
                return;
            }
            case "fail_collection_modified" -> {
                if (!function.parameters().isEmpty())
                    throw new IllegalArgumentException("SDK failure binding takes no operands");
                c.instructions()
                        .add(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.TRAP_CAUSE,
                                        "",
                                        null,
                                        null,
                                        null,
                                        "1",
                                        "",
                                        null,
                                        null,
                                        span));
                return;
            }
            case "copy" -> {
                emitLoadLocalSlots(0, 5, span, c);
                registry(ARRAY_COPY, c.types().arrayStorage(), 0, 5, 0, span, c);
            }
            default ->
                    throw new IllegalArgumentException(
                            "Unknown private storage binding: " + operation);
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                span));
    }

    private boolean lowerCollectionIndex(
            PbsAst.IndexExpr index,
            PbsAst.Expression value,
            PbsAst.TypeRef type,
            PbsExecutableLoweringContext c) {
        var declaration = type == null ? null : c.types().struct(type);
        if (!PbsSdkCollections.hasIndexer(declaration)) return false;
        var name = value == null ? "_at" : "_put";
        var method =
                declaration.methods().stream()
                        .filter(m -> m.name().equals(name))
                        .findFirst()
                        .orElseThrow();
        lowerExpected(index.receiver(), type, c);
        var key = method.parameters().getFirst().typeRef();
        if (PbsSdkCollections.isMap(declaration)) lowerExpected(index.index(), key, c);
        else lowerArrayIndex(index.index(), c);
        int pops = 1 + c.types().slots(key);
        if (value != null) {
            var element = method.parameters().get(1).typeRef();
            lowerExpected(value, element, c);
            pops += c.types().slots(element);
        }
        emitStructuredFunction(
                type.name() + "." + name,
                receiverParameters(type.name(), method.parameters()),
                method.returnType(),
                pops,
                c.types().slots(method.returnType()),
                index.span(),
                c);
        return true;
    }

    private void registry(
            IRRegistryInstruction.Kind kind,
            IRRegistry.TypeRef type,
            int field,
            int pops,
            int pushes,
            Span span,
            PbsExecutableLoweringContext c) {
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.REGISTRY,
                                null,
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                pops,
                                pushes,
                                span,
                                new IRRegistryInstruction(kind, type, null, null, field)));
    }

    private PbsAst.FunctionSignature resultSignature(
            PbsAst.Expression expression, PbsExecutableLoweringContext c) {
        if (expression instanceof PbsAst.GroupExpr group)
            return resultSignature(group.expression(), c);
        if (expression instanceof PbsAst.ApplyExpr apply)
            return resultSignature(applyCall(apply), c);
        if (!(expression instanceof PbsAst.CallExpr call)) return null;
        PbsAst.FunctionSignature signature = null;
        var free = sourceFunction(call, c);
        if (free != null)
            signature =
                    new PbsAst.FunctionSignature(
                            free.name(),
                            free.parameters(),
                            free.returnKind(),
                            free.returnType(),
                            free.resultErrorType(),
                            free.attributes(),
                            free.span());
        if (call.callee() instanceof PbsAst.MemberExpr member) {
            var owner = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
            if (owner != null) {
                var contract = c.types().contract(owner);
                if (contract != null)
                    signature =
                            contract.signatures().stream()
                                    .filter(m ->
                                            m.name().equals(member.memberName())
                                                    && parametersMatch(
                                                            m.parameters(), call.arguments(), c))
                                    .findFirst()
                                    .orElse(null);
                else
                    signature =
                            c.types()
                                    .signatures
                                    .get(
                                            owner.name()
                                                    + "."
                                                    + member.memberName()
                                                    + "#"
                                                    + call.arguments().size());
            }
        }
        if (signature == null)
            signature =
                    c.types()
                            .signatures
                            .get(
                                    PbsRuntimeTypes.path(call.callee())
                                            + "#"
                                            + call.arguments().size());
        return signature != null && signature.returnKind() == PbsAst.ReturnKind.RESULT
                ? signature
                : null;
    }

    private void clearPendingStack(Span span, PbsExecutableLoweringContext c) {
        int pending = stackAnalyzer.pendingStackSlots(ReadOnlyList.wrap(c.instructions()));
        for (int i = 0; i < pending; i++)
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.POP,
                                    "",
                                    null,
                                    null,
                                    span));
    }

    private void emitInactivePayload(
            PbsAst.TypeRef payload, Span span, PbsExecutableLoweringContext c) {
        for (var part : c.types().results(payload)) {
            var declaration =
                    c.types().registry().types().stream()
                            .filter(d -> d.identity().equals(part))
                            .findFirst()
                            .orElseThrow();
            if (declaration.body() instanceof IRRegistry.Builtin builtin) {
                switch (builtin.id()) {
                    case 0x10 -> emitPushI32(0, span, c);
                    case 0x11, 1 ->
                            emitLiteral(
                                    IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                                    "0",
                                    span,
                                    c);
                    case 0x12 ->
                            emitLiteral(
                                    IRBackendExecutableFunction.InstructionKind.PUSH_F64,
                                    "0.0",
                                    span,
                                    c);
                    case 0x13 -> emitPushBool(false, span, c);
                    case 2 -> {
                        emitLiteral(
                                IRBackendExecutableFunction.InstructionKind.PUSH_F64,
                                "0.0",
                                span,
                                c);
                        emitLiteral(
                                IRBackendExecutableFunction.InstructionKind.PUSH_F64,
                                "0.0",
                                span,
                                c);
                    }
                    case 3 -> {
                        for (int i = 0; i < 3; i++)
                            emitLiteral(
                                    IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                                    "0",
                                    span,
                                    c);
                    }
                    default -> emitNullGroup(registryWidth(part, c), span, c);
                }
            } else emitNullGroup(registryWidth(part, c), span, c);
        }
    }

    private void emitNullGroup(int width, Span span, PbsExecutableLoweringContext c) {
        int slot = c.declareLocalSlots(c.nextLabel("inactive_null"), width);
        emitLoadLocalSlots(slot, width, span, c);
    }

    private void emitResultError(PbsAst.ErrorPath path, Span span, PbsExecutableLoweringContext c) {
        emitPushI32(c.types().errorCode(path), span, c);
        emitInactivePayload(c.returnType, span, c);
    }

    private void lowerPropagate(PbsAst.PropagateExpr expression, PbsExecutableLoweringContext c) {
        var signature = resultSignature(expression.expression(), c);
        if (signature == null) {
            reportUnsupportedLowering(
                    "Propagation requires an exact result signature", expression.span(), c);
            return;
        }
        lowerExpected(expression.expression(), signature.returnType(), c);
        int width = c.types().slots(signature.returnType());
        int group = save(1 + width, expression.span(), c);
        var success = c.nextLabel("result_success");
        emitGetLocal(group, expression.span(), c);
        emitPushI32(0, expression.span(), c);
        emitBinaryOperatorInstruction("==", expression.span(), c);
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE,
                success,
                expression.span(),
                c);
        clearPendingStack(expression.span(), c);
        emitGetLocal(group, expression.span(), c);
        emitInactivePayload(c.returnType, expression.span(), c);
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                expression.span()));
        emitLabel(success, expression.span(), c);
        emitLoadLocalSlots(group + 1, width, expression.span(), c);
    }

    private void lowerHandle(PbsAst.HandleExpr expression, PbsExecutableLoweringContext c) {
        var signature = resultSignature(expression.value(), c);
        if (signature == null) {
            reportUnsupportedLowering(
                    "Handle requires an exact result signature", expression.span(), c);
            return;
        }
        lowerExpected(expression.value(), signature.returnType(), c);
        int width = c.types().slots(signature.returnType());
        int group = save(1 + width, expression.span(), c);
        var success = c.nextLabel("handle_success");
        var end = c.nextLabel("handle_end");
        emitGetLocal(group, expression.span(), c);
        emitPushI32(0, expression.span(), c);
        emitBinaryOperatorInstruction("==", expression.span(), c);
        emitJump(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE,
                success,
                expression.span(),
                c);
        for (var arm : expression.arms()) {
            var next = c.nextLabel("handle_next");
            if (arm.pattern() instanceof PbsAst.ErrorPathHandlePattern pattern) {
                emitGetLocal(group, arm.span(), c);
                emitPushI32(c.types().errorCode(pattern.path()), arm.span(), c);
                emitBinaryOperatorInstruction("==", arm.span(), c);
                emitJump(
                        IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                        next,
                        arm.span(),
                        c);
            }
            var scope = c.snapshotScope();
            if (arm.block() != null)
                for (var statement : arm.block().statements()) lowerStatement(statement, c);
            var terminal = arm.block() == null ? null : arm.block().tailExpression();
            while (terminal instanceof PbsAst.GroupExpr g) terminal = g.expression();
            var error =
                    arm.remapTarget() != null
                            ? arm.remapTarget()
                            : terminal instanceof PbsAst.ErrExpr e ? e.errorPath() : null;
            if (error != null) {
                clearPendingStack(arm.span(), c);
                emitResultError(error, arm.span(), c);
                c.instructions()
                        .add(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        null,
                                        null,
                                        arm.span()));
            } else if (terminal instanceof PbsAst.OkExpr ok) {
                lowerExpected(ok.value(), signature.returnType(), c);
                emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, arm.span(), c);
            }
            c.restoreScope(scope);
            emitLabel(next, arm.span(), c);
        }
        // Static semantics proves exhaustiveness. An invalid code cannot become a payload.
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.TRAP,
                                "",
                                null,
                                null,
                                expression.span()));
        emitLabel(success, expression.span(), c);
        emitLoadLocalSlots(group + 1, width, expression.span(), c);
        emitLabel(end, expression.span(), c);
    }

    private void emitDefault(
            IRRegistry.TypeRef type, int width, Span span, PbsExecutableLoweringContext c) {
        var holder = c.types().holder(type);
        registry(STRUCT_NEW, holder, 0, 0, 1, span, c);
        registry(STRUCT_GET, holder, 0, 1, width, span, c);
    }

    private int save(int width, Span span, PbsExecutableLoweringContext c) {
        int slot = c.declareLocalSlots(c.nextLabel("temporary"), width);
        emitStoreLocalSlots(slot, width, span, c);
        return slot;
    }

    private void lowerArrayIndex(PbsAst.Expression index, PbsExecutableLoweringContext c) {
        var type = expressionType(index, c);
        if (index instanceof PbsAst.IntLiteralExpr)
            lowerExpected(index, PbsRuntimeTypes.type("long"), c);
        else if ("int".equals(c.types().canonical(type)))
            lowerConversion(new PbsAst.AsExpr(index, "long", index.span()), c);
        else lowerExpected(index, type, c);
    }

    private void lowerArrayLiteral(
            PbsAst.ArrayLiteralExpr literal, PbsExecutableLoweringContext c) {
        var type = PbsRuntimeTypes.unwrap(c.expectedType);
        if (type == null || type.kind() != PbsAst.TypeRefKind.ARRAY) {
            reportUnsupportedLowering("Array literal requires expected type", literal.span(), c);
            return;
        }
        emitLiteral(
                IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                Integer.toString(literal.elements().size()),
                literal.span(),
                c);
        registry(ARRAY_NEW, c.types().arrayStorage(), 0, 1, 1, literal.span(), c);
        int array = save(1, literal.span(), c);
        for (int i = 0; i < literal.elements().size(); i++) {
            emitGetLocal(array, literal.span(), c);
            emitLiteral(
                    IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                    Integer.toString(i),
                    literal.span(),
                    c);
            lowerExpected(literal.elements().get(i), type.inner(), c);
            packStorage(type.inner(), literal.span(), c);
            registry(
                    DYN_PACK,
                    c.types().registryType(type.inner()),
                    0,
                    storageWidth(type.inner(), c),
                    2,
                    literal.span(),
                    c);
            registry(ARRAY_SET, c.types().arrayStorage(), 0, 4, 0, literal.span(), c);
        }
        emitGetLocal(array, literal.span(), c);
    }

    private void lowerArrayWrite(
            PbsAst.IndexExpr index, PbsAst.Expression value, PbsExecutableLoweringContext c) {
        var type = PbsRuntimeTypes.unwrap(expressionType(index.receiver(), c));
        if (lowerCollectionIndex(index, value, type, c)) return;
        lowerExpected(index.receiver(), type, c);
        lowerArrayIndex(index.index(), c);
        lowerExpected(value, type.inner(), c);
        packStorage(type.inner(), index.span(), c);
        registry(
                DYN_PACK,
                c.types().registryType(type.inner()),
                0,
                storageWidth(type.inner(), c),
                2,
                index.span(),
                c);
        registry(ARRAY_SET, c.types().arrayStorage(), 0, 4, 0, index.span(), c);
    }

    private PbsAst.TypeRef lowerRomMapFind(
            PbsAst.IndexExpr index, PbsAst.TypeRef type, PbsExecutableLoweringContext c) {
        lowerExpected(index.receiver(), type, c);
        var element = type.inner();
        if (type.kind() == PbsAst.TypeRefKind.ROM_TABLE) {
            element = c.types().romModels.tableKey(index.index());
            emitPushConst(c.types().romModels.resolve(element).name(), index.index().span(), c);
        } else {
            lowerExpected(index.index(), PbsRuntimeTypes.type("str"), c);
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                c.types().romModels.resolve(element) == null
                                        ? IRBackendExecutableFunction.InstructionKind
                                                .ROM_MAP_FIND_I32
                                        : IRBackendExecutableFunction.InstructionKind
                                                .ROM_MAP_FIND_REF,
                                "",
                                null,
                                null,
                                index.span()));
        return element;
    }

    private int lowerArrayPresence(
            PbsAst.IndexExpr index, PbsAst.TypeRef type, PbsExecutableLoweringContext c) {
        lowerExpected(index.receiver(), type, c);
        lowerArrayIndex(index.index(), c);
        registry(ARRAY_GET, c.types().arrayStorage(), 0, 2, 2, index.span(), c);
        int group = save(2, index.span(), c);
        emitGetLocal(group, index.span(), c);
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.PUSH_NULL,
                                "",
                                null,
                                null,
                                index.span()));
        emitBinaryOperatorInstruction("==", index.span(), c);
        return group;
    }

    private void unpackArrayValue(
            int group, PbsAst.TypeRef element, Span span, PbsExecutableLoweringContext c) {
        emitLoadLocalSlots(group, 2, span, c);
        registry(
                DYN_UNPACK,
                c.types().registryType(element),
                0,
                2,
                storageWidth(element, c),
                span,
                c);
        unpackStorage(element, span, c);
    }

    private void lowerArrayRead(PbsAst.IndexExpr index, PbsExecutableLoweringContext c) {
        var type = PbsRuntimeTypes.unwrap(expressionType(index.receiver(), c));
        if (type != null
                && (type.kind() == PbsAst.TypeRefKind.ROM_MAP
                        || type.kind() == PbsAst.TypeRefKind.ROM_TABLE)) {
            var element = lowerRomMapFind(index, type, c);
            var absent = c.nextLabel("rom_map_absent");
            var end = c.nextLabel("rom_map_end");
            emitJump(
                    IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                    absent,
                    index.span(),
                    c);
            wrapOptional(element, index.span(), c);
            emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, index.span(), c);
            emitLabel(absent, index.span(), c);
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.POP,
                                    "",
                                    null,
                                    null,
                                    index.span()));
            emitDefault(
                    c.types().registryType(PbsAst.TypeRef.optional(element, index.span())),
                    1,
                    index.span(),
                    c);
            emitLabel(end, index.span(), c);
            return;
        }
        if (type != null && type.kind() == PbsAst.TypeRefKind.ROM_ARRAY) {
            lowerExpected(index.receiver(), type, c);
            lowerArrayIndex(index.index(), c);
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    c.types().romModels.resolve(type.inner()) == null
                                            ? IRBackendExecutableFunction.InstructionKind
                                                    .ROM_ARRAY_GET_I32
                                            : IRBackendExecutableFunction.InstructionKind
                                                    .ROM_ARRAY_GET_REF,
                                    "",
                                    null,
                                    null,
                                    index.span()));
            return;
        }
        if (lowerCollectionIndex(index, null, type, c)) return;
        var optional = PbsAst.TypeRef.optional(type.inner(), index.span());
        int group = lowerArrayPresence(index, type, c);
        var empty = c.nextLabel("empty");
        var end = c.nextLabel("array_read_end");
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE, empty, index.span(), c);
        unpackArrayValue(group, type.inner(), index.span(), c);
        wrapOptional(type.inner(), index.span(), c);
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, index.span(), c);
        emitLabel(empty, index.span(), c);
        emitDefault(c.types().registryType(optional), 1, index.span(), c);
        emitLabel(end, index.span(), c);
    }

    // Named tuples are flattened at callable boundaries and boxed only for storage.
    private int storageWidth(PbsAst.TypeRef type, PbsExecutableLoweringContext c) {
        return registryWidth(c.types().registryType(type), c);
    }

    private void packStorage(PbsAst.TypeRef type, Span span, PbsExecutableLoweringContext c) {
        type = PbsRuntimeTypes.unwrap(type);
        if (type.kind() != PbsAst.TypeRefKind.NAMED_TUPLE) return;
        int value = save(c.types().slots(type), span, c);
        var ref = c.types().registryType(type);
        registry(STRUCT_NEW, ref, 0, 0, 1, span, c);
        int box = save(1, span, c);
        int offset = 0, field = 0;
        for (var part : c.types().results(type)) {
            int width = registryWidth(part, c);
            emitGetLocal(box, span, c);
            emitLoadLocalSlots(value + offset, width, span, c);
            registry(STRUCT_SET, ref, field++, 1 + width, 0, span, c);
            offset += width;
        }
        emitGetLocal(box, span, c);
    }

    private void unpackStorage(PbsAst.TypeRef type, Span span, PbsExecutableLoweringContext c) {
        type = PbsRuntimeTypes.unwrap(type);
        if (type.kind() != PbsAst.TypeRefKind.NAMED_TUPLE) return;
        int box = save(1, span, c), field = 0;
        var ref = c.types().registryType(type);
        for (var part : c.types().results(type)) {
            emitGetLocal(box, span, c);
            registry(STRUCT_GET, ref, field++, 1, registryWidth(part, c), span, c);
        }
    }

    private void wrapOptional(PbsAst.TypeRef payload, Span span, PbsExecutableLoweringContext c) {
        var optional = c.types().registryType(PbsAst.TypeRef.optional(payload, span));
        int value = save(c.types().slots(payload), span, c);
        registry(STRUCT_NEW, optional, 0, 0, 1, span, c);
        int box = save(1, span, c);
        int offset = 0, field = 0;
        for (var part : c.types().results(payload)) {
            int width = registryWidth(part, c);
            emitGetLocal(box, span, c);
            emitLoadLocalSlots(value + offset, width, span, c);
            registry(STRUCT_SET, optional, field++, 1 + width, 0, span, c);
            offset += width;
        }
        emitGetLocal(box, span, c);
    }

    private int registryWidth(IRRegistry.TypeRef ref, PbsExecutableLoweringContext c) {
        var body =
                c.types().registry().types().stream()
                        .filter(t -> t.identity().equals(ref))
                        .findFirst()
                        .orElseThrow()
                        .body();
        if (body instanceof IRRegistry.Trait) return 2;
        if (body instanceof IRRegistry.Builtin builtin)
            return switch (builtin.id()) {
                case 2, 0x15 -> 2;
                case 3 -> 3;
                default -> 1;
            };
        return 1;
    }

    private void unwrapOptional(
            int slot, PbsAst.TypeRef optional, Span span, PbsExecutableLoweringContext c) {
        var ref = c.types().registryType(optional);
        int field = 0;
        for (var part : c.types().results(optional.inner())) {
            emitGetLocal(slot, span, c);
            registry(STRUCT_GET, ref, field++, 1, registryWidth(part, c), span, c);
        }
    }

    private void optionalPresence(
            int slot, PbsAst.TypeRef optional, Span span, PbsExecutableLoweringContext c) {
        emitGetLocal(slot, span, c);
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.PUSH_NULL,
                                "",
                                null,
                                null,
                                span));
        emitBinaryOperatorInstruction("!=", span, c);
    }

    private void lowerOptionalFallback(PbsAst.ElseExpr expr, PbsExecutableLoweringContext c) {
        var type = PbsRuntimeTypes.unwrap(expressionType(expr.optionalExpression(), c));
        lowerExpected(expr.optionalExpression(), type, c);
        int slot = save(1, expr.span(), c);
        optionalPresence(slot, type, expr.span(), c);
        var absent = c.nextLabel("optional_absent");
        var end = c.nextLabel("optional_end");
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE, absent, expr.span(), c);
        unwrapOptional(slot, type, expr.span(), c);
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, expr.span(), c);
        emitLabel(absent, expr.span(), c);
        lowerExpected(expr.fallbackExpression(), type.inner(), c);
        emitLabel(end, expr.span(), c);
    }

    private boolean lowerIfLet(PbsAst.IfStatement stmt, PbsExecutableLoweringContext c) {
        var type = PbsRuntimeTypes.unwrap(expressionType(stmt.condition(), c));
        int slot = -1;
        boolean direct = false;
        int arrayGroup = -1;
        if (stmt.condition() instanceof PbsAst.IndexExpr index) {
            var receiverType = PbsRuntimeTypes.unwrap(expressionType(index.receiver(), c));
            if (receiverType != null
                    && (receiverType.kind() == PbsAst.TypeRefKind.ROM_MAP
                            || receiverType.kind() == PbsAst.TypeRefKind.ROM_TABLE)) {
                lowerRomMapFind(index, receiverType, c);
                direct = true;
            } else if (receiverType != null && receiverType.kind() == PbsAst.TypeRefKind.ARRAY) {
                arrayGroup = lowerArrayPresence(index, receiverType, c);
                direct = true;
            }
        }
        if (!direct) {
            lowerExpected(stmt.condition(), type, c);
            slot = save(1, stmt.span(), c);
            optionalPresence(slot, type, stmt.span(), c);
        }
        var absent = c.nextLabel("iflet_absent");
        var end = c.nextLabel("iflet_end");
        emitJump(
                arrayGroup >= 0
                        ? IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE
                        : IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE,
                absent,
                stmt.span(),
                c);
        var scope = c.snapshotScope();
        c.localSlotByNameId().remove(c.nameTable().register(stmt.bindingName()));
        c.localTypes.put(stmt.bindingName(), type.inner());
        if (arrayGroup >= 0) {
            unpackArrayValue(arrayGroup, type.inner(), stmt.condition().span(), c);
        } else if (!direct) unwrapOptional(slot, type, stmt.span(), c);
        int binding = c.declareLocalSlots(stmt.bindingName(), c.types().slots(type.inner()));
        c.debugLocals.add(
                ImmutableJson.fields(
                        "name",
                        stmt.bindingName(),
                        "slot",
                        binding,
                        "width",
                        c.types().slots(type.inner()),
                        "type",
                        c.types().canonical(type.inner()),
                        "start",
                        stmt.thenBlock().span().getStart(),
                        "end",
                        stmt.thenBlock().span().getEnd()));
        emitStoreLocalSlots(binding, c.types().slots(type.inner()), stmt.span(), c);
        boolean yes = lowerBlock(stmt.thenBlock(), c);
        c.restoreScope(scope);
        if (!yes) emitJump(IRBackendExecutableFunction.InstructionKind.JMP, end, stmt.span(), c);
        emitLabel(absent, stmt.span(), c);
        if (direct && arrayGroup < 0)
            c.instructions()
                    .add(
                            new IRBackendExecutableFunction.Instruction(
                                    IRBackendExecutableFunction.InstructionKind.POP,
                                    "",
                                    null,
                                    null,
                                    stmt.span()));
        boolean no = lowerElseBranch(stmt, c);
        if (!yes || !no) emitLabel(end, stmt.span(), c);
        return hasElseBranch(stmt) && yes && no;
    }

    private void lowerStructNew(PbsAst.NewExpr expr, PbsExecutableLoweringContext c) {
        var declaration = c.types().struct(c.types().sourceType(expr.typeName()));
        if (PbsStdlibConstruction.factoryOnly(declaration)
                && !c.types().allowedFactoryOrigins.contains(declaration.span())) {
            reportUnsupportedLowering(
                    "Stdlib construction requires its canonical declaring module", expr.span(), c);
            return;
        }
        var ref = c.types().registryType(PbsRuntimeTypes.type(expr.typeName()));
        if (PbsSdkMemcard.isBuffer(declaration)) {
            if (expr.arguments().size() != 1
                    || expr.ctorName() != null && !expr.ctorName().equals("make")) {
                reportUnsupportedLowering(
                        "MemcardBuffer requires one int capacity", expr.span(), c);
                return;
            }
            lowerExpected(expr.arguments().getFirst(), PbsRuntimeTypes.type("int"), c);
            int capacity = save(1, expr.span(), c);
            requireMemcardRange(capacity, 4096, expr.span(), c);
            emitGetLocal(capacity, expr.span(), c);
            identityIntrinsic("math.i32.to_i64", expr.span(), c);
            registry(ARRAY_NEW, ref, 0, 1, 1, expr.span(), c);
            return;
        }
        boolean list = PbsSdkCollections.hasCapacityConstructor(declaration);
        if (expr.ctorName() != null) {
            var ctor =
                    declaration.ctors().stream()
                            .filter(f ->
                                    f.name().equals(expr.ctorName())
                                            && parametersMatch(
                                                    f.parameters(), expr.arguments(), c, list))
                            .findFirst()
                            .orElse(null);
            if (ctor == null) {
                reportUnsupportedLowering(
                        "No matching constructor '"
                                + expr.ctorName()
                                + "' for "
                                + expr.typeName()
                                + " with "
                                + expr.arguments().size()
                                + " argument(s)",
                        expr.span(),
                        c);
                return;
            }
            var arguments = new ArrayList<Integer>();
            for (int i = 0; i < expr.arguments().size(); i++) {
                var type =
                        PbsTypeSubstitution.replaceSelf(
                                ctor.parameters().get(i).typeRef(), expr.typeName());
                if (list) lowerArrayIndex(expr.arguments().get(i), c);
                else lowerExpected(expr.arguments().get(i), type, c);
                arguments.add(save(c.types().slots(type), expr.span(), c));
            }
            registry(STRUCT_NEW, ref, 0, 0, 1, expr.span(), c);
            int instance = save(1, expr.span(), c);
            emitGetLocal(instance, expr.span(), c);
            for (int i = 0; i < arguments.size(); i++)
                emitLoadLocalSlots(
                        arguments.get(i),
                        c.types().slots(ctor.parameters().get(i).typeRef()),
                        expr.span(),
                        c);
            emitStructuredFunction(
                    expr.typeName() + ".$ctor." + expr.ctorName(),
                    receiverParameters(expr.typeName(), ctor.parameters()),
                    PbsAst.TypeRef.unit(expr.span()),
                    1
                            + ctor.parameters().stream()
                                    .mapToInt(p -> c.types().slots(p.typeRef()))
                                    .sum(),
                    0,
                    expr.span(),
                    c);
            emitGetLocal(instance, expr.span(), c);
            return;
        }
        var values = expr.arguments().asList();
        if (PbsSdkNativeTransform.isArena(declaration)
                && values.size() == declaration.fields().size() - 7) {
            var supplied = new ArrayList<PbsAst.Expression>(values);
            supplied.add(new PbsAst.NoneExpr(expr.span()));
            supplied.add(new PbsAst.ArrayLiteralExpr(ReadOnlyList.empty(), expr.span()));
            supplied.add(new PbsAst.BoolLiteralExpr(false, expr.span()));
            supplied.add(new PbsAst.NoneExpr(expr.span()));
            supplied.add(new PbsAst.IntLiteralExpr(0, expr.span()));
            supplied.add(new PbsAst.IntLiteralExpr(0, expr.span()));
            supplied.add(new PbsAst.ArrayLiteralExpr(ReadOnlyList.empty(), expr.span()));
            values = supplied;
        }
        if (PbsSdkNativeTransform.isLiveScene(declaration)
                && values.size() == declaration.fields().size() - 4) {
            var supplied = new ArrayList<PbsAst.Expression>(values);
            supplied.add(new PbsAst.BoolLiteralExpr(false, expr.span()));
            supplied.add(new PbsAst.NoneExpr(expr.span()));
            supplied.add(new PbsAst.NoneExpr(expr.span()));
            supplied.add(new PbsAst.IntLiteralExpr(-1, expr.span()));
            values = supplied;
        }
        if (values.isEmpty()
                && !declaration.fields().isEmpty()
                && PbsFieldDefaults.canConstructWithoutArguments(declaration)) {
            values = declaration.fields().stream().map(PbsAst.StructField::defaultValue).toList();
        }
        var args = new ArrayList<Integer>();
        for (int i = 0; i < values.size(); i++) {
            var type = declaration.fields().get(i).typeRef();
            lowerExpected(values.get(i), type, c);
            args.add(save(c.types().slots(type), expr.span(), c));
        }
        registry(STRUCT_NEW, ref, 0, 0, 1, expr.span(), c);
        int instance = save(1, expr.span(), c);
        for (int i = 0; i < args.size(); i++) {
            int width = c.types().slots(declaration.fields().get(i).typeRef());
            emitGetLocal(instance, expr.span(), c);
            emitLoadLocalSlots(args.get(i), width, expr.span(), c);
            packStorage(declaration.fields().get(i).typeRef(), expr.span(), c);
            registry(
                    STRUCT_SET,
                    ref,
                    i,
                    1 + storageWidth(declaration.fields().get(i).typeRef(), c),
                    0,
                    expr.span(),
                    c);
        }
        emitGetLocal(instance, expr.span(), c);
    }

    private void requireMemcardRange(
            int slot, int maximum, Span span, PbsExecutableLoweringContext c) {
        var fail = c.nextLabel("memcard_range_invalid");
        var valid = c.nextLabel("memcard_range_valid");
        emitGetLocal(slot, span, c);
        emitPushI32(0, span, c);
        emitBinaryOperatorInstruction("<", span, c);
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE, fail, span, c);
        emitGetLocal(slot, span, c);
        emitPushI32(maximum, span, c);
        emitBinaryOperatorInstruction(">", span, c);
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE, valid, span, c);
        emitLabel(fail, span, c);
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.TRAP,
                                "",
                                null,
                                null,
                                span));
        emitLabel(valid, span, c);
    }

    private void lowerFieldAssignment(
            PbsAst.AssignStatement statement, PbsExecutableLoweringContext c) {
        var target = statement.target();
        PbsAst.Expression receiver =
                target.rootName().equals("this")
                        ? new PbsAst.ThisExpr(target.span())
                        : new PbsAst.IdentifierExpr(target.rootName(), target.span());
        for (int i = 0; i < target.pathSegments().size() - 1; i++)
            receiver = new PbsAst.MemberExpr(receiver, target.pathSegments().get(i), target.span());
        var type = expressionType(receiver, c);
        var struct = c.types().struct(type);
        var name = target.pathSegments().getLast();
        int field = 0;
        while (!struct.fields().get(field).name().equals(name)) field++;
        var fieldType = struct.fields().get(field).typeRef();
        int width = c.types().slots(fieldType);
        lowerExpression(receiver, c);
        int slot = save(1, target.span(), c);
        emitGetLocal(slot, target.span(), c);
        if (statement.operator() != PbsAst.AssignOperator.ASSIGN) {
            emitGetLocal(slot, target.span(), c);
            registry(
                    STRUCT_GET,
                    c.types().registryType(type),
                    field,
                    1,
                    storageWidth(fieldType, c),
                    target.span(),
                    c);
            unpackStorage(fieldType, target.span(), c);
        }
        lowerExpected(statement.value(), fieldType, c);
        if (statement.operator() != PbsAst.AssignOperator.ASSIGN)
            emitBinaryOperatorInstruction(
                    compoundAssignBinaryOperator(statement.operator()), statement.span(), c);
        packStorage(fieldType, statement.span(), c);
        registry(
                STRUCT_SET,
                c.types().registryType(type),
                field,
                1 + storageWidth(fieldType, c),
                0,
                statement.span(),
                c);
    }

    private boolean lowerStructuredCall(PbsAst.CallExpr call, PbsExecutableLoweringContext c) {
        recordCallFacts(call, c);
        if (call.callee() instanceof PbsAst.IdentifierExpr name
                && c.types().functions.containsKey(name.name())) {
            var method = sourceFunction(call, c);
            if (method == null) return false;
            int pops = 0;
            for (int i = 0; i < call.arguments().size(); i++) {
                var type = method.parameters().get(i).typeRef();
                lowerExpected(call.arguments().get(i), type, c);
                pops += c.types().slots(type);
            }
            emitStructuredFunction(
                    name.name(),
                    method.parameters().stream().map(PbsAst.Parameter::typeRef).toList(),
                    method.returnType(),
                    method.returnKind(),
                    method.resultErrorType(),
                    pops,
                    c.types().returnSlots(method.returnKind(), method.returnType()),
                    call.span(),
                    c);
            return true;
        }
        if (!(call.callee() instanceof PbsAst.MemberExpr member)) return false;
        var owner = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
        if (owner == null) return false;
        var contract = c.types().contract(owner);
        if (contract != null) {
            int ordinal = -1;
            for (int i = 0; i < contract.signatures().size(); i++) {
                var signature = contract.signatures().get(i);
                if (signature.name().equals(member.memberName())
                        && parametersMatch(signature.parameters(), call.arguments(), c)
                        && returnMatches(signature.returnType(), owner.name(), c)) {
                    ordinal = i;
                    break;
                }
            }
            if (ordinal < 0) return false;
            var method = contract.signatures().get(ordinal);
            lowerExpected(member.receiver(), owner, c);
            // Evaluate/root the receiver first, then place its complete view after explicit
            // arguments.
            int receiverView = save(2, member.receiver().span(), c);
            int pops = 2;
            for (int i = 0; i < call.arguments().size(); i++) {
                var type =
                        PbsTypeSubstitution.replaceSelf(
                                method.parameters().get(i).typeRef(), owner.name());
                lowerExpected(call.arguments().get(i), type, c);
                pops += c.types().slots(type);
            }
            emitLoadLocalSlots(receiverView, 2, member.receiver().span(), c);
            registry(
                    CALL_TRAIT,
                    c.types().registryType(owner),
                    ordinal,
                    pops,
                    c.types().returnSlots(method.returnKind(), method.returnType()),
                    call.span(),
                    c);
            return true;
        }
        var service = c.types().service(owner);
        if (service != null) {
            var method =
                    service.methods().stream()
                            .filter(m ->
                                    m.name().equals(member.memberName())
                                            && parametersMatch(m.parameters(), call.arguments(), c)
                                            && returnMatches(m.returnType(), owner.name(), c))
                            .findFirst()
                            .orElse(null);
            if (method == null) return false;
            if (!(member.receiver() instanceof PbsAst.IdentifierExpr id
                    && id.name().equals(owner.name()))) {
                lowerExpected(member.receiver(), owner, c);
                c.instructions()
                        .add(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.POP,
                                        "",
                                        null,
                                        null,
                                        call.span()));
            }
            int pops = 0;
            for (int i = 0; i < call.arguments().size(); i++) {
                var type =
                        PbsTypeSubstitution.replaceSelf(
                                method.parameters().get(i).typeRef(), owner.name());
                lowerExpected(call.arguments().get(i), type, c);
                pops += c.types().slots(type);
            }
            if (PbsSdkCollections.attribute(method.attributes(), "HostForward") != null) {
                emitHostForward(method, call, pops, c);
                return true;
            }
            emitStructuredFunction(
                    owner.name() + "." + method.name(),
                    method.parameters().stream().map(PbsAst.Parameter::typeRef).toList(),
                    PbsTypeSubstitution.replaceSelf(method.returnType(), owner.name()),
                    method.returnKind(),
                    method.resultErrorType(),
                    pops,
                    c.types().returnSlots(method.returnKind(), method.returnType()),
                    call.span(),
                    c);
            return true;
        }
        var struct = c.types().struct(owner);
        if (struct == null) return false;
        boolean listIndex =
                PbsSdkCollections.isIndexedCollection(struct)
                        && Set.of("insert", "clearAt", "removeAt", "resize", "reserve")
                                .contains(member.memberName());
        var method =
                struct.methods().stream()
                        .filter(m ->
                                m.name().equals(member.memberName())
                                        && parametersMatch(
                                                m.parameters(), call.arguments(), c, listIndex)
                                        && returnMatches(m.returnType(), owner.name(), c))
                        .findFirst()
                        .orElse(null);
        if (method == null) return false;
        lowerExpected(member.receiver(), owner, c);
        int pops = 1;
        for (int i = 0; i < call.arguments().size(); i++) {
            var type =
                    PbsTypeSubstitution.replaceSelf(
                            method.parameters().get(i).typeRef(), owner.name());
            if (listIndex && i == 0) lowerArrayIndex(call.arguments().get(i), c);
            else lowerExpected(call.arguments().get(i), type, c);
            pops += c.types().slots(type);
        }
        emitStructuredFunction(
                owner.name() + "." + method.name(),
                receiverParameters(owner.name(), method.parameters()),
                PbsTypeSubstitution.replaceSelf(method.returnType(), owner.name()),
                method.returnKind(),
                method.resultErrorType(),
                pops,
                c.types().returnSlots(method.returnKind(), method.returnType()),
                call.span(),
                c);
        return true;
    }

    private List<PbsAst.TypeRef> receiverParameters(
            String owner, ReadOnlyList<PbsAst.Parameter> parameters) {
        var types = new ArrayList<PbsAst.TypeRef>();
        types.add(PbsRuntimeTypes.type(owner));
        for (var parameter : parameters)
            types.add(PbsTypeSubstitution.replaceSelf(parameter.typeRef(), owner));
        return types;
    }

    /** Native status-first payloads may be Null on error and cannot cross a typed wrapper RET. */
    private void emitHostForward(
            PbsAst.FunctionDecl method,
            PbsAst.CallExpr source,
            int arguments,
            PbsExecutableLoweringContext c) {
        var body = method.body();
        if (body == null
                || body.tailExpression() != null
                || body.statements().size() != 1
                || !(body.statements().getFirst() instanceof PbsAst.ReturnStatement result)
                || !(result.value() instanceof PbsAst.CallExpr forward)
                || forward.arguments().size() != method.parameters().size()) {
            reportUnsupportedLowering(
                    "SDK HostForward requires one exact host return", source.span(), c);
            return;
        }
        for (int i = 0; i < forward.arguments().size(); i++) {
            if (!(forward.arguments().get(i) instanceof PbsAst.IdentifierExpr parameter)
                    || !parameter.name().equals(method.parameters().get(i).name())) {
                reportUnsupportedLowering(
                        "SDK HostForward must preserve all parameter positions", source.span(), c);
                return;
            }
        }
        var call = new PbsAst.CallExpr(forward.callee(), source.arguments(), source.span());
        var host = callsiteEmitter.resolveUniqueHostBinding(call, c);
        if (host == null || host.retSlots() != c.types().slots(method.returnType())) {
            reportUnsupportedLowering(
                    "SDK HostForward requires a matching native result ABI", source.span(), c);
            return;
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                                "",
                                null,
                                new IRBackendExecutableFunction.HostCallMetadata(
                                        host.abiModule(),
                                        host.abiMethod(),
                                        host.abiVersion(),
                                        arguments,
                                        host.retSlots()),
                                null,
                                arguments,
                                host.retSlots(),
                                source.span()));
    }

    private PbsAst.FunctionDecl sourceFunction(
            PbsAst.CallExpr call, PbsExecutableLoweringContext c) {
        if (!(call.callee() instanceof PbsAst.IdentifierExpr name)) return null;
        var candidates =
                c.types().functions.getOrDefault(name.name(), List.of()).stream()
                        .filter(method -> parametersMatch(method.parameters(), call.arguments(), c))
                        .toList();
        if (candidates.size() == 1) return candidates.getFirst();
        return candidates.stream()
                .filter(method -> returnMatches(method.returnType(), "", c))
                .findFirst()
                .orElse(null);
    }

    private boolean returnMatches(
            PbsAst.TypeRef type, String owner, PbsExecutableLoweringContext c) {
        return c.expectedType == null
                || c.types()
                        .shapeKey(PbsTypeSubstitution.replaceSelf(type, owner))
                        .equals(c.types().shapeKey(c.expectedType));
    }

    private boolean parametersMatch(
            ReadOnlyList<PbsAst.Parameter> parameters,
            ReadOnlyList<PbsAst.Expression> arguments,
            PbsExecutableLoweringContext c) {
        return parametersMatch(parameters, arguments, c, false);
    }

    private boolean parametersMatch(
            ReadOnlyList<PbsAst.Parameter> parameters,
            ReadOnlyList<PbsAst.Expression> arguments,
            PbsExecutableLoweringContext c,
            boolean listIndex) {
        if (parameters.size() != arguments.size()) return false;
        for (int i = 0; i < parameters.size(); i++) {
            var actual = PbsRuntimeTypes.unwrap(expressionType(arguments.get(i), c));
            var expected = PbsRuntimeTypes.unwrap(parameters.get(i).typeRef());
            if (expected.kind() == PbsAst.TypeRefKind.SELF) continue;
            // Contextual expressions have already been disambiguated by static semantics.
            if (actual == null
                    || arguments.get(i) instanceof PbsAst.ArrayLiteralExpr
                    || arguments.get(i) instanceof PbsAst.NoneExpr
                    || arguments.get(i) instanceof PbsAst.NewExpr allocation
                            && allocation.typeName().equals("array")
                            && allocation.explicitType() == null) continue;
            if (listIndex
                    && i == 0
                    && "int".equals(c.types().canonical(actual))
                    && "long".equals(c.types().canonical(expected))) continue;
            if (c.types().shapeKey(actual).equals(c.types().shapeKey(expected))) continue;
            if (integerLiteral(arguments.get(i)) && "long".equals(c.types().canonical(expected)))
                continue;
            if (c.types().isContract(expected)
                    && c.types().contractTypes.implementers(expected).contains(actual.name()))
                continue;
            return false;
        }
        return true;
    }

    private static boolean integerLiteral(PbsAst.Expression expression) {
        if (expression instanceof PbsAst.GroupExpr group) return integerLiteral(group.expression());
        if (expression instanceof PbsAst.UnaryExpr unary && "-".equals(unary.operator()))
            return integerLiteral(unary.expression());
        return expression instanceof PbsAst.IntLiteralExpr;
    }

    private void emitStructuredFunction(
            String name,
            List<PbsAst.TypeRef> parameters,
            PbsAst.TypeRef returnType,
            int pops,
            int pushes,
            Span span,
            PbsExecutableLoweringContext c) {
        emitStructuredFunction(
                name, parameters, returnType, PbsAst.ReturnKind.PLAIN, null, pops, pushes, span, c);
    }

    private void emitStructuredFunction(
            String name,
            List<PbsAst.TypeRef> parameters,
            PbsAst.TypeRef returnType,
            PbsAst.ReturnKind kind,
            PbsAst.TypeRef errorType,
            int pops,
            int pushes,
            Span span,
            PbsExecutableLoweringContext c) {
        var callableId = c.exactLocalCallable(name, parameters, returnType, kind, errorType);
        if (callableId == null) {
            var facts = new LinkedHashMap<>(c.lastCallFacts);
            facts.put("requestedSymbol", name);
            facts.put("lookupOwnerKey", name);
            facts.put("parameterTypes", parameters.stream().map(c.types()::canonical).toList());
            facts.put("lookupReturnType", c.types().canonical(returnType));
            facts.put("lookupResult", "unresolved");
            PbsDiagnosticFacts.error(
                    c.diagnostics(),
                    PbsSemanticsErrors.E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE.name(),
                    "Structured call requires exact overload: " + name,
                    span,
                    "pbs.lowering.structured-overload",
                    facts,
                    FailureKind.PROGRAM_REJECTION);
            return;
        }
        c.instructions()
                .add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                c.callableSignatureByCallableId().get(callableId).moduleId(),
                                c.callableSignatureByCallableId().get(callableId).callableName(),
                                callableId,
                                null,
                                null,
                                pops,
                                pushes,
                                span));
    }

    private void recordCallFacts(PbsAst.CallExpr call, PbsExecutableLoweringContext c) {
        var facts = new LinkedHashMap<String, Object>();
        facts.put("construction", "call");
        facts.put("requestedSymbol", PbsDiagnosticFacts.symbol(call.callee()));
        facts.put("argumentCount", call.arguments().size());
        facts.put(
                "resolutionConstraints",
                c.expectedType == null ? null : c.types().canonical(c.expectedType));
        facts.put("enclosingReturnType", c.types().canonical(c.returnType));
        facts.put("serviceOwner", c.serviceOwner);
        if (call.callee() instanceof PbsAst.MemberExpr member) {
            var receiver = PbsRuntimeTypes.unwrap(expressionType(member.receiver(), c));
            facts.put("receiver", PbsDiagnosticFacts.symbol(member.receiver()));
            facts.put("receiverType", receiver == null ? null : c.types().canonical(receiver));
            if (receiver != null) {
                var struct = c.types().struct(receiver);
                var service = c.types().service(receiver);
                var methods =
                        struct != null
                                ? struct.methods().asList()
                                : service != null
                                        ? service.methods().asList()
                                        : List.<PbsAst.FunctionDecl>of();
                facts.put(
                        "declaredTypes",
                        methods.stream()
                                .filter(m -> m.name().equals(member.memberName()))
                                .map(m -> c.types().canonical(m.returnType()))
                                .toList());
                facts.put("lookupOwnerKey", receiver.name() + "." + member.memberName());
            }
        } else if (call.callee() instanceof PbsAst.IdentifierExpr name) {
            facts.put(
                    "declaredTypes",
                    c.types().functions.getOrDefault(name.name(), List.of()).stream()
                            .map(f -> c.types().canonical(f.returnType()))
                            .toList());
        }
        c.lastCallFacts = ImmutableJson.object(facts);
    }

    private void lowerServiceValue(String name, Span span, PbsExecutableLoweringContext c) {
        var slot = c.resolveGlobalSlot("$service." + name);
        if (slot == null) {
            emitStructuredFunction(
                    name + ".$instance", List.of(), PbsRuntimeTypes.type(name), 0, 1, span, c);
            return;
        }
        var type = c.types().registryType(PbsRuntimeTypes.type(name));
        // VM global slots start as Int32(0); a published singleton is always a heap reference.
        emitGetGlobal(slot, span, c);
        emitPushI32(0, span, c);
        emitBinaryOperatorInstruction("!=", span, c);
        var ready = c.nextLabel("service_ready");
        emitJump(IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE, ready, span, c);
        registry(STRUCT_NEW, type, 0, 0, 1, span, c);
        emitSetGlobal(slot, span, c);
        emitLabel(ready, span, c);
        emitGetGlobal(slot, span, c);
    }
}
