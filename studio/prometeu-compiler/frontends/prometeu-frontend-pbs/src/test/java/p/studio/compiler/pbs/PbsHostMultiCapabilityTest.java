package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

class PbsHostMultiCapabilityTest {
    private static IRReservedMetadata.HostMethodBinding binding(
            String owner, String... capabilities) {
        return new IRReservedMetadata.HostMethodBinding(
                owner,
                "draw",
                "scene_arena",
                "draw",
                1,
                1,
                null,
                true,
                ReadOnlyList.wrap(List.of(capabilities)),
                Span.none());
    }

    private static IRReservedMetadata metadata(IRReservedMetadata.HostMethodBinding... bindings) {
        return new IRReservedMetadata(
                ReadOnlyList.wrap(List.of(bindings)),
                ReadOnlyList.empty(),
                ReadOnlyList.empty(),
                ReadOnlyList.empty());
    }

    @Test
    void orderIsIrrelevantButMissingCapabilityIsInconsistent() {
        var validator = new PbsHostAdmissionValidator();
        var diagnostics = DiagnosticSink.empty();
        var result =
                validator.validate(
                        metadata(
                                binding("A", "scene", "composer"),
                                binding("B", "COMPOSER", "scene")),
                        HostAdmissionContext.permissiveDefault(),
                        diagnostics);
        assertFalse(diagnostics.hasErrors());
        assertEquals(List.of("composer", "scene"), result.asList());
        diagnostics = DiagnosticSink.empty();
        validator.validate(
                metadata(binding("A", "scene", "composer"), binding("B", "scene")),
                HostAdmissionContext.permissiveDefault(),
                diagnostics);
        assertTrue(
                diagnostics.stream()
                        .anyMatch(
                                d -> d.getCode().equals("E_HOST_INCONSISTENT_BINDING_CAPABILITY")));
    }

    @Test
    void bothCapabilitiesMustBeDeclared() {
        var validator = new PbsHostAdmissionValidator();
        for (String only : List.of("scene", "composer")) {
            var diagnostics = DiagnosticSink.empty();
            validator.validate(
                    metadata(binding("A", "scene", "composer")),
                    HostAdmissionContext.strictWithDeclaredCapabilities(ReadOnlyList.from(only)),
                    diagnostics);
            assertTrue(diagnostics.hasErrors(), only);
        }
        var diagnostics = DiagnosticSink.empty();
        validator.validate(
                metadata(binding("A", "scene", "composer")),
                HostAdmissionContext.strictWithDeclaredCapabilities(
                        ReadOnlyList.from("scene", "composer")),
                diagnostics);
        assertFalse(diagnostics.hasErrors());
    }
}
