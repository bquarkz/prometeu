package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class InstalledKnowledgeTest {
    @TempDir Path outsideRepository;

    @Test
    void installedJarsProvideAllReferencesAndCompileTheExampleOutsideTheCheckout()
            throws Exception {
        String log = runProbe();
        assertTrue(log.contains("references; example compiled"), log);
        assertTrue(
                log.contains("Installed shared asset authoring and product version verified"), log);
        assertTrue(log.contains("Installed lifecycle and recovery guide verified"), log);
        assertTrue(
                log.contains(
                        "Installed isolated targets verified: life, life-fail and default production"),
                log);
        assertTrue(log.contains("Packaged external sources verified"), log);
        assertTrue(
                log.contains("Installed specification aliases verified: 12 canonical resources"),
                log);
        assertTrue(log.contains("Installed List/Cursor execution fixture generated"), log);
        assertTrue(log.contains("Installed Linked execution fixture generated"), log);
        assertTrue(log.contains("Installed map execution fixture generated"), log);
        assertTrue(log.contains("Installed stack-queue execution fixture generated"), log);
        assertTrue(log.contains("Installed memcard execution fixture generated"), log);
        assertTrue(log.contains("Installed animation execution fixture generated"), log);
        assertTrue(log.contains("Installed generated animation verified"), log);
        assertTrue(
                log.contains("Installed production contracts verified: 21 compile classifications"),
                log);
        assertTrue(log.contains("Installed generated animation project: zelda-1"), log);
        assertTrue(
                log.contains(
                        "Installed Beacon Workshop verified: original resources, hashes, generated factories, compile and pack"),
                log);
        assertTrue(log.contains("Installed Beacon Workshop transient exclusion verified"), log);
    }

    @Test
    void installedCompilerAndSdkCarryTheSameVerifiedCatalog() throws Exception {
        String log = runProbe("--catalog-only");
        assertTrue(log.contains("Installed compiler/SDK catalog identity verified"), log);
    }

    private String runProbe(String... arguments) throws Exception {
        Path distribution = Path.of(System.getProperty("studio.test.distribution"));
        String jars;
        try (var files = Files.list(distribution.resolve("lib"))) {
            jars =
                    files.filter(file -> file.toString().endsWith(".jar"))
                            .sorted()
                            .map(Path::toString)
                            .collect(Collectors.joining(File.pathSeparator));
        }
        String probeClasses =
                Path.of(
                                InstalledKnowledgeProbe.class
                                        .getProtectionDomain()
                                        .getCodeSource()
                                        .getLocation()
                                        .toURI())
                        .toString();
        Path output = outsideRepository.resolve("probe.log");
        var command =
                new ArrayList<>(
                        List.of(
                                System.getProperty(
                                        "studio.test.java",
                                        distribution.resolve("runtime/bin/java").toString()),
                                "-Dpbs.registryConformanceDirectory="
                                        + System.getProperty("pbs.registryConformanceDirectory"),
                                "-Dstudio.test.runtimeInstall="
                                        + System.getProperty("studio.test.runtimeInstall", ""),
                                "-Dstudio.test.pbxInspector="
                                        + System.getProperty("studio.test.pbxInspector", ""),
                                "-cp",
                                jars + File.pathSeparator + probeClasses,
                                InstalledKnowledgeProbe.class.getName()));
        command.addAll(List.of(arguments));
        var process =
                new ProcessBuilder(command)
                        .directory(outsideRepository.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile())
                        .start();
        try {
            assertTrue(
                    process.waitFor(150, TimeUnit.SECONDS), "Installed knowledge probe timed out");
            String log = Files.readString(output);
            assertEquals(0, process.exitValue(), log);
            return log;
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }
}
