package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

final class RecoveryBenchmarkEnvironment {
    static void record(Path output) throws Exception {
        var entries = new ArrayList<Map<String, Object>>();
        for (String item : System.getProperty("java.class.path").split(File.pathSeparator)) {
            Path path = Path.of(item).toAbsolutePath();
            var digest = MessageDigest.getInstance("SHA-256");
            if (Files.isDirectory(path)) {
                try (var files = Files.walk(path)) {
                    for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                        digest.update(path.relativize(file).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        digest.update((byte) 0);
                        digest.update(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
                    }
                }
            } else if (Files.isRegularFile(path)) digest.update(Files.readAllBytes(path));
            else throw new IllegalStateException("Missing classpath entry " + path);
            entries.add(Map.of("path", path.toString(), "sha256", HexFormat.of().formatHex(digest.digest())));
        }
        long resolution = Long.MAX_VALUE;
        long previous = System.nanoTime();
        for (int i = 0; i < 10_000; i++) {
            long now = System.nanoTime();
            if (now > previous) resolution = Math.min(resolution, now - previous);
            previous = now;
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("java", Runtime.version().toString());
        result.put("javaHome", System.getProperty("java.home"));
        result.put("flags", ManagementFactory.getRuntimeMXBean().getInputArguments());
        result.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
        result.put("processors", Runtime.getRuntime().availableProcessors());
        result.put("usableBytes", Files.getFileStore(output).getUsableSpace());
        result.put("observedMinimumNanoTimeIncrementNs", resolution);
        result.put("clockSamples", 10_000);
        result.put("classpath", entries);
        new ObjectMapper().writeValue(output.resolve("benchmark-runtime.json").toFile(), result);
    }
}
