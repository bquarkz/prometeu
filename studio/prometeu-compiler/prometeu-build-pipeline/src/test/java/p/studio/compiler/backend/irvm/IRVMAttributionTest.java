package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.backend.bytecode.BytecodeEmitter;
import p.studio.compiler.backend.bytecode.BytecodeEmitter.Operation;
import p.studio.compiler.backend.bytecode.BytecodeModule;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.diagnostics.*;
import p.studio.utilities.structures.ReadOnlyList;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class IRVMAttributionTest {
    static final Span SOURCE = new Span(new FileId(7), 0, 9);

    @Test
    void retMustRetainOriginCoordinatesAndStructuredHeights() {
        var failure = reject(program(1, List.of(Operation.ret().withAttribution(SourceAttribution.source(SOURCE)))));
        assertEquals(IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT, failure.code());
        assertEquals("compiler.verify.ret-stack-height", failure.context().enrichment().get("checkId"));
        assertEquals(Map.of("expectedHeight", 1, "actualHeight", 0), failure.context().parameters());
        assertSame(SOURCE, failure.context().attribution().span());
        assertEquals("detection", failure.context().attribution().role());
        assertEquals("irvm-function", failure.context().verification().pcSpace());
        assertEquals("byte", failure.context().verification().pcUnit());
        assertEquals(0, failure.pc());
        assertEquals("probe", failure.context().verification().functionName());
        assertEquals("fixture:main", failure.context().verification().moduleName());
        assertEquals(FailureKind.INTERNAL_FAILURE, failure.context().failureKind());
        var issue = failure.at("BACKEND_LOWER_TO_IRVM", "lowering-output", null).toIssue("BACKEND_LOWER_TO_IRVM", failure.getMessage());
        assertEquals(7, issue.getFileId());
        assertEquals(0, issue.getStart());
        assertSame(SOURCE, issue.toDiagnostic().getSpan());
        assertEquals("lowering-output", issue.getContext().verification().validationPoint());
    }

    @Test
    void joinMustPointAtDestinationAndRetainConflictingHeights() {
        var failure = reject(program(0, List.of(Operation.pushI32(1, null), Operation.jmpIfTrue(18, null),
                Operation.pushI32(2, null), Operation.ret().withAttribution(SourceAttribution.source(SOURCE)))));
        assertEquals(IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_STACK_MISMATCH_JOIN, failure.code());
        assertEquals("compiler.verify.join-stack-height", failure.context().enrichment().get("checkId"));
        assertEquals(18, failure.pc());
        assertEquals(Map.of("existingHeight", 0, "incomingHeight", 1), failure.context().parameters());
        assertSame(SOURCE, failure.context().attribution().span());
        assertTrue(failure.related().stream().noneMatch(location -> location.getRelation().equals("cause")));
    }

    @Test
    void generatedAndMissingOriginsMustBeExplicit() {
        for (var origin : List.of(SourceAttribution.generated(SOURCE), SourceAttribution.generated(null),
                SourceAttribution.unknown("no-source-span"), SourceAttribution.unknown("unknown"))) {
            var failure = reject(program(1, List.of(Operation.ret().withAttribution(origin))));
            assertEquals(origin, failure.context().attribution());
            assertEquals(0, failure.pc());
            assertEquals("probe", failure.context().verification().functionName());
        }
    }

    @Test
    void functionContextMustNotReplaceMissingInstructionSpan() {
        var failure = reject(program(1, List.of(Operation.ret())));
        assertNull(failure.context().attribution().span());
        assertEquals("no-source-span", failure.context().attribution().absenceReason());
        assertEquals("function", failure.related().getFirst().getRelation());
        assertEquals("context", failure.related().getFirst().getRole());
        assertSame(SOURCE, failure.related().getFirst().getSpan());
    }

    @Test
    void moduleOnlyValidationMustPreserveFailureWithoutInventingSource() {
        var p = program(1, List.of(Operation.ret().withAttribution(SourceAttribution.source(SOURCE))));
        var failure = assertThrows(IRVMValidationException.class, () -> new IRVMValidator().validate(p.module(), false));
        assertEquals("no-emission-plan", failure.context().attribution().absenceReason());
        assertNull(failure.context().attribution().span());
        assertEquals(0, failure.pc());
        assertEquals("probe", failure.context().verification().functionName());
        var withoutPlan = reject(new IRVMProgram(p.module()));
        assertEquals("no-emission-plan", withoutPlan.context().attribution().absenceReason());
    }

    @Test
    void optimizationInputMustHaveItsOwnValidationPoint() {
        var failure = assertThrows(IRVMValidationException.class,
                () -> new OptimizeIRVMService().optimize(program(1, List.of(Operation.ret()))));
        assertEquals("optimization-input", failure.context().verification().validationPoint());
        assertNull(failure.context().verification().passName());
    }

    @Test
    void failingPassMustUseShiftedOutputAndSurvivingOrigin() {
        var origin = SourceAttribution.generated(SOURCE);
        var input = program(0, List.of(Operation.jmp(6, null), Operation.ret().withAttribution(origin)));
        var simplify = OptimizeIRVMService.simplifyJumpToNextPcPass();
        var corrupt = new OptimizeIRVMService.IRVMPass() {
            public String name() { return "ControlledRetMismatch"; }
            public IRVMProgram apply(IRVMProgram checked) {
                return program(1, checked.emissionPlan().functions().getFirst().operations().asCollection().stream().toList());
            }
        };
        var failure = assertThrows(IRVMValidationException.class,
                () -> new OptimizeIRVMService(new IRVMValidator(), List.of(simplify, corrupt)).optimize(input));
        assertEquals(0, failure.pc(), "RET moved from PC 6 to PC 0");
        assertEquals(origin, failure.context().attribution());
        assertEquals("optimization-pass-output", failure.context().verification().validationPoint());
        assertEquals("ControlledRetMismatch", failure.context().verification().passName());
    }

    @Test
    void jumpRemappingMustRetainGeneratedOriginAndFunctionContext() {
        var origin = SourceAttribution.generated(SOURCE);
        var input = program(0, List.of(Operation.jmp(12, null).withAttribution(origin),
                Operation.jmp(18, null), Operation.jmp(18, null), Operation.ret()));
        var output = OptimizeIRVMService.normalizeRedundantJumpTargetsPass().apply(input);
        var plan = output.emissionPlan().functions().getFirst();
        assertEquals(18, plan.operations().getFirst().immediate());
        assertEquals(origin, plan.operations().getFirst().attribution());
        assertEquals("fixture:main", plan.moduleName());
        assertEquals("function", plan.attribution().locationKind());
        assertDoesNotThrow(() -> new IRVMValidator().validate(output, false));
    }

    static IRVMProgram program(int resultSlots, List<Operation> operations) {
        var plan = new BytecodeEmitter.FunctionPlan("probe", 0, 0, resultSlots, 2,
                ReadOnlyList.wrap(operations), resultSlots == 0
                ? p.studio.compiler.models.registry.IRRegistry.FunctionMetadata.empty() : null,
                "fixture:main", SourceAttribution.function(SOURCE));
        return new IRVMProgram(false, new BytecodeEmitter.EmissionPlan(0, ReadOnlyList.empty(),
                ReadOnlyList.empty(), ReadOnlyList.from(plan)));
    }

    static IRVMValidationException reject(IRVMProgram program) {
        return assertThrows(IRVMValidationException.class, () -> new IRVMValidator().validate(program, false));
    }
}
