package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsSdkPositionalConstructorDocumentationTest {
    private static final String SDK_SOURCE = "/installed/sdk/mem/main.pbs";
    private static final String GUIDE_KEY = "buffer.guide";

    @Test
    void showsTheBundledBufferDocumentationThroughAnAlias() throws IOException {
        String text = bundled("main.pbs");
        var direct = resolve(text, "MemcardBuffer", "MemcardBuffer");
        var aliased = resolve(text, "MemcardBuffer as Buffer", "Buffer");

        assertEquals(1, direct.signatures().size());
        assertEquals(1, aliased.signatures().size());
        for (var result : List.of(direct, aliased)) {
            var candidate = result.signatures().getFirst();
            assertEquals(List.of("capacity: int"), candidate.parameterLabels());
            assertTrue(
                    candidate.documentation().startsWith("Fixed-capacity zero-initialized bytes"));
            assertTrue(candidate.resource().isEmpty());
        }
    }

    @Test
    void resolvesLocalizedDocumentationInTheInstalledOwnersModule() throws IOException {
        String text =
                bundled("main.pbs")
                        .replaceFirst(
                                "\\[Doc\\(markdown = ",
                                "[Doc(code = \"" + GUIDE_KEY + "\", markdown = ");
        var direct = resolve(text, "MemcardBuffer", "MemcardBuffer");
        var aliased = resolve(text, "MemcardBuffer as Buffer", "Buffer");
        assertEquals(1, direct.signatures().size());
        assertEquals(1, aliased.signatures().size());
        var base = aliased.signatures().getFirst();
        var resource =
                new FrontendDocumentationResource(
                        Path.of(SDK_SOURCE), "sdk", List.of("mem"), GUIDE_KEY);
        assertEquals(resource, direct.signatures().getFirst().resource().orElseThrow());
        assertEquals(resource, base.resource().orElseThrow());

        var localized =
                new PbsFrontendSignatureHelpProvider()
                        .resolveDocumentation(
                                aliased,
                                installedDocumentation(),
                                Locale.forLanguageTag("pt-BR"),
                                () -> false)
                        .signatures()
                        .getFirst();
        assertEquals("Buffer de capacidade fixa.", localized.documentation());
        assertEquals(base.resource(), localized.resource());
        assertEquals(base.label(), localized.label());
        assertEquals(base.parameterLabels(), localized.parameterLabels());
    }

    private static FrontendSignatureHelpResult resolve(
            String sdkSource, String importItem, String name) throws IOException {
        var caller =
                source(
                        "/project/src/main.pbs",
                        "import { "
                                + importItem
                                + " } from @sdk:mem; fn run() { new "
                                + name
                                + "(16); }",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var installed =
                source(
                        SDK_SOURCE,
                        sdkSource,
                        "SDK",
                        "sdk",
                        List.of("mem"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "/installed/sdk/mem/mod.barrel",
                        bundled("mod.barrel"),
                        "SDK",
                        "sdk",
                        List.of("mem"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                caller, List.of(caller, installed, barrel), "test"),
                        caller.text().indexOf("(16)") + 1,
                        true);
        return new PbsFrontendSignatureHelpProvider()
                .resolve(snapshot, FrontendSignatureHelpReason.EXPLICIT, () -> false);
    }

    private static FrontendSourceDocument source(
            String path,
            String text,
            String origin,
            String moduleProject,
            List<String> modulePath,
            FrontendSourceRole role) {
        var file = Path.of(path);
        return new FrontendSourceDocument(
                file,
                text,
                origin,
                file.getFileName().toString(),
                "pbs",
                origin.equals("SDK"),
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                moduleProject,
                modulePath,
                role);
    }

    private static String bundled(String name) throws IOException {
        try (var stream =
                Objects.requireNonNull(
                        PbsSdkPositionalConstructorDocumentationTest.class.getResourceAsStream(
                                "/game/stdlib/1/sdk/mem/" + name))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static FrontendDocumentationContext installedDocumentation() {
        return new FrontendDocumentationContext() {
            public Path projectRoot() {
                return Path.of("/project");
            }

            public Set<Path> files() {
                return Set.of();
            }

            public Set<Path> symbolicLinks() {
                return Set.of();
            }

            public byte[] read(Path path) throws IOException {
                throw new IOException(path.toString());
            }

            public List<InstalledResource> installed() {
                return List.of(
                        new InstalledResource(
                                "sdk",
                                List.of("mem"),
                                "i18n/pt-BR.properties",
                                GUIDE_KEY + "=@markdown:guide.md"),
                        new InstalledResource(
                                "sdk",
                                List.of("mem"),
                                "i18n/guide.md",
                                "Buffer de capacidade fixa."),
                        new InstalledResource(
                                "sdk", List.of("collections"), "i18n/guide.md", "Outro módulo"));
            }

            public List<PublishedIndex> published() {
                return List.of();
            }
        };
    }
}
