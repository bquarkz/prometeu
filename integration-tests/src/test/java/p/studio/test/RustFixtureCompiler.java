package p.studio.test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import p.studio.compiler.irbackend.protobuf.IRBackendProtobufCodec;
import p.studio.compiler.models.IRBackend;

/** Test-only direct IR compilation and synthetic safepoint insertion. */
public final class RustFixtureCompiler {
    private RustFixtureCompiler() {}

    public static byte[] compile(IRBackend backend) throws Exception {
        var executable = System.getProperty("prometeu.test.rustBackendExecutable");
        if (executable == null || executable.isBlank())
            throw new IllegalStateException(
                    "Set -PrustBackendExecutable to the Rust compiler executable");
        var dir = Files.createTempDirectory("pbx-fixture-");
        try {
            var input = dir.resolve("input.pb");
            var output = dir.resolve("output.pbx");
            Files.write(input, new IRBackendProtobufCodec().encodeStructural(backend, "core-v1"));
            var process =
                    new ProcessBuilder(
                                    executable,
                                    "compile",
                                    "--input",
                                    input.toString(),
                                    "--output",
                                    output.toString(),
                                    "--profile",
                                    "core-v1")
                            .redirectErrorStream(true)
                            .start();
            var diagnostic =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0)
                throw new IllegalStateException("Rust compiler: " + diagnostic);
            return Files.readAllBytes(output);
        } finally {
            try (var paths = Files.walk(dir)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
        }
    }

    public static byte[] withTestSafepoint(byte[] pbx) {
        var result = pbx.clone();
        var header = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        if (result.length < 32 || header.getInt(0) != 0x00584250)
            throw new IllegalArgumentException("invalid PBX header");
        int count = header.getInt(8), start = -1, length = -1;
        if (count < 0 || count > (result.length - 32) / 12)
            throw new IllegalArgumentException("invalid PBX directory");
        for (int i = 0; i < count; i++) {
            int entry = 32 + 12 * i;
            if (header.getInt(entry) == 2) {
                if (start != -1) throw new IllegalArgumentException("duplicate CODE section");
                start = header.getInt(entry + 4);
                length = header.getInt(entry + 8);
            }
        }
        if (start < 0 || length < 0 || (long) start + length > result.length)
            throw new IllegalArgumentException("invalid CODE section");
        byte[] marker =
                ByteBuffer.allocate(6)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .putShort((short) 0x17)
                        .putInt(314159)
                        .array();
        int found = -1;
        for (int i = start; i + 12 <= start + length; i++) {
            if (!Arrays.equals(marker, Arrays.copyOfRange(result, i, i + 6))) continue;
            if (found != -1 || result[i + 6] != 0x43 || result[i + 7] != 0)
                throw new IllegalArgumentException("invalid safepoint marker");
            found = i;
        }
        if (found == -1) throw new IllegalArgumentException("missing safepoint marker");
        Arrays.fill(result, found, found + 12, (byte) 0);
        result[found] = (byte) 0x80;
        return result;
    }

    public static int codeSectionOffset(byte[] pbx) {
        var header = ByteBuffer.wrap(pbx).order(ByteOrder.LITTLE_ENDIAN);
        if (pbx.length < 32 || header.getInt(0) != 0x00584250)
            throw new IllegalArgumentException("invalid PBX header");
        int count = header.getInt(8), offset = -1;
        if (count < 0 || count > (pbx.length - 32) / 12)
            throw new IllegalArgumentException("invalid PBX directory");
        for (int i = 0; i < count; i++) {
            int entry = 32 + 12 * i;
            if (header.getInt(entry) != 2) continue;
            int start = header.getInt(entry + 4), length = header.getInt(entry + 8);
            if (offset != -1 || start < 0 || length < 0 || (long) start + length > pbx.length)
                throw new IllegalArgumentException("invalid CODE section");
            offset = start;
        }
        if (offset == -1) throw new IllegalArgumentException("missing CODE section");
        return offset;
    }
}
