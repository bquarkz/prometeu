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
        return context(files, links, installed, published, Map.of(), Map.of());
    }

    private static FrontendDocumentationContext context(
            Map<Path, String> files,
            Set<Path> links,
            List<FrontendDocumentationContext.InstalledResource> installed,
            List<FrontendDocumentationContext.PublishedIndex> published,
            Map<Path, FrontendDocumentationContext.SourceScope> scopes,
            Map<Path, Path> dependencyRoots) {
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

            @Override
            public Optional<SourceScope> sourceScope(Path sourcePath) {
                return Optional.ofNullable(scopes.get(sourcePath));
            }

            @Override
            public Optional<Path> dependencyRoot(Path sourcePath) {
                return Optional.ofNullable(dependencyRoots.get(sourcePath));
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
        var hoverRequest =
                new FrontendDeclarationSnapshot(
                        request.sources(), caller.text().indexOf("at(1"), true);
        var hover = new PbsFrontendHoverProvider();
        assertEquals(
                "Posição no mundo",
                hover.hover(hoverRequest, captured, Locale.forLanguageTag("pt-BR"), () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        assertEquals(
                "Posição",
                hover.hover(hoverRequest, captured, Locale.forLanguageTag("pt-PT"), () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        assertEquals(
                "Position in the world.",
                hover.hover(hoverRequest, captured, Locale.ENGLISH, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        var declarationRequest =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                owner, List.of(caller, owner, barrel), "test"),
                        owner.text().indexOf("at(x: bool)"),
                        true);
        var constructor =
                hover.hover(
                                declarationRequest,
                                captured,
                                Locale.forLanguageTag("pt-BR"),
                                () -> false)
                        .candidates()
                        .getFirst();
        assertEquals(FrontendSymbolKind.CONSTRUCTOR, constructor.kind());
        assertEquals("Posição no mundo", constructor.documentation().text());
        assertEquals(1, constructor.signatures().size());
        assertTrue(constructor.signatures().getFirst().label().contains("bool"));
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
    void hoverUsesCapturedInstalledAndPublishedResources() {
        var installed =
                List.of(
                        new FrontendDocumentationContext.InstalledResource(
                                "core",
                                List.of("color"),
                                "i18n/pt-BR.properties",
                                "color.guide=@markdown:empty.md"),
                        new FrontendDocumentationContext.InstalledResource(
                                "core", List.of("color"), "i18n/empty.md", "  "),
                        new FrontendDocumentationContext.InstalledResource(
                                "core",
                                List.of("color"),
                                "i18n/pt.properties",
                                "color.guide=@markdown:color.md"),
                        new FrontendDocumentationContext.InstalledResource(
                                "core", List.of("color"), "i18n/color.md", "Cor"));
        var index =
                new FrontendDocumentationContext.PublishedIndex(
                        Path.of("/project/.studio/deps/lib"),
                        """
                        {"version":1,"resources":[
                          {"module":"@lib:color","locale":"pt-BR","key":"color.guide","format":"markdown","content":""},
                          {"module":"@lib:color","locale":"pt","key":"color.guide","format":"markdown","content":"Cor da biblioteca"}
                        ]}
                        """);
        var installedRequest = colorHover("/virtual/core/color/color.pbs", "CORE", "core");
        var publishedRequest =
                colorHover(
                        "/project/.studio/deps/lib/src/color/color.pbs", "STUDIO_MANAGED", "lib");
        var shadowedRequest = colorHover("/project/src/color/color.pbs", "PROJECT", "core");
        var captured = context(Map.of(), Set.of(), installed, List.of(index));
        var provider = new PbsFrontendHoverProvider();
        var locale = Locale.forLanguageTag("pt-BR");
        assertEquals(
                "Cor",
                provider.hover(installedRequest, captured, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        assertEquals(
                "Cor da biblioteca",
                provider.hover(publishedRequest, captured, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        assertTrue(
                provider.hover(shadowedRequest, captured, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .isBlank());
        var local =
                context(
                        Map.of(
                                Path.of("src/color/i18n/pt-BR.properties"),
                                "color.guide=@markdown:local.md",
                                Path.of("src/color/i18n/local.md"),
                                "Cor do projeto"),
                        Set.of(),
                        installed,
                        List.of(index));
        assertEquals(
                "Cor do projeto",
                provider.hover(shadowedRequest, local, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        var reservedPublished =
                new FrontendDocumentationContext.PublishedIndex(
                        index.root(), index.text().replace("@lib:color", "@core:color"));
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolveDocumentation(
                                request(
                                        "core",
                                        List.of("color"),
                                        publishedRequest.sources().document().path(),
                                        "color.guide"),
                                context(Map.of(), Set.of(), installed, List.of(reservedPublished)),
                                locale,
                                () -> false);
        assertEquals("Cor da biblioteca", result.signatures().getFirst().documentation());

        var missing =
                provider.hover(
                        installedRequest,
                        context(Map.of(), Set.of(), List.of(), List.of()),
                        locale,
                        () -> false);
        assertTrue(missing.complete());
        assertTrue(missing.candidates().getFirst().documentation().isBlank());
        var ambiguous =
                provider.hover(
                        publishedRequest,
                        context(Map.of(), Set.of(), installed, List.of(index, index)),
                        locale,
                        () -> false);
        assertFalse(ambiguous.complete());
        assertTrue(ambiguous.candidates().getFirst().documentation().isBlank());
    }

    @Test
    void hoverUsesAdmittedOriginWhenDependencyRootOverlapsProjectSources() {
        var local = colorHover("/project/src/lib/support/color/color.pbs", "STUDIO_MANAGED", "lib");
        var dependency =
                colorHover("/project/src/lib/src/color/color.pbs", "STUDIO_MANAGED", "lib");
        var index =
                new FrontendDocumentationContext.PublishedIndex(
                        Path.of("/project/src/lib"),
                        """
                        {"version":1,"resources":[
                          {"module":"@lib:color","locale":"pt","key":"color.guide","format":"markdown","content":"Cor da biblioteca"}
                        ]}
                        """);
        var scopes =
                Map.of(
                        local.sources().document().path(),
                                FrontendDocumentationContext.SourceScope.PROJECT,
                        dependency.sources().document().path(),
                                FrontendDocumentationContext.SourceScope.DEPENDENCIES);
        var files =
                Map.of(
                        Path.of("src/lib/support/color/i18n/pt.properties"),
                                "color.guide=@markdown:local.md",
                        Path.of("src/lib/support/color/i18n/local.md"), "Cor do projeto",
                        Path.of("src/lib/src/color/i18n/pt.properties"),
                                "color.guide=@markdown:incorrect.md",
                        Path.of("src/lib/src/color/i18n/incorrect.md"),
                                "Recurso sem origem verificada");
        var provider = new PbsFrontendHoverProvider();
        var locale = Locale.forLanguageTag("pt");
        var outer =
                new FrontendDocumentationContext.PublishedIndex(
                        index.root().getParent(),
                        index.text().replace("Cor da biblioteca", "Índice externo"));
        var roots = Map.of(dependency.sources().document().path(), index.root());
        var captured = context(files, Set.of(), List.of(), List.of(outer, index), scopes, roots);
        assertEquals(
                "Cor do projeto",
                provider.hover(local, captured, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        assertEquals(
                "Cor da biblioteca",
                provider.hover(dependency, captured, locale, () -> false)
                        .candidates()
                        .getFirst()
                        .documentation()
                        .text());
        var missingIndex =
                provider.hover(
                        dependency,
                        context(files, Set.of(), List.of(), List.of(outer), scopes, roots),
                        locale,
                        () -> false);
        assertFalse(missingIndex.complete());
        assertTrue(missingIndex.candidates().getFirst().documentation().isBlank());
    }

    private static FrontendDeclarationSnapshot colorHover(
            String path, String origin, String owner) {
        var content = "[Doc(code=\"color.guide\")] declare struct Color(pub red: int) {}";
        var source =
                new FrontendSourceDocument(
                        Path.of(path),
                        content,
                        origin,
                        "color.pbs",
                        "pbs",
                        true,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        owner,
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        return new FrontendDeclarationSnapshot(
                new FrontendHighlightSnapshot(source, List.of(source), "test"),
                content.indexOf("Color"),
                true);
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
