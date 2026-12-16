package p.studio.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Test-only inspection through the runtime's PBX parser and instruction decoder. */
public final class PbxInspector {
    private PbxInspector() {}
    public static JsonNode inspect(byte[] bytes) {
        Path input = null;
        Path outputFile = null;
        try {
            String inspector = System.getProperty("studio.test.pbxInspector", "");
            if (inspector.isBlank()) throw new IllegalStateException("studio.test.pbxInspector is required");
            input = Files.createTempFile("studio-pbx-inspect-", ".pbx");
            Files.write(input, bytes);
            outputFile = Files.createTempFile("studio-pbx-inspect-", ".json");
            Process process = new ProcessBuilder(inspector, input.toString()).redirectErrorStream(true).redirectOutput(outputFile.toFile()).start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("PBX inspector timed out");
            }
            byte[] output = Files.readAllBytes(outputFile);
            if (process.exitValue() != 0) throw new IllegalStateException("PBX inspector failed: " + new String(output, java.nio.charset.StandardCharsets.UTF_8));
            return new ObjectMapper().readTree(output);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            try {
                if (input != null) Files.deleteIfExists(input);
                if (outputFile != null) Files.deleteIfExists(outputFile);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }
    }
}
