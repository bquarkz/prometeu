package p.studio.compiler.specs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class ValidationOwnershipSpecTest {
    private static final String SPEC_19 =
            "../docs/specs/compiler/19. Verification and Safety Checks Specification.md";
    private static final String PBS_SPEC_12 =
            "../docs/specs/compiler-languages/pbs/12. Diagnostics Specification.md";
    private static final List<String> PBS_FORBIDDEN_COMMON_COVERAGE =
            List.of(
                    "synthetic wrapper entrypoint missing",
                    "published entrypoint is not function index 0",
                    "hidden boot guard is missing",
                    "synthetic callable origin missing");

    @Test
    void spec19MustBeCompilerGeneralAndPublishValidationOwnership() throws IOException {
        final var content = Files.readString(locateRepoRoot().resolve(SPEC_19));

        assertFalse(
                content.startsWith("# PBS Verification"),
                "spec 19 must not be titled as PBS Verification");
        assertTrue(
                content.contains("# Compiler Verification and Safety Checks Specification"),
                "spec 19 must use the compiler-general title");
        assertTrue(
                content.contains("## 11. Validation Ownership"),
                "spec 19 must contain Validation Ownership");
        assertTrue(
                content.contains(
                        "lowest layer that understands the failure without knowing the source language"),
                "spec 19 must state the classification MUST");
        assertTrue(content.contains("Parse / syntax"), "spec 19 matrix must include parse/syntax");
        assertTrue(content.contains("PBS linking"), "spec 19 matrix must include PBS linking");
        assertTrue(
                content.contains("Lifecycle assembler"),
                "spec 19 matrix must include lifecycle assembler");
        assertTrue(
                content.contains("Canonical host-binding identity"),
                "spec 19 matrix must include the host-admission split");
        assertTrue(
                content.contains("MUST NOT depend on types from the PBS frontend module"),
                "spec 19 must forbid PBS frontend module types in platform validators");
        assertTrue(
                content.contains("`p.studio.compiler.pbs` is not the complete boundary"),
                "spec 19 must not treat package p.studio.compiler.pbs as the complete PBS boundary");
    }

    @Test
    void pbsDiagnosticsMustNotClaimCommonStructuralFailures() throws IOException {
        final var content = Files.readString(locateRepoRoot().resolve(PBS_SPEC_12));

        for (final var forbidden : PBS_FORBIDDEN_COMMON_COVERAGE) {
            assertFalse(
                    content.contains(forbidden),
                    "PBS spec 12 must not list common structural coverage: " + forbidden);
        }
        assertTrue(
                content.contains(
                        "docs/specs/compiler/19. Verification and Safety Checks Specification.md"),
                "PBS spec 12 must point common structural failures at spec 19");
        assertTrue(
                content.contains("init function must have signature fn name() -> void"),
                "PBS spec 12 must retain lifecycle-marker coverage");
    }

    private static Path locateRepoRoot() {
        var cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (cursor != null) {
            final var hasDocs = Files.isDirectory(cursor.resolve("../docs/specs/compiler"));
            final var hasCompiler = Files.isDirectory(cursor.resolve("prometeu-compiler"));
            if (hasDocs && hasCompiler) {
                return cursor;
            }
            cursor = cursor.getParent();
        }
        fail("could not locate repository root from working directory");
        throw new IllegalStateException("unreachable");
    }
}
