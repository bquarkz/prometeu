package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import p.studio.compiler.pbs.PbsFieldDefaults;
import p.studio.compiler.pbs.PbsSdkMemcard;
import p.studio.compiler.pbs.PbsSdkNativeTransform;
import p.studio.compiler.pbs.PbsSdkSceneRef;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.PbsTypeSubstitution;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.ExprResult;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Kind;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TupleField;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

final class PbsFlowStructuralExpressionAnalyzer {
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

    PbsFlowStructuralExpressionAnalyzer(
            final PbsFlowTypeOps typeOps,
            final ExpressionAnalyzerDelegate expressionAnalyzerDelegate,
            final BlockAnalysisDelegate blockAnalysisDelegate) {
        this.typeOps = typeOps;
        this.expressionAnalyzerDelegate = expressionAnalyzerDelegate;
        this.blockAnalysisDelegate = blockAnalysisDelegate;
    }

    ExprResult analyze(final PbsAst.Expression expression, final PbsFlowExpressionContext context) {
        final var expectedType = context.expectedType();
        final var receiverType = context.receiverType();
        final var model = context.model();
        final var diagnostics = context.diagnostics();

        if (expression instanceof PbsAst.ArrayLiteralExpr literal) {
            final var array = requireArrayContext(expectedType, expression, context);
            for (var element : literal.elements()) {
                var actual = analyzeValueExpression(element, context, array.inner()).type();
                if (!typeOps.compatible(actual, array.inner()))
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARRAY_ELEMENT_TYPE",
                            "Array literal element does not match its contextual type",
                            element.span());
            }
            return ExprResult.type(array);
        }
        if (expression instanceof PbsAst.IndexExpr index) {
            final var receiver = analyzeValueExpression(index.receiver(), context, null).type();
            if (context.use() == PbsFlowSemanticSupport.ExprUse.ASSIGN_TARGET) {
                if (receiver.kind() == Kind.ROM_MAP)
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ROM_MAP_WRITE",
                            "ROM map entries are read-only",
                            index.span());
                if (receiver.kind() == Kind.ROM_ARRAY)
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ROM_ARRAY_WRITE",
                            "ROM array elements are read-only",
                            index.span());
            }
            if (receiver.kind() == Kind.ROM_TABLE) {
                if (context.use() == PbsFlowSemanticSupport.ExprUse.ASSIGN_TARGET)
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ROM_MAP_WRITE",
                            "ROM tables are read-only",
                            index.span());
                var type = model.romModels.tableKey(index.index());
                if (type == null) {
                    Diagnostics.error(
                            diagnostics,
                            "E_ROM_TABLE_KEY",
                            "Expected a nominal ROM type as table key",
                            index.index().span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.type(TypeView.optional(model.typeFrom(type)));
            }
            if (receiver.kind() == Kind.ROM_MAP) {
                var key = analyzeValueExpression(index.index(), context, TypeView.str()).type();
                if (!typeOps.compatible(key, TypeView.str()))
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_MAP_KEY_TYPE",
                            "ROM map lookup requires a str key",
                            index.index().span());
                return ExprResult.type(TypeView.optional(receiver.inner()));
            }
            if (model.isSdkMap(receiver)) {
                var read = model.structInfo(receiver).methods().get("_at").getFirst();
                var key =
                        analyzeValueExpression(index.index(), context, read.inputTypes().getFirst())
                                .type();
                if (!typeOps.compatible(key, read.inputTypes().getFirst()))
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_MAP_KEY_TYPE",
                            "Map key does not match its declared key type",
                            index.index().span());
                return ExprResult.type(read.outputType());
            }
            checkArrayIndex(index.index(), context);
            if (model.isSdkIndexedCollection(receiver)) {
                return ExprResult.type(
                        model.structInfo(receiver).methods().get("_at").getFirst().outputType());
            }
            if (receiver.kind() == Kind.ROM_ARRAY) return ExprResult.type(receiver.inner());
            if (receiver.kind() != Kind.ARRAY) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_ARRAY_RECEIVER",
                        "Indexing requires an array",
                        index.receiver().span());
                return ExprResult.type(TypeView.unknown());
            }
            return ExprResult.type(TypeView.optional(receiver.inner()));
        }
        if (expression instanceof PbsAst.NewExpr allocation
                && allocation.typeName().equals("rom_array")) {
            Diagnostics.error(
                    diagnostics,
                    "E_SEM_ROM_ARRAY_CONSTRUCTION",
                    "ROM arrays come from an asset",
                    allocation.span());
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.NewExpr allocation
                && (allocation.typeName().equals("rom_map")
                        || allocation.typeName().equals("rom_table"))) {
            Diagnostics.error(
                    diagnostics,
                    "E_SEM_ROM_MAP_CONSTRUCTION",
                    "ROM maps come from an asset",
                    allocation.span());
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.NewExpr allocation
                && allocation.typeName().equals("array")) {
            if (allocation.explicitType() != null) {
                PbsTypeSurfaceSemanticsValidator.validateTypeSurfaceRecursive(
                        List.of(allocation.explicitType()),
                        "array constructor",
                        receiverType != null,
                        diagnostics);
                validateConstructionType(allocation.explicitType(), context);
            }
            final var array =
                    allocation.explicitType() == null
                            ? requireArrayContext(expectedType, expression, context)
                            : typeOps.typeFromTypeRef(
                                    allocation.explicitType(), model, receiverType);
            if (expectedType != null && !typeOps.compatible(array, expectedType)) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_ARRAY_TYPE_MISMATCH",
                        "Array construction requires the exact expected element type",
                        allocation.span());
            }
            if (allocation.ctorName() != null || allocation.arguments().size() != 1) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_ARRAY_CONSTRUCTION",
                        "Use new array<T>(length), new array<>(length), or contextual new array(length)",
                        allocation.span());
            }
            for (var length : allocation.arguments()) checkArrayIndex(length, context);
            return ExprResult.type(array);
        }
        if (expression instanceof PbsAst.IntLiteralExpr literal) {
            if (expectedType != null && expectedType.kind() == Kind.LONG)
                return ExprResult.type(TypeView.longType());
            if (literal.value() < Integer.MIN_VALUE || literal.value() > Integer.MAX_VALUE) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_INTEGER_RANGE",
                        "Integer literal exceeds int range; use an explicit long context",
                        literal.span());
            }
            return ExprResult.type(TypeView.intType());
        }
        if (expression instanceof PbsAst.FloatLiteralExpr) {
            return ExprResult.type(TypeView.floatType());
        }
        if (expression instanceof PbsAst.BoundedLiteralExpr) {
            return ExprResult.type(TypeView.intType());
        }
        if (expression instanceof PbsAst.StringLiteralExpr) {
            return ExprResult.type(TypeView.str());
        }
        if (expression instanceof PbsAst.BoolLiteralExpr) {
            return ExprResult.type(TypeView.bool());
        }
        if (expression instanceof PbsAst.UnitExpr) {
            return ExprResult.type(TypeView.unit());
        }
        if (expression instanceof PbsAst.ThisExpr thisExpr) {
            if (receiverType == null) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_INVALID_THIS_CONTEXT.name(),
                        "pbs.semantic.E_SEM_INVALID_THIS_CONTEXT.19",
                        Map.of(),
                        "Invalid 'this' usage outside struct/service methods and constructors",
                        thisExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            return ExprResult.type(receiverType);
        }
        if (expression instanceof PbsAst.IdentifierExpr identifierExpr) {
            if ("assets".equals(identifierExpr.name()) && model.hasAssetNamespaceRoot()) {
                return ExprResult.type(TypeView.assetNamespace("assets"));
            }

            final var localType = context.scope().resolve(identifierExpr.name());
            if (localType != null) {
                return ExprResult.type(localType);
            }

            if (receiverType != null && receiverType.kind() == Kind.SERVICE) {
                var member =
                        model.constTypes.get(receiverType.name() + "." + identifierExpr.name());
                if (member != null) return ExprResult.type(member);
            }
            var bindingName = identifierExpr.authoredName();
            if (model.sourceBindings != null
                    && identifierExpr.span().getFileId().equals(model.authoredFileId)
                    && !model.sourceBindings.declarations().containsKey(bindingName)) {
                Diagnostics.error(
                        diagnostics,
                        context.scope().rejectUnknown
                                ? "E_SEM_CAPTURE_REQUIRED"
                                : "E_SEM_UNKNOWN_NAME",
                        "Unknown name: " + identifierExpr.name(),
                        identifierExpr.span());
                return ExprResult.type(TypeView.unknown());
            }

            if (model.sourceBindings != null
                    && identifierExpr.span().getFileId().equals(model.authoredFileId)
                    && model.sourceBindings.declarations().containsKey(bindingName)) {
                var declarations = model.sourceBindings.declarations().get(bindingName);
                var constants =
                        declarations.stream()
                                .filter(PbsAst.ConstDecl.class::isInstance)
                                .map(PbsAst.ConstDecl.class::cast)
                                .toList();
                if (constants.size() == 1 && constants.getFirst().explicitType() != null)
                    return ExprResult.type(model.typeFrom(constants.getFirst().explicitType()));
                var globals =
                        declarations.stream()
                                .filter(PbsAst.GlobalDecl.class::isInstance)
                                .map(PbsAst.GlobalDecl.class::cast)
                                .toList();
                if (globals.size() == 1 && globals.getFirst().explicitType() != null)
                    return ExprResult.type(model.typeFrom(globals.getFirst().explicitType()));
            }

            final var allowed =
                    model.sourceBindings == null
                                    || !identifierExpr
                                            .span()
                                            .getFileId()
                                            .equals(model.authoredFileId)
                            ? null
                            : model.sourceBindings.declarations().get(bindingName);
            final var serviceType =
                    allowed == null
                                    || allowed.stream()
                                            .anyMatch(d ->
                                                    d instanceof PbsAst.ServiceDecl
                                                            || d instanceof PbsAst.HostDecl)
                            ? model.serviceSingletons.get(identifierExpr.name())
                            : null;
            if (serviceType != null) {
                return ExprResult.type(serviceType);
            }
            final var constType =
                    allowed == null ? model.constTypes.get(identifierExpr.name()) : null;
            if (constType != null) {
                return ExprResult.type(constType);
            }

            final var globalType =
                    allowed == null ? model.globalTypes.get(identifierExpr.name()) : null;
            if (globalType != null) {
                return ExprResult.type(globalType);
            }

            var callables = model.topLevelCallables.get(identifierExpr.name());
            if (callables != null && allowed != null)
                callables =
                        callables.stream()
                                .filter(c ->
                                        allowed.stream()
                                                .anyMatch(d ->
                                                        d instanceof PbsAst.FunctionDecl
                                                                && d.span().equals(c.span())))
                                .toList();
            if (callables != null && !callables.isEmpty()) {
                if (context.use() == PbsFlowSemanticSupport.ExprUse.VALUE) {
                    var candidates =
                            callables.stream()
                                    .filter(f ->
                                            expectedType == null
                                                    || typeOps.compatible(
                                                            TypeView.function(
                                                                    "Fn",
                                                                    f.inputTypes(),
                                                                    f.outputType()),
                                                            expectedType))
                                    .toList();
                    if (candidates.size() == 1) {
                        var f = candidates.getFirst();
                        return ExprResult.type(
                                TypeView.function("Fn", f.inputTypes(), f.outputType()));
                    }
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_FN_REFERENCE",
                            "Function reference requires one compatible signature",
                            identifierExpr.span());
                    return ExprResult.type(TypeView.unknown());
                }
                return ExprResult.callables(callables, false);
            }

            if (model.enums.containsKey(identifierExpr.name())
                    && (allowed == null
                            || allowed.stream().anyMatch(PbsAst.EnumDecl.class::isInstance))) {
                return ExprResult.type(TypeView.typeRef(identifierExpr.name()));
            }

            if (model.knownBuiltinTypeNames.contains(identifierExpr.name())
                    && (allowed == null
                            || allowed.stream()
                                    .anyMatch(PbsAst.BuiltinTypeDecl.class::isInstance))) {
                return ExprResult.type(TypeView.typeRef(identifierExpr.name()));
            }

            if (context.scope().rejectUnknown)
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_CAPTURE_REQUIRED",
                        "Unknown binding or missing explicit capture: " + identifierExpr.name(),
                        identifierExpr.span());
            else
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_UNKNOWN_NAME",
                        "Unknown name: " + identifierExpr.name(),
                        identifierExpr.span());
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.GroupExpr groupExpr) {
            return expressionAnalyzerDelegate.analyze(groupExpr.expression(), context);
        }
        if (expression instanceof PbsAst.TupleExpr tupleExpr) {
            final var fields = new ArrayList<TupleField>(tupleExpr.items().size());
            int itemIndex = 0;
            for (final var item : tupleExpr.items()) {
                var fieldExpected =
                        expectedType != null
                                        && expectedType.kind() == Kind.TUPLE
                                        && itemIndex < expectedType.tupleFields().size()
                                ? expectedType.tupleFields().get(itemIndex).type()
                                : null;
                itemIndex++;
                final var value =
                        analyzeValueExpression(item.expression(), context, fieldExpected).type();
                fields.add(new TupleField(item.label(), value));
            }
            return ExprResult.type(TypeView.tuple(fields));
        }
        if (expression instanceof PbsAst.BlockExpr blockExpr) {
            return ExprResult.type(
                    blockAnalysisDelegate.analyze(
                            blockExpr.block(), context, context.valueContext()));
        }
        if (expression instanceof PbsAst.UnaryExpr unaryExpr) {
            final var operand =
                    analyzeValueExpression(unaryExpr.expression(), context, expectedType).type();
            if ("!".equals(unaryExpr.operator()) || "not".equals(unaryExpr.operator())) {
                return ExprResult.type(TypeView.bool());
            }
            if ("-".equals(unaryExpr.operator())
                    && (typeOps.isInt(operand)
                            || operand.kind() == Kind.LONG
                            || typeOps.isFloat(operand))) {
                return ExprResult.type(operand);
            }
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.BinaryExpr binaryExpr) {
            final var left =
                    analyzeValueExpression(
                                    binaryExpr.left(),
                                    context,
                                    expectedType != null && expectedType.kind() == Kind.LONG
                                            ? expectedType
                                            : null)
                            .type();
            final var right =
                    analyzeValueExpression(
                                    binaryExpr.right(),
                                    context,
                                    expectedType != null && expectedType.kind() == Kind.LONG
                                            ? expectedType
                                            : null)
                            .type();
            if ((left.kind() == Kind.LONG || right.kind() == Kind.LONG)
                    && left.kind() != right.kind()
                    && left.kind() != Kind.UNKNOWN
                    && right.kind() != Kind.UNKNOWN) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_NUMERIC_TYPE_MISMATCH",
                        "Mixed numeric types require an explicit as conversion",
                        binaryExpr.span());
            }
            return ExprResult.type(typeOps.inferBinaryResult(binaryExpr.operator(), left, right));
        }
        if (expression instanceof PbsAst.NoneExpr noneExpr) {
            if (expectedType == null || expectedType.kind() != Kind.OPTIONAL) {
                diagnostics.error(
                        PbsSemanticsErrors.E_SEM_NONE_WITHOUT_EXPECTED_OPTIONAL.name(),
                        "pbs.E_SEM_NONE_WITHOUT_EXPECTED_OPTIONAL",
                        Map.of(),
                        "'none' requires an expected optional type context",
                        noneExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            return ExprResult.type(expectedType);
        }
        if (expression instanceof PbsAst.SomeExpr someExpr) {
            final var payloadExpected =
                    expectedType != null && expectedType.kind() == Kind.OPTIONAL
                            ? expectedType.inner()
                            : null;
            final var payload =
                    analyzeValueExpression(someExpr.value(), context, payloadExpected).type();
            return ExprResult.type(
                    TypeView.optional(payloadExpected == null ? payload : payloadExpected));
        }
        if (expression instanceof PbsAst.NewExpr newExpr) {
            if (model.sourceBindings != null
                    && newExpr.typeNameSpan().getFileId().equals(model.authoredFileId)
                    && model
                            .sourceBindings
                            .declarations()
                            .getOrDefault(newExpr.authoredTypeName(), List.of())
                            .stream()
                            .noneMatch(d ->
                                    d instanceof PbsAst.StructDecl
                                            || d instanceof PbsAst.BuiltinTypeDecl)) {
                reportUnresolvedConstruction(newExpr, model, diagnostics);
                for (var argument : newExpr.arguments())
                    analyzeValueExpression(argument, context, null);
                return ExprResult.type(TypeView.unknown());
            }
            var declaredType =
                    model.contractTypes.declaration(
                            PbsAst.TypeRef.simple(newExpr.typeName(), newExpr.span()));
            boolean inferredConstruction = false;
            if (declaredType == null && expectedType != null && expectedType.sourceType() != null) {
                var expectedDeclaration =
                        model.contractTypes.declaration(expectedType.sourceType());
                if (expectedDeclaration instanceof PbsAst.StructDecl specialized
                        && specialized.applicationOrigin() != null
                        && specialized.applicationOrigin().declaration()
                                instanceof PbsAst.StructDecl template) {
                    boolean matches =
                            model.sourceBindings == null
                                    ? template.name().equals(newExpr.authoredTypeName())
                                            && template.span()
                                                    .getFileId()
                                                    .equals(newExpr.typeNameSpan().getFileId())
                                    : model
                                            .sourceBindings
                                            .declarations()
                                            .getOrDefault(newExpr.authoredTypeName(), List.of())
                                            .stream()
                                            .anyMatch(d -> d.span().equals(template.span()));
                    if (matches) {
                        declaredType = specialized;
                        inferredConstruction = true;
                    }
                }
            }
            if (declaredType == null && !model.structs.containsKey(newExpr.typeName())) {
                reportUnresolvedConstruction(newExpr, model, diagnostics);
                for (var argument : newExpr.arguments())
                    analyzeValueExpression(argument, context, null);
                return ExprResult.type(TypeView.unknown());
            }
            if (PbsSdkSceneRef.isReference(declaredType)) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_OPAQUE_BUILTIN_CONSTRUCTION",
                        "Scene references are issued by the runtime",
                        newExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            if (PbsStdlibConstruction.factoryOnly(declaredType)
                    && !model.allowedFactoryOrigins.contains(declaredType.span())) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_STDLIB_FACTORY_ONLY",
                        "Construct this stdlib type through its public factory",
                        newExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            if (PbsSdkMemcard.isBuffer(
                    model.contractTypes.declaration(
                            PbsAst.TypeRef.simple(newExpr.typeName(), newExpr.span())))) {
                if (newExpr.arguments().size() != 1
                        || newExpr.ctorName() != null && !newExpr.ctorName().equals("make")) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_MEMCARD_BUFFER_CONSTRUCTOR",
                            "MemcardBuffer requires exactly one int capacity",
                            newExpr.span());
                } else {
                    var capacity =
                            analyzeValueExpression(
                                            newExpr.arguments().getFirst(),
                                            context,
                                            TypeView.intType())
                                    .type();
                    if (!typeOps.compatible(capacity, TypeView.intType()))
                        Diagnostics.error(
                                diagnostics,
                                "E_SEM_MEMCARD_BUFFER_CONSTRUCTOR",
                                "MemcardBuffer capacity must be int",
                                newExpr.span());
                }
                return ExprResult.type(
                        typeOps.typeFromTypeRef(
                                PbsAst.TypeRef.simple(newExpr.typeName(), newExpr.span()),
                                model,
                                null));
            }
            // Fieldless builtins are opaque provider references, not source constructors.
            if (model.isOpaqueBuiltin(TypeView.struct(newExpr.typeName()))) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_OPAQUE_BUILTIN_CONSTRUCTION",
                        "Opaque builtin must be created by its provider operation",
                        newExpr.span());
                return ExprResult.type(TypeView.unknown());
            }
            if (declaredType instanceof PbsAst.StructDecl struct
                    && newExpr.ctorName() != null
                    && struct.ctors().stream()
                            .noneMatch(c -> c.name().equals(newExpr.ctorName()))) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_UNKNOWN_NAME",
                        "Unknown constructor: " + newExpr.ctorName(),
                        newExpr.span());
            }
            if (declaredType instanceof PbsAst.StructDecl struct && newExpr.ctorName() == null) {
                boolean defaultConstruction =
                        newExpr.arguments().isEmpty()
                                && PbsFieldDefaults.canConstructWithoutArguments(struct);
                boolean nativeArena = PbsSdkNativeTransform.isArena(struct);
                boolean nativeArenaConstruction =
                        nativeArena && newExpr.arguments().size() == struct.fields().size() - 7;
                boolean nativeLiveBehaviour = PbsSdkNativeTransform.isLiveBehaviour(struct);
                boolean nativeLiveBehaviourConstruction =
                        nativeLiveBehaviour
                                && newExpr.arguments().size() == struct.fields().size() - 1;
                boolean nativeLiveScene = PbsSdkNativeTransform.isLiveScene(struct);
                boolean nativeLiveSceneConstruction =
                        nativeLiveScene && newExpr.arguments().size() == struct.fields().size() - 4;
                if (nativeArena && !nativeArenaConstruction
                        || nativeLiveScene && !nativeLiveSceneConstruction
                        || nativeLiveBehaviour && !nativeLiveBehaviourConstruction
                        || !nativeArena
                                && !nativeLiveScene
                                && !nativeLiveBehaviour
                                && !defaultConstruction
                                && newExpr.arguments().size() != struct.fields().size()) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_STRUCT_CONSTRUCTION_ARITY",
                            "Struct construction requires all fields or public mutable defaults for every field",
                            newExpr.span());
                }
                int count = Math.min(newExpr.arguments().size(), struct.fields().size());
                for (int i = 0; i < count; i++) {
                    var field = struct.fields().get(i);
                    var fieldType =
                            PbsTypeSubstitution.replaceSelf(field.typeRef(), newExpr.typeName());
                    var expected = typeOps.typeFromTypeRef(fieldType, model, null);
                    var argument = newExpr.arguments().get(i);
                    var actual = analyzeValueExpression(argument, context, expected).type();
                    if (!typeOps.compatible(actual, expected))
                        Diagnostics.error(
                                diagnostics,
                                "E_SEM_STRUCT_FIELD_TYPE",
                                "Constructor argument does not match field '" + field.name() + "'",
                                argument.span());
                }
                for (int i = count; i < newExpr.arguments().size(); i++) {
                    analyzeValueExpression(newExpr.arguments().get(i), context, null);
                }
            } else {
                List<PbsAst.TypeRef> argumentTypes = List.of();
                if (declaredType instanceof PbsAst.BuiltinTypeDecl builtin
                        && newExpr.ctorName() == null)
                    argumentTypes =
                            builtin.fields().stream()
                                    .map(PbsAst.BuiltinFieldDecl::typeRef)
                                    .toList();
                else if (declaredType instanceof PbsAst.StructDecl struct
                        && newExpr.ctorName() != null) {
                    var ctors =
                            struct.ctors().stream()
                                    .filter(c ->
                                            c.name().equals(newExpr.ctorName())
                                                    && c.parameters().size()
                                                            == newExpr.arguments().size())
                                    .toList();
                    if (ctors.size() == 1)
                        argumentTypes =
                                ctors.getFirst().parameters().stream()
                                        .map(PbsAst.Parameter::typeRef)
                                        .toList();
                }
                for (int i = 0; i < newExpr.arguments().size(); i++) {
                    var expected =
                            i < argumentTypes.size()
                                    ? typeOps.typeFromTypeRef(
                                            PbsTypeSubstitution.replaceSelf(
                                                    argumentTypes.get(i), newExpr.typeName()),
                                            model,
                                            null)
                                    : null;
                    analyzeValueExpression(newExpr.arguments().get(i), context, expected);
                }
            }
            if (inferredConstruction) return ExprResult.type(expectedType);
            if (model.structs.containsKey(newExpr.typeName())) {
                return ExprResult.type(
                        typeOps.typeFromTypeRef(
                                PbsAst.TypeRef.simple(newExpr.typeName(), newExpr.span()),
                                model,
                                null));
            }
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.AsExpr asExpr) {
            final var source = analyzeValueExpression(asExpr.expression(), context, null).type();
            if ("int".equals(asExpr.contractName())
                    || "long".equals(asExpr.contractName())
                    || "float".equals(asExpr.contractName())) {
                if (source.kind() != Kind.INT
                        && source.kind() != Kind.LONG
                        && source.kind() != Kind.FLOAT
                        && source.kind() != Kind.UNKNOWN) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_NUMERIC_TYPE_MISMATCH",
                            "Numeric conversion requires a numeric operand",
                            asExpr.span());
                }
                return ExprResult.type(
                        typeOps.typeFromTypeRef(
                                PbsAst.TypeRef.simple(asExpr.contractName(), asExpr.span()),
                                model,
                                null));
            }
            if (model.contractTypes.isContract(asExpr.contractType())) {
                if (model.isOpaqueBuiltin(source)) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_OPAQUE_BUILTIN_TYPE_MISMATCH",
                            "Opaque builtin references cannot adapt to contracts",
                            asExpr.span());
                }
                var target = model.contractView(asExpr.contractType());
                if (source.kind() != Kind.CONTRACT && !typeOps.compatible(source, target))
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_CONTRACT_COERCION",
                            "Source does not supply the selected contract implementation",
                            asExpr.span());
                return ExprResult.type(target);
            }
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.OkExpr okExpr) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_FLOW_INVALID_POSITION.name(),
                    "pbs.semantic.E_SEM_RESULT_FLOW_INVALID_POSITION.26",
                    Map.of(),
                    "'ok(...)' is only allowed in result return flow and handle arm terminals",
                    okExpr.span());
            analyzeValueExpression(okExpr.value(), context, null);
            return ExprResult.type(TypeView.unknown());
        }
        if (expression instanceof PbsAst.ErrExpr errExpr) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_RESULT_FLOW_INVALID_POSITION.name(),
                    "pbs.semantic.E_SEM_RESULT_FLOW_INVALID_POSITION.24",
                    Map.of(),
                    "'err(...)' is only allowed in result return flow and handle arm terminals",
                    errExpr.span());
            return ExprResult.type(TypeView.unknown());
        }

        return null;
    }

    private void validateConstructionType(PbsAst.TypeRef type, PbsFlowExpressionContext context) {
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE
                && typeOps.typeFromTypeRef(type, context.model(), context.receiverType()).kind()
                        == Kind.UNKNOWN) {
            Diagnostics.error(
                    context.diagnostics(),
                    "E_SEM_ARRAY_ELEMENT_TYPE",
                    "Unknown array element type: " + type.name(),
                    type.span());
        }
        if (type.inner() != null) validateConstructionType(type.inner(), context);
        for (var field : type.fields()) validateConstructionType(field.typeRef(), context);
    }

    private TypeView requireArrayContext(
            TypeView expected, PbsAst.Expression expression, PbsFlowExpressionContext context) {
        if (expected != null && expected.kind() == Kind.ARRAY) return expected;
        Diagnostics.error(
                context.diagnostics(),
                "E_SEM_ARRAY_CONTEXT_REQUIRED",
                "Array construction and literals require an expected array type",
                expression.span());
        return TypeView.array(TypeView.unknown());
    }

    private void checkArrayIndex(PbsAst.Expression expression, PbsFlowExpressionContext context) {
        final var type =
                analyzeValueExpression(
                                expression,
                                context,
                                expression instanceof PbsAst.IntLiteralExpr
                                        ? TypeView.longType()
                                        : null)
                        .type();
        if (type.kind() != Kind.INT && type.kind() != Kind.LONG && type.kind() != Kind.UNKNOWN)
            Diagnostics.error(
                    context.diagnostics(),
                    "E_SEM_ARRAY_INDEX_TYPE",
                    "Array index and length require int or long",
                    expression.span());
    }

    private static void reportUnresolvedConstruction(
            PbsAst.NewExpr expression,
            PbsFlowSemanticSupport.Model model,
            DiagnosticSink diagnostics) {
        var occurrence = PbsRejectedTypeOccurrence.of(expression.typeNameSpan());
        if (occurrence == null || !model.rejectedTypes.contains(occurrence))
            Diagnostics.error(
                    diagnostics,
                    "E_SEM_UNKNOWN_NAME",
                    "Unknown type: " + expression.authoredTypeName(),
                    expression.typeNameSpan());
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
