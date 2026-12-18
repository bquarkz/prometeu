package p.studio.compiler.models;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.IntrinsicId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.IntrinsicReference;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

class IRBackendExecutableContractTest {
    @Test
    void registryAggregationRemapsImplementationCallablesWithoutChangingTypeIdentity() {
        var owner = new IRRegistry.TypeRef("shared:owner");
        var trait = new IRRegistry.TypeRef("shared:trait");
        var types =
                ReadOnlyList.from(
                        new IRRegistry.TypeDeclaration(owner, "Owner", new IRRegistry.Struct(null)),
                        new IRRegistry.TypeDeclaration(trait, "Trait", new IRRegistry.Trait(null)));
        var aggregator = IRBackend.aggregator();
        for (int file = 0; file < 2; file++) {
            var registry =
                    new IRRegistry(
                            types,
                            ReadOnlyList.from(
                                    new IRRegistry.Implementation(
                                            "implementation:" + file,
                                            owner,
                                            trait,
                                            ReadOnlyList.from(new CallableId(0)))));
            aggregator.merge(
                    new IRBackendFile(
                            new FileId(file),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            ReadOnlyList.from(
                                    new CallableSignatureRef("method" + file, 0, "() -> unit")),
                            null,
                            null,
                            registry));
        }
        var registry = aggregator.emit().getRegistry();
        assertEquals(
                4,
                registry.types().size()); // Linking, not aggregation, canonicalizes declarations.
        assertEquals(registry.types().get(0), registry.types().get(2));
        assertEquals(new CallableId(0), registry.implementations().get(0).methods().getFirst());
        assertEquals(new CallableId(1), registry.implementations().get(1).methods().getFirst());
        assertEquals(owner, registry.implementations().get(1).owner());
    }

    private static final String FORBIDDEN_PBS_PACKAGE = "p.studio.compiler.pbs";
    private static final Set<Class<?>> AUDITED_SUPPORT_TYPES =
            Set.of(
                    FileId.class,
                    ModuleId.class,
                    CallableId.class,
                    IntrinsicId.class,
                    Span.class,
                    ModuleReference.class,
                    CallableSignatureRef.class,
                    IntrinsicReference.class,
                    ReadOnlyList.class,
                    String.class,
                    Integer.class,
                    Long.class,
                    Boolean.class);
    private static final List<Class<?>> PUBLIC_CONTRACT_TYPES =
            List.of(
                    IRRomAsset.class,
                    IRRomAsset.StringField.class,
                    IRRegistry.class,
                    IRRegistryInstruction.class,
                    IRRegistryInstruction.Kind.class,
                    IRRegistry.TypeRef.class,
                    IRRegistry.TypeDeclaration.class,
                    IRRegistry.TypeBody.class,
                    IRRegistry.Builtin.class,
                    IRRegistry.Struct.class,
                    IRRegistry.Array.class,
                    IRRegistry.Trait.class,
                    IRRegistry.Fn.class,
                    IRRegistry.NamedType.class,
                    IRRegistry.Signature.class,
                    IRRegistry.Method.class,
                    IRRegistry.Implementation.class,
                    IRRegistry.Role.class,
                    IRRegistry.FunctionMetadata.class,
                    IRBackend.class,
                    IRBackend.IRBackendAggregator.class,
                    IRBackendReader.class,
                    IRBackendFile.class,
                    IRBackendExecutableFunction.class,
                    IRBackendExecutableFunction.Instruction.class,
                    IRBackendExecutableFunction.InstructionKind.class,
                    IRBackendExecutableFunction.HostCallMetadata.class,
                    IRBackendExecutableFunction.IntrinsicCallMetadata.class,
                    IRFunction.class,
                    IRSyntheticFunction.class,
                    IRSyntheticCallableKind.class,
                    IRSyntheticOrigin.class,
                    IRGlobal.class,
                    IRGlobalOrigin.class,
                    IRGlobalVisibility.class,
                    IRHiddenGlobalKind.class,
                    IRLifecycleDeclaration.class,
                    IRLifecycleModuleDeclaration.class,
                    IRLifecycleFileDeclaration.class,
                    IRLifecycleCallableReference.class,
                    IRLifecycleCallableRole.class,
                    IRReservedMetadata.class,
                    IRReservedMetadata.HostMethodBinding.class,
                    IRReservedMetadata.BuiltinTypeSurface.class,
                    IRReservedMetadata.BuiltinFieldSurface.class,
                    IRReservedMetadata.IntrinsicSurface.class,
                    IRReservedMetadata.BuiltinConstSurface.class);

    @Test
    void publicIRBackendContractAuditMustCoverAllModelTypes() {
        final var expectedTopLevelModelTypes =
                Set.of(
                        IRBackend.class,
                        IRBackendReader.class,
                        IRBackendFile.class,
                        IRBackendExecutableFunction.class,
                        IRFunction.class,
                        IRGlobal.class,
                        IRGlobalOrigin.class,
                        IRGlobalVisibility.class,
                        IRHiddenGlobalKind.class,
                        IRReservedMetadata.class,
                        IRSyntheticCallableKind.class,
                        IRSyntheticFunction.class,
                        IRSyntheticOrigin.class,
                        IRLifecycleDeclaration.class,
                        IRLifecycleModuleDeclaration.class,
                        IRLifecycleFileDeclaration.class,
                        IRLifecycleCallableReference.class,
                        IRLifecycleCallableRole.class);

        assertTrue(
                PUBLIC_CONTRACT_TYPES.containsAll(expectedTopLevelModelTypes),
                "public IRBackend contract audit must cover every top-level handoff model type");
        assertTrue(
                PUBLIC_CONTRACT_TYPES.contains(IRBackendExecutableFunction.Instruction.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRBackendExecutableFunction.HostCallMetadata.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRBackendExecutableFunction.IntrinsicCallMetadata.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRReservedMetadata.HostMethodBinding.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRReservedMetadata.BuiltinTypeSurface.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRReservedMetadata.BuiltinFieldSurface.class)
                        && PUBLIC_CONTRACT_TYPES.contains(IRReservedMetadata.IntrinsicSurface.class)
                        && PUBLIC_CONTRACT_TYPES.contains(
                                IRReservedMetadata.BuiltinConstSurface.class),
                "public IRBackend contract audit must cover nested handoff value types");
    }

    @Test
    void publicIRBackendContractAuditMustClassifyAllowedSupportTypes() {
        assertTrue(
                AUDITED_SUPPORT_TYPES.containsAll(
                        Set.of(FileId.class, ModuleId.class, CallableId.class, IntrinsicId.class)),
                "table-scoped ids are audited as explicit handoff identifiers");
        assertTrue(
                AUDITED_SUPPORT_TYPES.contains(Span.class),
                "Span is audited as source attribution data");
        assertTrue(
                AUDITED_SUPPORT_TYPES.containsAll(
                        Set.of(
                                ModuleReference.class,
                                CallableSignatureRef.class,
                                IntrinsicReference.class)),
                "source table references are audited as ordered table values");
        assertTrue(
                AUDITED_SUPPORT_TYPES.contains(ReadOnlyList.class),
                "ReadOnlyList is audited as the ordered collection contract");
    }

    @Test
    void publicIRBackendContractMustUseExplicitIdsOrStableKeysForKnownReferences() {
        assertEquals(
                ModuleId.class, recordComponentType(IRBackendExecutableFunction.class, "moduleId"));
        assertEquals(
                CallableId.class,
                recordComponentType(IRBackendExecutableFunction.class, "callableId"));
        assertEquals(
                ModuleId.class,
                recordComponentType(
                        IRBackendExecutableFunction.Instruction.class, "calleeModuleId"));
        assertEquals(
                CallableId.class,
                recordComponentType(
                        IRBackendExecutableFunction.Instruction.class, "calleeCallableId"));
        assertEquals(
                IntrinsicId.class,
                recordComponentType(
                        IRBackendExecutableFunction.IntrinsicCallMetadata.class, "intrinsicId"));

        assertEquals(FileId.class, recordComponentType(IRBackendFile.class, "fileId"));
        assertEquals(FileId.class, recordComponentType(IRFunction.class, "fileId"));
        assertEquals(FileId.class, recordComponentType(IRGlobal.class, "fileId"));
        assertEquals(ModuleId.class, recordComponentType(IRGlobal.class, "moduleId"));
        assertEquals(FileId.class, recordComponentType(IRGlobalOrigin.class, "derivedFromFile"));
        assertEquals(
                ModuleId.class, recordComponentType(IRGlobalOrigin.class, "derivedFromModule"));
        assertEquals(FileId.class, recordComponentType(IRSyntheticOrigin.class, "fileId"));
        assertEquals(ModuleId.class, recordComponentType(IRSyntheticFunction.class, "moduleId"));

        assertEquals(
                ModuleId.class,
                recordComponentType(IRLifecycleModuleDeclaration.class, "moduleId"));
        assertEquals(
                ModuleId.class, recordComponentType(IRLifecycleFileDeclaration.class, "moduleId"));
        assertEquals(FileId.class, recordComponentType(IRLifecycleFileDeclaration.class, "fileId"));
        assertEquals(
                ModuleId.class,
                recordComponentType(IRLifecycleCallableReference.class, "moduleId"));
        assertEquals(
                FileId.class, recordComponentType(IRLifecycleCallableReference.class, "fileId"));
        assertEquals(
                CallableId.class,
                recordComponentType(IRLifecycleCallableReference.class, "callableId"));
        assertEquals(Span.class, recordComponentType(IRLifecycleCallableReference.class, "origin"));

        assertEquals(String.class, recordComponentType(ModuleReference.class, "project"));
        assertEquals(String.class, recordComponentType(CallableSignatureRef.class, "callableName"));
        assertEquals(String.class, recordComponentType(IntrinsicReference.class, "canonicalName"));
    }

    @Test
    void publicIRBackendContractMustNotExposePbsTypes() {
        final var violations = new ArrayList<String>();

        for (final var contractType : PUBLIC_CONTRACT_TYPES) {
            inspectType(contractType.getName(), contractType, violations);
            for (final var field : contractType.getFields()) {
                inspectType(
                        contractType.getName() + "#" + field.getName(),
                        field.getGenericType(),
                        violations);
            }
            for (final var constructor : contractType.getConstructors()) {
                for (final var parameterType : constructor.getGenericParameterTypes()) {
                    inspectType(contractType.getName() + "#<init>", parameterType, violations);
                }
            }
            for (final var method : contractType.getMethods()) {
                if (method.getDeclaringClass().equals(Object.class)
                        || !Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                inspectType(
                        contractType.getName() + "#" + method.getName(),
                        method.getGenericReturnType(),
                        violations);
                for (final var parameterType : method.getGenericParameterTypes()) {
                    inspectType(
                            contractType.getName() + "#" + method.getName(),
                            parameterType,
                            violations);
                }
            }
            if (contractType.isRecord()) {
                for (final var component : contractType.getRecordComponents()) {
                    inspectType(
                            contractType.getName() + "#" + component.getName(),
                            component.getGenericType(),
                            violations);
                }
            }
        }

        assertTrue(
                violations.isEmpty(),
                "public IRBackend contract must not expose PBS frontend types: " + violations);
    }

    @Test
    void publicIRBackendContractMustExposeOnlySerializableShapes() {
        final var violations = new ArrayList<String>();

        for (final var contractType : PUBLIC_CONTRACT_TYPES) {
            inspectSerializableContractType(contractType.getName(), contractType, violations);
            for (final var field : contractType.getFields()) {
                inspectSerializableContractType(
                        contractType.getName() + "#" + field.getName(),
                        field.getGenericType(),
                        violations);
            }
            for (final var constructor : contractType.getConstructors()) {
                for (final var parameterType : constructor.getGenericParameterTypes()) {
                    inspectSerializableContractType(
                            contractType.getName() + "#<init>", parameterType, violations);
                }
            }
            for (final var method : contractType.getMethods()) {
                if (method.getDeclaringClass().equals(Object.class)
                        || !Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                inspectSerializableContractType(
                        contractType.getName() + "#" + method.getName(),
                        method.getGenericReturnType(),
                        violations);
                for (final var parameterType : method.getGenericParameterTypes()) {
                    inspectSerializableContractType(
                            contractType.getName() + "#" + method.getName(),
                            parameterType,
                            violations);
                }
            }
            if (contractType.isRecord()) {
                for (final var component : contractType.getRecordComponents()) {
                    inspectSerializableContractType(
                            contractType.getName() + "#" + component.getName(),
                            component.getGenericType(),
                            violations);
                }
            }
        }

        assertTrue(
                violations.isEmpty(),
                "public IRBackend contract must expose only serializable-by-design shapes: "
                        + violations);
    }

    @Test
    void semanticFactsMustSnapshotImmutableJsonWithDeterministicObjectOrder() {
        final var nested = new LinkedHashMap<String, Object>();
        nested.put("z", null);
        nested.put("a", 1);
        final var array = new ArrayList<>(List.of("second", "first", nested));
        final var facts = new LinkedHashMap<String, Object>();
        facts.put("z", nested);
        facts.put("array", array);
        facts.put("a", true);

        final var function = functionWithSemanticFacts(facts);
        final var snapshot = function.semanticFacts();
        assertEquals(List.of("a", "array", "z"), new ArrayList<>(snapshot.keySet()));
        final var nestedSnapshot = (Map<?, ?>) snapshot.get("z");
        assertEquals(List.of("a", "z"), new ArrayList<>(nestedSnapshot.keySet()));
        final var arraySnapshot = (List<?>) snapshot.get("array");
        assertEquals(List.of("second", "first"), arraySnapshot.subList(0, 2));
        assertEquals(
                List.of("a", "z"), new ArrayList<>(((Map<?, ?>) arraySnapshot.get(2)).keySet()));
        assertTrue(nestedSnapshot.containsKey("z"));
        assertNull(nestedSnapshot.get("z"));

        final var reordered = new LinkedHashMap<String, Object>();
        reordered.put("a", true);
        reordered.put("array", array);
        reordered.put("z", new LinkedHashMap<>(nested.reversed()));
        assertEquals(
                snapshot.toString(),
                functionWithSemanticFacts(reordered).semanticFacts().toString());

        facts.clear();
        nested.clear();
        array.clear();
        assertEquals(3, snapshot.size());
        assertEquals(2, nestedSnapshot.size());
        assertEquals(3, arraySnapshot.size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("new", 2));
        assertThrows(UnsupportedOperationException.class, nestedSnapshot::clear);
        assertThrows(UnsupportedOperationException.class, arraySnapshot::clear);
        assertThrows(
                UnsupportedOperationException.class, ((Map<?, ?>) arraySnapshot.get(2))::clear);
        assertTrue(functionWithSemanticFacts(null).semanticFacts().isEmpty());
    }

    @Test
    void semanticFactsMustRejectLiveObjectsAndUnorderedArrays() {
        for (final var value :
                List.of(
                        new Object(),
                        (Runnable) () -> {},
                        Set.of("unordered"),
                        Map.of(1, "bad key"))) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> functionWithSemanticFacts(Map.of("fact", value)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> functionWithSemanticFacts(Map.of("array", List.of(value))));
        }
    }

    private static IRBackendExecutableFunction functionWithSemanticFacts(
            Map<String, Object> facts) {
        return new IRBackendExecutableFunction(
                new FileId(0),
                ModuleId.none(),
                "main",
                new CallableId(0),
                0,
                0,
                0,
                0,
                0,
                0,
                ReadOnlyList.empty(),
                Span.none(),
                IRRegistry.FunctionMetadata.empty(),
                facts);
    }

    @Test
    void callInstructionMustRequireCategorySpecificMetadata() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                Span.none()));

        final var callFunc =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                        ModuleId.none(),
                        "foo",
                        new CallableId(7),
                        null,
                        null,
                        Span.none());
        assertEquals(IRBackendExecutableFunction.InstructionKind.CALL_FUNC, callFunc.kind());
    }

    @Test
    void functionContractMustRejectInvalidSlotAndSpanBounds() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new IRBackendExecutableFunction(
                                new FileId(1),
                                "main",
                                new CallableId(1),
                                10,
                                5,
                                0,
                                0,
                                0,
                                1,
                                ReadOnlyList.empty(),
                                Span.none()));

        final var thrown =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        "main",
                                        new CallableId(1),
                                        0,
                                        10,
                                        0,
                                        0,
                                        2,
                                        1,
                                        ReadOnlyList.empty(),
                                        Span.none()));
        assertTrue(thrown.getMessage().contains("maxStackSlots"));
    }

    @Test
    void instructionContractMustRejectMixedMetadataKinds() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                ModuleId.none(),
                                "foo",
                                new CallableId(1),
                                new IRBackendExecutableFunction.HostCallMetadata(
                                        "gfx", "draw", 1, 0, 0),
                                null,
                                Span.none()));

        assertThrows(
                IllegalArgumentException.class,
                () -> new IRBackendExecutableFunction.HostCallMetadata("gfx", "draw", 1, -1, 0));
    }

    @Test
    void jumpAndLabelContractMustRequireNames() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.LABEL,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                null,
                                null,
                                Span.none()));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.JMP,
                                ModuleId.none(),
                                "",
                                null,
                                null,
                                null,
                                "",
                                "",
                                null,
                                null,
                                Span.none()));
    }

    @Test
    void aggregatorMustPreserveExecutableFunctionOrderDeterministically() {
        final var fileA =
                new IRBackendFile(
                        new FileId(1),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        "entry",
                                        new CallableId(0),
                                        0,
                                        10,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .HALT,
                                                        "",
                                                        null,
                                                        null,
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("entry", 0, "() -> unit")),
                        ReadOnlyList.empty());
        final var fileB =
                new IRBackendFile(
                        new FileId(2),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(2),
                                        "aux",
                                        new CallableId(0),
                                        11,
                                        20,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("aux", 0, "() -> unit")),
                        ReadOnlyList.empty());

        final var aggregator = IRBackend.aggregator();
        aggregator.merge(fileA);
        aggregator.merge(fileB);
        final var backend = aggregator.emit();

        assertEquals(2, backend.getExecutableFunctions().size());
        assertEquals("main", backend.getEntryPointCallableName());
        assertEquals("entry", backend.getExecutableFunctions().get(0).callableName());
        assertEquals("aux", backend.getExecutableFunctions().get(1).callableName());
        assertEquals(2, backend.getCallableSignatures().size());
    }

    @Test
    void aggregatorMustEmitConfiguredEntrypointCallableName() {
        final var aggregator = IRBackend.aggregator();
        aggregator.entryPointCallableName("frame");

        final var backend = aggregator.emit();
        assertEquals("frame", backend.getEntryPointCallableName());
        assertTrue(backend.getEntryPointModuleId().isNone());
    }

    @Test
    void aggregatorMustEmitConfiguredEntrypointModuleId() {
        final var aggregator = IRBackend.aggregator();
        aggregator.entryPointCallableName("frame");
        aggregator.entryPointModuleId(new ModuleId(3));

        final var backend = aggregator.emit();
        assertEquals("frame", backend.getEntryPointCallableName());
        assertEquals(3, backend.getEntryPointModuleId().getIndex());
    }

    @Test
    void aggregatorMustReindexIntrinsicsToBuildGlobalPool() {
        final var fileA =
                new IRBackendFile(
                        new FileId(1),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        "entry",
                                        new CallableId(0),
                                        0,
                                        10,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .CALL_INTRINSIC,
                                                        "",
                                                        null,
                                                        new IRBackendExecutableFunction
                                                                .IntrinsicCallMetadata(
                                                                "core.color.pack",
                                                                1,
                                                                new IntrinsicId(0)),
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("entry", 0, "() -> unit")),
                        ReadOnlyList.from(new IntrinsicReference("core.color.pack", 1)));
        final var fileB =
                new IRBackendFile(
                        new FileId(2),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(2),
                                        "aux",
                                        new CallableId(0),
                                        11,
                                        20,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .CALL_INTRINSIC,
                                                        "",
                                                        null,
                                                        new IRBackendExecutableFunction
                                                                .IntrinsicCallMetadata(
                                                                "core.color.pack",
                                                                1,
                                                                new IntrinsicId(0)),
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("aux", 0, "() -> unit")),
                        ReadOnlyList.from(new IntrinsicReference("core.color.pack", 1)));

        final var aggregator = IRBackend.aggregator();
        aggregator.merge(fileA);
        aggregator.merge(fileB);
        final var backend = aggregator.emit();

        final var firstIntrinsicId =
                backend.getExecutableFunctions()
                        .get(0)
                        .instructions()
                        .getFirst()
                        .intrinsicCall()
                        .intrinsicId();
        final var secondIntrinsicId =
                backend.getExecutableFunctions()
                        .get(1)
                        .instructions()
                        .getFirst()
                        .intrinsicCall()
                        .intrinsicId();
        assertEquals(1, backend.getIntrinsicPool().size());
        assertEquals(firstIntrinsicId, secondIntrinsicId);
        assertEquals("core.color.pack", backend.getIntrinsicPool().getFirst().canonicalName());
    }

    @Test
    void aggregatorMustPreserveExecutableSourceAttribution() {
        final var instructionSpan = new Span(new FileId(7), 21, 34);
        final var functionSpan = new Span(new FileId(7), 10, 40);
        final var file =
                new IRBackendFile(
                        new FileId(7),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(7),
                                        "main",
                                        new CallableId(0),
                                        10,
                                        40,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        instructionSpan)),
                                        functionSpan)),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("main", 0, "() -> unit")),
                        ReadOnlyList.empty());

        final var aggregator = IRBackend.aggregator();
        aggregator.merge(file);
        final var backend = aggregator.emit();
        final var executable = backend.getExecutableFunctions().getFirst();
        final var emittedInstructionSpan = executable.instructions().getFirst().span();

        assertEquals(new FileId(7), executable.fileId());
        assertEquals(10, executable.sourceStart());
        assertEquals(40, executable.sourceEnd());
        assertEquals(7, emittedInstructionSpan.getFileId().getId());
        assertEquals(21, emittedInstructionSpan.getStart());
        assertEquals(34, emittedInstructionSpan.getEnd());
    }

    @Test
    void aggregatorMustReindexModulesIntoGlobalDensePool() {
        final var fileA =
                new IRBackendFile(
                        new FileId(1),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        new ModuleId(0),
                                        "entry",
                                        new CallableId(0),
                                        0,
                                        5,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(
                                new ModuleReference("app", ReadOnlyList.from("mod", "a"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(
                                        new ModuleId(0), "entry", 0, "() -> unit")),
                        ReadOnlyList.empty());
        final var fileB =
                new IRBackendFile(
                        new FileId(2),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(2),
                                        new ModuleId(0),
                                        "aux",
                                        new CallableId(0),
                                        6,
                                        10,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(
                                new ModuleReference("app", ReadOnlyList.from("mod", "b"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(new ModuleId(0), "aux", 0, "() -> unit")),
                        ReadOnlyList.empty());

        final var aggregator = IRBackend.aggregator();
        aggregator.merge(fileA);
        aggregator.merge(fileB);
        final var backend = aggregator.emit();

        assertEquals(2, backend.getModulePool().size());
        assertEquals("mod", backend.getModulePool().get(0).pathSegments().get(0));
        assertEquals("a", backend.getModulePool().get(0).pathSegments().get(1));
        assertEquals("b", backend.getModulePool().get(1).pathSegments().get(1));
        assertEquals(0, backend.getExecutableFunctions().get(0).moduleId().getIndex());
        assertEquals(1, backend.getExecutableFunctions().get(1).moduleId().getIndex());
        assertEquals(0, backend.getCallableSignatures().get(0).moduleId().getIndex());
        assertEquals(1, backend.getCallableSignatures().get(1).moduleId().getIndex());
    }

    @Test
    void aggregatorMustEmitDeterministicOrderedPublicContractShape() {
        final var first = emitDeterministicAggregateFixture();
        final var second = emitDeterministicAggregateFixture();

        assertEquals(
                List.of("alpha", "beta"),
                first.getFunctions().asList().stream().map(IRFunction::name).toList());
        assertEquals(
                List.of("frameWrapper", "initWrapper"),
                first.getSyntheticFunctions().asList().stream()
                        .map(IRSyntheticFunction::callableName)
                        .toList());
        assertEquals(
                List.of("state", "timer"),
                first.getGlobals().asList().stream().map(IRGlobal::name).toList());
        assertEquals(
                List.of("frame", "init"),
                first.getExecutableFunctions().asList().stream()
                        .map(IRBackendExecutableFunction::callableName)
                        .toList());
        assertEquals(
                List.of("app:alpha", "app:beta"),
                first.getModulePool().asList().stream()
                        .map(module ->
                                module.project()
                                        + ":"
                                        + String.join(".", module.pathSegments().asList()))
                        .toList());
        assertEquals(
                List.of("frame", "helper", "init"),
                first.getCallableSignatures().asList().stream()
                        .map(CallableSignatureRef::callableName)
                        .toList());
        assertEquals(
                List.of("core.draw", "core.color.pack"),
                first.getIntrinsicPool().asList().stream()
                        .map(IntrinsicReference::canonicalName)
                        .toList());
        assertEquals(
                List.of("draw", "play"),
                first.getReservedMetadata().hostMethodBindings().asList().stream()
                        .map(IRReservedMetadata.HostMethodBinding::abiMethod)
                        .toList());
        assertEquals(
                List.of("Sprite", "Sound"),
                first.getReservedMetadata().builtinTypeSurfaces().asList().stream()
                        .map(IRReservedMetadata.BuiltinTypeSurface::sourceTypeName)
                        .toList());
        assertEquals(
                List.of("WHITE", "BLACK"),
                first.getReservedMetadata().builtinConstSurfaces().asList().stream()
                        .map(IRReservedMetadata.BuiltinConstSurface::sourceConstName)
                        .toList());
        assertEquals(
                List.of("gfx.draw", "audio.play", "input.read"),
                first.getReservedMetadata().requiredCapabilities().asList());

        assertEquals(first.toString(), second.toString());
        assertEquals(
                first.getReservedMetadata().requiredCapabilities().asList(),
                second.getReservedMetadata().requiredCapabilities().asList());
        assertEquals(
                first.getExecutableFunctions().get(0).moduleId(),
                second.getExecutableFunctions().get(0).moduleId());
        assertEquals(
                first.getExecutableFunctions().get(1).callableId(),
                second.getExecutableFunctions().get(1).callableId());
    }

    @Test
    void aggregatorMustRemapTypedLifecycleReferencesAndPreserveDeclaredModuleOrder() {
        final var fileASpan = new Span(new FileId(10), 1, 8);
        final var fileBSpan = new Span(new FileId(20), 2, 9);
        final var fileA =
                new IRBackendFile(
                        new FileId(10),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRSyntheticFunction(
                                        new ModuleId(0),
                                        "file_init_zzz",
                                        IRSyntheticCallableKind.FILE_INIT_FRAGMENT,
                                        new IRSyntheticOrigin(
                                                new FileId(10), "warmup", fileASpan))),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(executable("file_init_zzz", 10, 0, 0, fileASpan)),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new ModuleReference("app", ReadOnlyList.from("zzz"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(
                                        new ModuleId(0), "file_init_zzz", 0, "() -> unit")),
                        ReadOnlyList.empty(),
                        new IRLifecycleFileDeclaration(
                                new ModuleId(0),
                                new FileId(10),
                                new IRLifecycleCallableReference(
                                        new ModuleId(0),
                                        new FileId(10),
                                        new CallableId(0),
                                        IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                                        fileASpan),
                                null,
                                null));
        final var fileB =
                new IRBackendFile(
                        new FileId(20),
                        ReadOnlyList.empty(),
                        ReadOnlyList.empty(),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                executable("boot", 20, 0, 0, fileBSpan),
                                executable("frame", 20, 0, 1, fileBSpan)),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new ModuleReference("app", ReadOnlyList.from("aaa"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(new ModuleId(0), "boot", 0, "() -> unit"),
                                new CallableSignatureRef(
                                        new ModuleId(0), "frame", 0, "() -> unit")),
                        ReadOnlyList.empty(),
                        new IRLifecycleFileDeclaration(
                                new ModuleId(0),
                                new FileId(20),
                                null,
                                new IRLifecycleCallableReference(
                                        new ModuleId(0),
                                        new FileId(20),
                                        new CallableId(0),
                                        IRLifecycleCallableRole.PROJECT_INIT,
                                        fileBSpan),
                                new IRLifecycleCallableReference(
                                        new ModuleId(0),
                                        new FileId(20),
                                        new CallableId(1),
                                        IRLifecycleCallableRole.FRAME_ROOT,
                                        fileBSpan)));

        final var aggregator = IRBackend.aggregator();
        aggregator.merge(fileA);
        aggregator.merge(fileB);
        aggregator.lifecycleModuleOrder(ReadOnlyList.from(new ModuleId(1), new ModuleId(0)));
        final var backend = aggregator.emit();
        final var declaration = backend.getLifecycleDeclaration();

        assertNotNull(declaration);
        assertEquals(2, declaration.modules().size());
        assertEquals(1, declaration.modules().get(0).moduleId().getIndex());
        assertEquals(0, declaration.modules().get(1).moduleId().getIndex());
        assertEquals("aaa", backend.getModulePool().get(1).pathSegments().getFirst());
        assertEquals("zzz", backend.getModulePool().get(0).pathSegments().getFirst());
        assertEquals(
                IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                declaration.modules().get(1).fileInitFragments().getFirst().role());
        assertEquals(
                0,
                declaration
                        .modules()
                        .get(1)
                        .fileInitFragments()
                        .getFirst()
                        .callableId()
                        .getIndex());
        assertEquals(1, declaration.projectInit().callableId().getIndex());
        assertEquals(2, declaration.frameRoot().callableId().getIndex());
        assertEquals(20, declaration.frameRoot().fileId().getId());
        assertEquals(2, declaration.frameRoot().origin().getStart());
        assertEquals("boot", backend.getExecutableFunctions().get(1).callableName());
        assertEquals("frame", backend.getExecutableFunctions().get(2).callableName());
    }

    @Test
    void aggregatorMustOmitLifecycleDeclarationWhenNoFileContributesOne() {
        final var aggregator = IRBackend.aggregator();
        aggregator.merge(
                new IRBackendFile(
                        new FileId(1),
                        ReadOnlyList.empty(),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        "entry",
                                        new CallableId(0),
                                        0,
                                        10,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        Span.none())),
                                        Span.none())),
                        IRReservedMetadata.empty(),
                        ReadOnlyList.from(new CallableSignatureRef("entry", 0, "() -> unit")),
                        ReadOnlyList.empty()));

        final var backend = aggregator.emit();
        assertNull(backend.getLifecycleDeclaration());
    }

    private static IRBackendExecutableFunction executable(
            final String name,
            final int fileId,
            final int moduleId,
            final int callableId,
            final Span span) {
        return new IRBackendExecutableFunction(
                new FileId(fileId),
                new ModuleId(moduleId),
                name,
                new CallableId(callableId),
                (int) span.getStart(),
                (int) span.getEnd(),
                0,
                0,
                0,
                1,
                ReadOnlyList.from(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                span)),
                span);
    }

    private static IRBackend emitDeterministicAggregateFixture() {
        final var aggregator = IRBackend.aggregator();
        aggregator.merge(
                new IRBackendFile(
                        new FileId(10),
                        ReadOnlyList.from(
                                new IRFunction(
                                        new FileId(10),
                                        "alpha",
                                        0,
                                        false,
                                        new Span(new FileId(10), 0, 5))),
                        ReadOnlyList.from(
                                new IRSyntheticFunction(
                                        new ModuleId(0),
                                        "frameWrapper",
                                        IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                                        new IRSyntheticOrigin(
                                                new FileId(10),
                                                "frame",
                                                new Span(new FileId(10), 0, 5)))),
                        ReadOnlyList.from(
                                new IRGlobal(
                                        new FileId(10),
                                        new ModuleId(0),
                                        "state",
                                        "int",
                                        new Span(new FileId(10), 1, 2))),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(10),
                                        new ModuleId(0),
                                        "frame",
                                        new CallableId(0),
                                        0,
                                        10,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .CALL_INTRINSIC,
                                                        new ModuleId(0),
                                                        "",
                                                        null,
                                                        null,
                                                        new IRBackendExecutableFunction
                                                                .IntrinsicCallMetadata(
                                                                "core.draw", 1, new IntrinsicId(0)),
                                                        Span.none())),
                                        Span.none())),
                        new IRReservedMetadata(
                                ReadOnlyList.from(
                                        new IRReservedMetadata.HostMethodBinding(
                                                "Graphics",
                                                "draw",
                                                "gfx",
                                                "draw",
                                                1,
                                                0,
                                                null,
                                                true,
                                                "gfx.draw",
                                                Span.none())),
                                ReadOnlyList.from(
                                        new IRReservedMetadata.BuiltinTypeSurface(
                                                "Sprite",
                                                "core.Sprite",
                                                1,
                                                ReadOnlyList.from(
                                                        new IRReservedMetadata.BuiltinFieldSurface(
                                                                "x", "int", 0, Span.none())),
                                                ReadOnlyList.empty(),
                                                Span.none())),
                                ReadOnlyList.from(
                                        new IRReservedMetadata.BuiltinConstSurface(
                                                "WHITE",
                                                "color",
                                                "core.color.white",
                                                1,
                                                Span.none())),
                                ReadOnlyList.from("gfx.draw", "audio.play")),
                        ReadOnlyList.from(new ModuleReference("app", ReadOnlyList.from("alpha"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(new ModuleId(0), "frame", 0, "() -> unit"),
                                new CallableSignatureRef(
                                        new ModuleId(0), "helper", 0, "() -> unit")),
                        ReadOnlyList.from(new IntrinsicReference("core.draw", 1))));
        aggregator.merge(
                new IRBackendFile(
                        new FileId(20),
                        ReadOnlyList.from(
                                new IRFunction(
                                        new FileId(20),
                                        "beta",
                                        1,
                                        true,
                                        new Span(new FileId(20), 0, 7))),
                        ReadOnlyList.from(
                                new IRSyntheticFunction(
                                        new ModuleId(0),
                                        "initWrapper",
                                        IRSyntheticCallableKind.PROJECT_INIT,
                                        new IRSyntheticOrigin(
                                                new FileId(20),
                                                "init",
                                                new Span(new FileId(20), 0, 7)))),
                        ReadOnlyList.from(
                                new IRGlobal(
                                        new FileId(20),
                                        new ModuleId(0),
                                        "timer",
                                        "int",
                                        new Span(new FileId(20), 1, 3))),
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(20),
                                        new ModuleId(0),
                                        "init",
                                        new CallableId(0),
                                        0,
                                        8,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .CALL_INTRINSIC,
                                                        new ModuleId(0),
                                                        "",
                                                        null,
                                                        null,
                                                        new IRBackendExecutableFunction
                                                                .IntrinsicCallMetadata(
                                                                "core.color.pack",
                                                                1,
                                                                new IntrinsicId(0)),
                                                        Span.none())),
                                        Span.none())),
                        new IRReservedMetadata(
                                ReadOnlyList.from(
                                        new IRReservedMetadata.HostMethodBinding(
                                                "Audio",
                                                "play",
                                                "audio",
                                                "play",
                                                1,
                                                0,
                                                null,
                                                true,
                                                "audio.play",
                                                Span.none())),
                                ReadOnlyList.from(
                                        new IRReservedMetadata.BuiltinTypeSurface(
                                                "Sound",
                                                "core.Sound",
                                                1,
                                                ReadOnlyList.empty(),
                                                ReadOnlyList.from(
                                                        new IRReservedMetadata.IntrinsicSurface(
                                                                "volume",
                                                                "core.sound.volume",
                                                                1,
                                                                1,
                                                                1,
                                                                Span.none())),
                                                Span.none())),
                                ReadOnlyList.from(
                                        new IRReservedMetadata.BuiltinConstSurface(
                                                "BLACK",
                                                "color",
                                                "core.color.black",
                                                1,
                                                Span.none())),
                                ReadOnlyList.from("gfx.draw", "input.read")),
                        ReadOnlyList.from(new ModuleReference("app", ReadOnlyList.from("beta"))),
                        ReadOnlyList.from(
                                new CallableSignatureRef(new ModuleId(0), "init", 0, "() -> unit")),
                        ReadOnlyList.from(new IntrinsicReference("core.color.pack", 1))));
        return aggregator.emit();
    }

    private static void inspectType(
            final String owner, final Type type, final ArrayList<String> violations) {
        if (type == null) {
            return;
        }
        final var typeName = type.getTypeName();
        if (typeName.contains(FORBIDDEN_PBS_PACKAGE)) {
            violations.add(owner + " -> " + typeName);
        }
    }

    private static void inspectSerializableContractType(
            final String owner, final Type type, final ArrayList<String> violations) {
        if (type == null) {
            return;
        }
        if (type instanceof ParameterizedType parameterizedType) {
            // Compiler spec 20 §4.2 permits maps with deterministic ordering. This one
            // field is recursively validated, sorted and frozen by its constructor.
            if ((owner.equals(IRBackendExecutableFunction.class.getName() + "#semanticFacts")
                            || owner.equals(
                                    IRBackendExecutableFunction.class.getName() + "#<init>"))
                    && parameterizedType.getRawType().equals(Map.class)
                    && List.of(parameterizedType.getActualTypeArguments())
                            .equals(List.of(String.class, Object.class))) {
                return;
            }
            inspectSerializableContractType(owner, parameterizedType.getRawType(), violations);
            for (final var argument : parameterizedType.getActualTypeArguments()) {
                inspectSerializableContractType(owner, argument, violations);
            }
            return;
        }
        if (!(type instanceof Class<?> clazz)) {
            return;
        }
        if (clazz.isPrimitive()
                || clazz.isEnum()
                || AUDITED_SUPPORT_TYPES.contains(clazz)
                || PUBLIC_CONTRACT_TYPES.contains(clazz)) {
            return;
        }
        if (isForbiddenFrontendOwnedType(clazz)) {
            violations.add(owner + " exposes frontend-owned type " + clazz.getName());
        }
        if (isForbiddenCallbackShape(clazz)) {
            violations.add(owner + " exposes callback shape " + clazz.getName());
        }
        if (isForbiddenMutableOrUnorderedCollection(clazz)) {
            violations.add(owner + " exposes mutable or unordered collection " + clazz.getName());
        }
        if (isForbiddenServiceShape(clazz)) {
            violations.add(owner + " exposes service-like shape " + clazz.getName());
        }
    }

    private static boolean isForbiddenFrontendOwnedType(final Class<?> clazz) {
        final var packageName = clazz.getPackageName();
        return packageName.startsWith("p.studio.compiler.pbs")
                || packageName.contains(".parser")
                || packageName.contains(".semantic")
                || packageName.contains(".editor");
    }

    private static boolean isForbiddenCallbackShape(final Class<?> clazz) {
        return clazz.equals(Runnable.class)
                || Callable.class.isAssignableFrom(clazz)
                || Function.class.isAssignableFrom(clazz)
                || clazz.getPackageName().startsWith("java.util.function");
    }

    private static boolean isForbiddenMutableOrUnorderedCollection(final Class<?> clazz) {
        return !clazz.equals(ReadOnlyList.class)
                && (Collection.class.isAssignableFrom(clazz) || Map.class.isAssignableFrom(clazz));
    }

    private static boolean isForbiddenServiceShape(final Class<?> clazz) {
        final var simpleName = clazz.getSimpleName();
        return simpleName.endsWith("Service")
                || simpleName.endsWith("Registry")
                || simpleName.endsWith("Visitor")
                || simpleName.endsWith("Provider");
    }

    private static Class<?> recordComponentType(
            final Class<?> recordType, final String componentName) {
        for (final var component : recordType.getRecordComponents()) {
            if (component.getName().equals(componentName)) {
                return component.getType();
            }
        }
        fail("missing record component " + recordType.getName() + "#" + componentName);
        throw new IllegalStateException("unreachable");
    }
}
