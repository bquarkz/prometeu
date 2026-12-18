package p.studio.compiler.models;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.utilities.structures.ReadOnlyList;

class IRGlobalRelocationTest {
    @Test
    void independentFileGlobalsCannotAliasAfterAggregation() {
        var aggregator = IRBackend.aggregator();
        for (int i = 0; i < 2; i++) {
            var file = new FileId(i);
            var span = new Span(file, 0, 1);
            var function =
                    new IRBackendExecutableFunction(
                            file,
                            ModuleId.none(),
                            "read" + i,
                            new CallableId(0),
                            0,
                            1,
                            0,
                            0,
                            1,
                            1,
                            ReadOnlyList.from(
                                    new IRBackendExecutableFunction.Instruction(
                                            IRBackendExecutableFunction.InstructionKind.GET_GLOBAL,
                                            null,
                                            "",
                                            null,
                                            null,
                                            null,
                                            "",
                                            "",
                                            0,
                                            null,
                                            span),
                                    new IRBackendExecutableFunction.Instruction(
                                            IRBackendExecutableFunction.InstructionKind.RET,
                                            "",
                                            null,
                                            null,
                                            span)),
                            span);
            aggregator.merge(
                    new IRBackendFile(
                            file,
                            null,
                            null,
                            ReadOnlyList.from(
                                    new IRGlobal(file, ModuleId.none(), "state", "int", span)),
                            ReadOnlyList.from(function),
                            null,
                            null,
                            ReadOnlyList.from(
                                    new CallableSignatureRef("read" + i, 0, "()->simple:int")),
                            null));
        }
        var backend = aggregator.emit();
        assertEquals(0, backend.getGlobals().get(0).slot());
        assertEquals(1, backend.getGlobals().get(1).slot());
        assertEquals(
                0,
                backend.getExecutableFunctions()
                        .get(0)
                        .instructions()
                        .getFirst()
                        .expectedArgSlots());
        assertEquals(
                1,
                backend.getExecutableFunctions()
                        .get(1)
                        .instructions()
                        .getFirst()
                        .expectedArgSlots());
    }
}
