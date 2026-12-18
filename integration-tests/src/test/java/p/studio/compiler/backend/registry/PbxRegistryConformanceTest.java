package p.studio.compiler.backend.registry;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Synthetic wire fixtures; runtime admission and behavior are checked by the PBX conformance
 * harness.
 */
class PbxRegistryConformanceTest {
    private static byte[] hex(String value) {
        return HexFormat.of().parseHex(value.replaceAll("\\s", ""));
    }

    private static byte[] section(byte[] bytes, int kind) {
        var b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < b.getInt(8); i++) {
            int at = 32 + 12 * i;
            if (b.getInt(at) == kind)
                return Arrays.copyOfRange(
                        bytes, b.getInt(at + 4), b.getInt(at + 4) + b.getInt(at + 8));
        }
        throw new AssertionError("missing section " + kind);
    }

    @Test
    void rustProducerMatchesIndependentWireOraclesAndEmitsAllRuntimeFixtures() throws Exception {
        String executable = System.getProperty("prometeu.test.pbxRegistryFixtureExecutable", "");
        if (executable.isBlank())
            throw new IllegalStateException(
                    "Set -PpbxRegistryFixtureExecutable to the Rust PBX fixture generator");
        Path directory =
                Path.of(System.getProperty("pbs.registryConformanceDirectory")).toAbsolutePath();
        Files.createDirectories(directory);
        var process =
                new ProcessBuilder(executable, directory.toString())
                        .redirectErrorStream(true)
                        .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        for (String name :
                List.of(
                        "minimal",
                        "vec2-signature",
                        "jump-end",
                        "closure-capture",
                        "trait-call",
                        "array-dynamic",
                        "native",
                        "unknown-native",
                        "native-abi",
                        "unused-native",
                        "retired-native",
                        "roles",
                        "join",
                        "memcard-role",
                        "intrinsic-dot"))
            assertTrue(Files.isRegularFile(directory.resolve(name + ".pbx")), name);
        for (String op : List.of("a7", "a8", "aa", "ab"))
            for (String prefix : List.of("retired-storage-", "storage-immediate-"))
                assertTrue(
                        Files.isRegularFile(directory.resolve(prefix + op + ".pbx")), prefix + op);
        String source;
        try (var input =
                PbxRegistryConformanceTest.class.getResourceAsStream(
                        "/registry/minimal-runtime-v0.hex")) {
            assertNotNull(input);
            source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        byte[] expected = hex(source.substring(source.indexOf('\n') + 1));
        assertEquals(194, expected.length);
        assertArrayEquals(expected, Files.readAllBytes(directory.resolve("minimal.pbx")));
        assertArrayEquals(
                hex(
                        "01 00 00 00 00 00 01 00 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00 00 00 00 00 0e 00 00 00 00 00 00 00 02 00 00 00"),
                section(Files.readAllBytes(directory.resolve("vec2-signature.pbx")), 1));
    }
}
