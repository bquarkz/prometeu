package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.*;
import p.studio.language.api.*;

class EditorDiagnosticRunnerTest {
    private static final Path ROOT = Path.of("/project");

    @Test
    void emptyProjectProvidesSurface() {
        assertTrue(run(Map.of(), Set.of()));
    }

    @Test
    void emptyRegistryProvidesSurface() {
        assertTrue(run(Map.of("assets/.prometeu/index.json", "{\"assets\":[]}"), Set.of()));
    }

    @Test
    void symlinkedAssetsRemainPartial() {
        assertFalse(run(Map.of(), Set.of(Path.of("assets"))));
    }

    @Test
    void dependencyWithRegistryCanBeAnalyzed() {
        assertTrue(
                run(
                        Map.of(
                                "assets/.prometeu/index.json",
                                "{\"assets\":[]}",
                                "prometeu.json",
                                "{\"dependencies\":[\"other\"]}"),
                        Set.of()));
    }

    @Test
    void unrelatedBinaryAndSymbolicLinkAreNotRead() {
        assertTrue(
                run(
                        Map.of(
                                "assets/.prometeu/index.json",
                                "{\"assets\":[]}",
                                "assets/unused/huge.bin",
                                "unused"),
                        Set.of(Path.of("assets/unused/link"))));
    }

    @Test
    void selectedSoundCompositionMayHaveAnArbitraryName() throws IOException {
        var values =
                Map.of(
                        Path.of("assets/.prometeu/index.json"),
                                "{\"assets\":[{\"root\":\"sounds\"}]}",
                        Path.of("assets/sounds/asset.json"),
                                "{\"type\":\"sound_bank\",\"artifacts\":[{\"file\":\"music.custom\"}]}",
                        Path.of("assets/sounds/music.custom"), "{}",
                        Path.of("assets/sounds/huge.bin"), "unused");
        var inputs =
                new DiagnosticProjectInputs() {
                    public Object identity() {
                        return this;
                    }

                    public Object sessionIdentity() {
                        return this;
                    }

                    public AutoCloseable onClose(Runnable callback) {
                        return () -> {};
                    }

                    public Path projectRoot() {
                        return ROOT;
                    }

                    public Set<Path> files() {
                        return values.keySet();
                    }

                    public Set<Path> symbolicLinks() {
                        return Set.of(Path.of("assets/sounds/irrelevant"));
                    }

                    public byte[] read(Path path) {
                        return values.get(path).getBytes(StandardCharsets.UTF_8);
                    }
                };
        assertEquals(
                Set.of(
                        Path.of("assets/.prometeu/index.json"),
                        Path.of("assets/sounds/asset.json"),
                        Path.of("assets/sounds/music.custom")),
                EditorSurfaceFiles.select(inputs));
    }

    @Test
    void registryRootsUseCompilerNormalization() {
        assertTrue(
                run(
                        Map.of(
                                "assets/.prometeu/index.json",
                                "{\"assets\":[null,{\"asset_id\":1,\"root\":\" / foo / . / bar / \"}]}",
                                "assets/foo/bar/asset.json",
                                "{\"type\":\"glyph_bank\"}"),
                        Set.of()));
        assertFalse(
                run(
                        Map.of(
                                "assets/.prometeu/index.json",
                                "{\"assets\":[{\"root\":\"foo/../bar\"}]}"),
                        Set.of()));
    }

    @Test
    void invalidRegistryRemainsPartial() {
        assertFalse(run(Map.of("assets/.prometeu/index.json", "bad"), Set.of()));
    }

    @Test
    void cacheReusesSurfaceAndReleasesItOnSessionClose() {
        var reads = new AtomicInteger();
        var close = new AtomicReference<Runnable>();
        var inputs =
                new DiagnosticProjectInputs() {
                    public Object identity() {
                        return this;
                    }

                    public Object sessionIdentity() {
                        return this;
                    }

                    public AutoCloseable onClose(Runnable callback) {
                        close.set(callback);
                        return () -> {};
                    }

                    public Path projectRoot() {
                        return ROOT;
                    }

                    public Set<Path> files() {
                        return Set.of(Path.of("assets/.prometeu/index.json"));
                    }

                    public Set<Path> symbolicLinks() {
                        return Set.of();
                    }

                    public byte[] read(Path path) {
                        reads.incrementAndGet();
                        return "{\"assets\":[]}".getBytes(StandardCharsets.UTF_8);
                    }
                };
        var source =
                new HighlightSource(
                        ROOT.resolve("sample.pbs"), "", "PROJECT", "sample.pbs", "pbs", false);
        var snapshot = new DiagnosticSnapshot(source, List.of(), "id", true, Optional.of(inputs));
        var doc =
                new FrontendSourceDocument(
                        source.path(),
                        "",
                        "PROJECT",
                        "sample.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var input = new FrontendDiagnosticSnapshot(doc, List.of(doc), "id", true);
        var runner =
                new EditorDiagnosticRunner(
                        new FrontendProvider() {
                            public FrontendSpec specification() {
                                return null;
                            }

                            public FrontendPhaseService compiler() {
                                return null;
                            }
                        });
        FrontendDiagnosticProvider provider =
                (request, cancelled) ->
                        new FrontendDiagnosticResult(
                                FrontendDiagnosticStatus.PARTIAL, List.of(), List.of());
        runner.analyze(provider, input, snapshot, () -> false);
        assertEquals(2, reads.get());
        runner.analyze(provider, input, snapshot, () -> false);
        assertEquals(2, reads.get());
        close.get().run();
        runner.analyze(provider, input, snapshot, () -> false);
        assertEquals(4, reads.get());
    }

    private boolean run(Map<String, String> contents, Set<Path> links) {
        var files = new HashMap<Path, byte[]>();
        contents.forEach(
                (key, value) -> files.put(Path.of(key), value.getBytes(StandardCharsets.UTF_8)));
        var inputs =
                new DiagnosticProjectInputs() {
                    public Object identity() {
                        return this;
                    }

                    public Object sessionIdentity() {
                        return this;
                    }

                    public AutoCloseable onClose(Runnable callback) {
                        return () -> {};
                    }

                    public Path projectRoot() {
                        return ROOT;
                    }

                    public Set<Path> files() {
                        return files.keySet();
                    }

                    public Set<Path> symbolicLinks() {
                        return links;
                    }

                    public byte[] read(Path path) throws IOException {
                        if (path.toString().endsWith("huge.bin"))
                            throw new AssertionError("irrelevant binary was read");
                        if (!files.containsKey(path)) throw new IOException();
                        return files.get(path);
                    }
                };
        var source =
                new HighlightSource(
                        ROOT.resolve("sample.pbs"), "", "PROJECT", "sample.pbs", "pbs", false);
        var snapshot = new DiagnosticSnapshot(source, List.of(), "id", true, Optional.of(inputs));
        var doc =
                new FrontendSourceDocument(
                        source.path(),
                        "",
                        "PROJECT",
                        "sample.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var input = new FrontendDiagnosticSnapshot(doc, List.of(doc), "id", true);
        var observed = new boolean[1];
        new EditorDiagnosticRunner(
                        new FrontendProvider() {
                            public FrontendSpec specification() {
                                return null;
                            }

                            public FrontendPhaseService compiler() {
                                return null;
                            }
                        })
                .analyze(
                        (request, cancelled) -> {
                            observed[0] = request.projectSurface().isPresent();
                            return new FrontendDiagnosticResult(
                                    FrontendDiagnosticStatus.PARTIAL, List.of(), List.of());
                        },
                        input,
                        snapshot,
                        () -> false);
        return observed[0];
    }
}
