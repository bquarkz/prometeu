package p.studio.compiler.specs;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BackendClaimScopeSpecTest {
    private static final String LOWERING_SPEC_RELATIVE_PATH =
            "../docs/specs/compiler/20. IRBackend to IRVM Lowering Specification.md";

    @Test
    void loweringSpecMustDeclareSpawnYieldOutsideCoreV1ClaimScope() throws IOException {
        final var content = Files.readString(locateRepoRoot().resolve(LOWERING_SPEC_RELATIVE_PATH));

        assertTrue(
                content.contains(
                        "`SPAWN` and `YIELD` are outside the executable `core-v1` claim scope"),
                "lowering spec must declare SPAWN/YIELD as out-of-scope for core-v1 claim");
    }

    private Path locateRepoRoot() {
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
