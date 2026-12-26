package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendDocumentationContext;
import p.studio.compiler.services.FrontendDocumentationResource;
import p.studio.compiler.services.FrontendSignature;
import p.studio.compiler.services.FrontendSignatureCompatibility;
import p.studio.compiler.services.FrontendSignatureHelpProvider;
import p.studio.compiler.services.FrontendSignatureHelpReason;
import p.studio.compiler.services.FrontendSignatureHelpResult;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.SignatureHelpCompatibility;
import p.studio.language.api.SignatureHelpDocumentationContext;
import p.studio.language.api.SignatureHelpDocumentationContext.InstalledResource;
import p.studio.language.api.SignatureHelpDocumentationContext.PublishedIndex;
import p.studio.language.api.SignatureHelpReason;

class FrontendSignatureHelpLanguageTest {
    @Test
    void preservesLanguageTriggersCaptureAndUnselectedCandidates() {
        var invoked = new AtomicBoolean();
        FrontendSignatureHelpProvider provider =
                new FrontendSignatureHelpProvider() {
                    public Set<String> triggerCharacters() {
                        return Set.of("[");
                    }

                    public Set<String> retriggerCharacters() {
                        return Set.of(";");
                    }

                    @Override
                    public FrontendSignatureHelpResult resolveDocumentation(
                            FrontendSignatureHelpResult result,
                            FrontendDocumentationContext context,
                            Locale locale,
                            BooleanSupplier cancelled) {
                        assertEquals("sdk", context.installed().getFirst().moduleProject());
                        assertEquals("index", context.published().getFirst().text());
                        assertEquals(
                                "f.doc",
                                result.signatures().getFirst().resource().orElseThrow().key());
                        assertEquals(
                                FrontendSignatureCompatibility.COMPATIBLE,
                                result.signatures().getFirst().compatibility());
                        return result;
                    }

                    public FrontendSignatureHelpResult resolve(
                            FrontendDeclarationSnapshot snapshot,
                            FrontendSignatureHelpReason reason,
                            BooleanSupplier cancelled) {
                        invoked.set(true);
                        assertEquals("f[😀", snapshot.sources().document().text());
                        assertEquals(2, snapshot.offsetUtf16());
                        assertFalse(snapshot.contextComplete());
                        assertFalse(cancelled.getAsBoolean());
                        assertEquals(FrontendSignatureHelpReason.EXPLICIT, reason);
                        return new FrontendSignatureHelpResult(
                                List.of(
                                        new FrontendSignature(
                                                "f(x)",
                                                List.of("x"),
                                                "doc",
                                                Optional.of(
                                                        new FrontendDocumentationResource(
                                                                Path.of("sample"),
                                                                "project",
                                                                List.of("module"),
                                                                "f.doc")),
                                                FrontendSignatureCompatibility.COMPATIBLE)),
                                OptionalInt.empty(),
                                0,
                                false,
                                true);
                    }
                };
        var language = new FrontendSignatureHelpLanguage(provider);
        var source =
                new HighlightSource(Path.of("sample"), "f[😀", "PROJECT", "sample", "other", false);
        var result =
                language.resolve(
                        new DeclarationSnapshot(
                                new HighlightSnapshot(source, List.of(source), "capture"),
                                2,
                                false),
                        SignatureHelpReason.EXPLICIT,
                        () -> false);
        assertEquals(Set.of("["), language.triggerCharacters());
        assertEquals(Set.of(";"), language.retriggerCharacters());
        assertTrue(invoked.get());
        assertTrue(result.activeSignature().isEmpty());
        assertFalse(result.complete());
        assertEquals("doc", result.candidates().getFirst().documentation());
        assertEquals(
                SignatureHelpCompatibility.COMPATIBLE,
                result.candidates().getFirst().compatibility());
        var resource = result.candidates().getFirst().resource().orElseThrow();
        assertEquals("f.doc", resource.key());
        assertEquals(List.of("module"), resource.modulePath());
        assertEquals(List.of("x"), result.candidates().getFirst().parameters());
        var resources =
                new SignatureHelpDocumentationContext(
                        Optional.empty(),
                        List.of(
                                new InstalledResource(
                                        "sdk", List.of(), "i18n/en.properties", "text")),
                        List.of(new PublishedIndex(Path.of("/dep"), "index")));
        assertEquals(
                result,
                language.resolveDocumentation(result, resources, Locale.ENGLISH, () -> false));
    }
}
