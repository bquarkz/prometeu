package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsSignatureDocumentationTest {
    private static FrontendSignatureHelpResult request(
            String owner, List<String> module, Path source, String key) {
        return new FrontendSignatureHelpResult(
                List.of(
                        new FrontendSignature(
                                "run()",
                                List.of(),
                                "original",
                                Optional.of(
                                        new FrontendDocumentationResource(
                                                source, owner, module, key)))),
                OptionalInt.empty(),
                0,
                true,
                true);
    }

    private static FrontendDocumentationContext context(
            Map<Path, String> files,
            Set<Path> links,
            List<FrontendDocumentationContext.InstalledResource> installed,
            List<FrontendDocumentationContext.PublishedIndex> published) {
        return new FrontendDocumentationContext() {
            public Path projectRoot() {
                return Path.of("/project");
            }

            public Set<Path> files() {
                return files.keySet();
            }

            public Set<Path> symbolicLinks() {
                return links;
            }

            public byte[] read(Path path) throws IOException {
                if (!files.containsKey(path)) throw new IOException();
                return files.get(path).getBytes(StandardCharsets.UTF_8);
            }

            public List<InstalledResource> installed() {
                return installed;
            }

            public List<PublishedIndex> published() {
                return published;
            }
        };
    }

    @Test
    void namedConstructorUsesItsImportedTypeDocumentationAndLocale() {
        var owner =
                projectSource(
                        "/project/src/geometry/position.pbs",
                        "geometry",
                        """
                        [Doc(code = "position.guide", markdown = \"\"\"Position in the world.\"\"\")]
                        declare struct Position(pub x: int) {
                            ctor at(x: int) { this.x = x; }
                            ctor at(x: bool) { this.x = 0; }
                        }
                        """,
                        FrontendSourceRole.SOURCE);
        var barrel =
                projectSource(
                        "/project/src/geometry/mod.barrel",
                        "geometry",
                        "pub struct Position;",
                        FrontendSourceRole.MODULE_SURFACE);
        var caller =
                projectSource(
                        "/project/src/game/main.pbs",
                        "game",
                        """
                        import { Position as Location } from @demo:geometry;
                        fn main() { new Location.at(1); }
                        """,
                        FrontendSourceRole.SOURCE);
        var caret = caller.text().indexOf("at(1") + "at(".length();
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                caller, List.of(caller, owner, barrel), "test"),
                        caret,
                        true);
        var provider = new PbsFrontendSignatureHelpProvider();
        var result = provider.resolve(request, FrontendSignatureHelpReason.EXPLICIT, () -> false);
        assertEquals(2, result.signatures().size());
        for (var signature : result.signatures()) {
            assertEquals("Position in the world.", signature.documentation());
            assertEquals(
                    new FrontendDocumentationResource(
                            owner.path(), "demo", List.of("geometry"), "position.guide"),
                    signature.resource().orElseThrow());
        }

        var captured =
                context(
                        Map.of(
                                Path.of("src/geometry/i18n/pt.properties"),
                                "position.guide=@markdown:position-pt.md",
                                Path.of("src/geometry/i18n/position-pt.md"),
                                "Posição",
                                Path.of("src/geometry/i18n/pt-BR.properties"),
                                "position.guide=@markdown:position-pt-BR.md",
                                Path.of("src/geometry/i18n/position-pt-BR.md"),
                                "Posição no mundo",
                                Path.of("src/game/i18n/pt-BR.properties"),
                                "position.guide=@markdown:position-pt-BR.md",
                                Path.of("src/game/i18n/position-pt-BR.md"),
                                "Documentation of the caller"),
                        Set.of(),
                        List.of(),
                        List.of());
        for (var translation :
                Map.of(
                                "pt-BR",
                                "Posição no mundo",
                                "pt-PT",
                                "Posição",
                                "en",
                                "Position in the world.")
                        .entrySet()) {
            var localized =
                    provider.resolveDocumentation(
                            result,
                            captured,
                            Locale.forLanguageTag(translation.getKey()),
                            () -> false);
            assertEquals(result.activeParameter(), localized.activeParameter());
            for (int i = 0; i < result.signatures().size(); i++) {
                var before = result.signatures().get(i);
                var after = localized.signatures().get(i);
                assertEquals(translation.getValue(), after.documentation());
                assertEquals(before.label(), after.label());
                assertEquals(before.compatibility(), after.compatibility());
                assertEquals(before.resource(), after.resource());
            }
        }

        var competing =
                projectSource(
                        caller.path().toString(),
                        "game",
                        caller.text()
                                + """
                                [Doc(markdown = \"\"\"Local Location.\"\"\")]
                                declare struct Location() { ctor at(x: int) {} }
                                """,
                        FrontendSourceRole.SOURCE);
        var ambiguous =
                provider.resolve(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(
                                        competing, List.of(competing, owner, barrel), "test"),
                                caret,
                                true),
                        FrontendSignatureHelpReason.EXPLICIT,
                        () -> false);
        assertFalse(ambiguous.complete());
        assertTrue(ambiguous.signatures().isEmpty());
    }

    private static FrontendSourceDocument projectSource(
            String path, String module, String text, FrontendSourceRole role) {
        var file = Path.of(path);
        return new FrontendSourceDocument(
                file,
                text,
                "PROJECT",
                file.getFileName().toString(),
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "demo",
                List.of(module),
                role);
    }

    @Test
    void resolvesProjectLocalizedAndRejectsTraversal() {
        var files =
                Map.of(
                        Path.of("src/game/i18n/pt.properties"),
                        "guide.key=@markdown:guide.md",
                        Path.of("src/game/i18n/guide.md"),
                        "Documentação");
        var req =
                request(
                        "game",
                        List.of("game"),
                        Path.of("/project/src/game/main.pbs"),
                        "guide.key");
        var ctx = context(files, Set.of(), List.of(), List.of());
        var provider = new PbsFrontendSignatureHelpProvider();
        assertEquals(
                "Documentação",
                provider.resolveDocumentation(req, ctx, Locale.forLanguageTag("pt-BR"), () -> false)
                        .signatures()
                        .getFirst()
                        .documentation());
        var escaped =
                context(
                        Map.of(
                                Path.of("src/game/i18n/pt.properties"),
                                "guide.key=@markdown:../secret.md",
                                Path.of("src/game/secret.md"),
                                "secret"),
                        Set.of(),
                        List.of(),
                        List.of());
        assertFalse(
                provider.resolveDocumentation(
                                req, escaped, Locale.forLanguageTag("pt"), () -> false)
                        .complete());
    }

    @Test
    void installedUsesCapturedModule() {
        var installed =
                List.of(
                        new FrontendDocumentationContext.InstalledResource(
                                "core",
                                List.of("color"),
                                "i18n/pt.properties",
                                "color.rgb=@markdown:rgb.md"),
                        new FrontendDocumentationContext.InstalledResource(
                                "core", List.of("color"), "i18n/rgb.md", "Cor RGB"));
        var req =
                request(
                        "core",
                        List.of("color"),
                        Path.of("/virtual/core/color/main.pbs"),
                        "color.rgb");
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolveDocumentation(
                                req,
                                context(Map.of(), Set.of(), installed, List.of()),
                                Locale.forLanguageTag("pt-BR"),
                                () -> false);
        assertEquals("Cor RGB", result.signatures().getFirst().documentation());
    }

    @Test
    void resolvesPublishedIndexAndRejectsDuplicate() {
        var json =
                "{\"version\":1,\"resources\":[{\"module\":\"@lib:math\",\"locale\":\"pt\",\"key\":\"math.f\",\"format\":\"markdown\",\"content\":\"Texto\"}]}";
        var index =
                new FrontendDocumentationContext.PublishedIndex(
                        Path.of("/project/.studio/deps/lib"), json);
        var req =
                request(
                        "lib",
                        List.of("math"),
                        Path.of("/project/.studio/deps/lib/src/math/main.pbs"),
                        "math.f");
        var provider = new PbsFrontendSignatureHelpProvider();
        var result =
                provider.resolveDocumentation(
                        req,
                        context(Map.of(), Set.of(), List.of(), List.of(index)),
                        Locale.forLanguageTag("pt"),
                        () -> false);
        assertEquals("Texto", result.signatures().getFirst().documentation());
        var duplicates =
                json.replace(
                        "]}",
                        "," + json.substring(json.indexOf("[{") + 1, json.length() - 2) + "]}");
        assertFalse(
                provider.resolveDocumentation(
                                req,
                                context(
                                        Map.of(),
                                        Set.of(),
                                        List.of(),
                                        List.of(
                                                new FrontendDocumentationContext.PublishedIndex(
                                                        index.root(), duplicates))),
                                Locale.forLanguageTag("pt"),
                                () -> false)
                        .complete());
    }

    @Test
    void refusesSymbolicLinkAndInvalidatedRead() {
        var files =
                Map.of(
                        Path.of("src/game/i18n/pt.properties"),
                        "guide.key=@markdown:linked/guide.md",
                        Path.of("src/game/i18n/linked/guide.md"),
                        "stale");
        var req =
                request(
                        "game",
                        List.of("game"),
                        Path.of("/project/src/game/main.pbs"),
                        "guide.key");
        var provider = new PbsFrontendSignatureHelpProvider();
        assertFalse(
                provider.resolveDocumentation(
                                req,
                                context(
                                        files,
                                        Set.of(Path.of("src/game/i18n/linked")),
                                        List.of(),
                                        List.of()),
                                Locale.forLanguageTag("pt"),
                                () -> false)
                        .complete());
        var base = context(files, Set.of(), List.of(), List.of());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        FrontendDocumentationContext changing =
                new FrontendDocumentationContext() {
                    public Path projectRoot() {
                        return base.projectRoot();
                    }

                    public Set<Path> files() {
                        return base.files();
                    }

                    public Set<Path> symbolicLinks() {
                        return base.symbolicLinks();
                    }

                    public List<InstalledResource> installed() {
                        return base.installed();
                    }

                    public List<PublishedIndex> published() {
                        return base.published();
                    }

                    public byte[] read(Path path) throws IOException {
                        if (path.endsWith("guide.md")) {
                            entered.countDown();
                            try {
                                if (!release.await(5, TimeUnit.SECONDS))
                                    throw new IOException("timeout");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException(interrupted);
                            }
                            throw new IOException("invalidated");
                        }
                        return base.read(path);
                    }
                };
        var future =
                CompletableFuture.supplyAsync(() ->
                        provider.resolveDocumentation(
                                req, changing, Locale.forLanguageTag("pt"), () -> false));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        } finally {
            release.countDown();
        }
        var result = future.join();
        assertFalse(result.complete());
        assertEquals("original", result.signatures().getFirst().documentation());
    }

    @Test
    void regionalComplementPrecedesBaseProducer() {
        var files =
                Map.of(
                        Path.of("src/game/i18n/pt.properties"), "guide.key=@markdown:base.md",
                        Path.of("src/game/i18n/base.md"), "base",
                        Path.of("i18n/complements/game/game/pt-BR.properties"),
                                "guide.key=@markdown:br.md",
                        Path.of("i18n/complements/game/game/br.md"), "regional");
        var req =
                request(
                        "game",
                        List.of("game"),
                        Path.of("/project/src/game/main.pbs"),
                        "guide.key");
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolveDocumentation(
                                req,
                                context(files, Set.of(), List.of(), List.of()),
                                Locale.forLanguageTag("pt-BR"),
                                () -> false);
        assertTrue(result.complete());
        assertEquals("regional", result.signatures().getFirst().documentation());
    }
}
