package p.studio.lsp.services.compiler;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSourceDocument;

class ExternalSourceRegistryTest {
    private FrontendSourceDocument source(String text) {
        return new FrontendSourceDocument(
                Path.of("/virtual/stdlib/sdk/main.pbs"),
                text,
                "bundled",
                "sdk/main.pbs",
                "pbs",
                true,
                new FrontendEditorialContext(new Object(), null, new Object()));
    }

    @Test
    void readersShareRevisionWithoutSharingReleaseAndUnknownIdentitiesAreRejected() {
        try (var registry = new ExternalSourceRegistry();
                var otherProject = new ExternalSourceRegistry()) {
            final var source = source("// á 😀\r\nfn f() {}\r\n");
            final String one = registry.connect(null, false), two = registry.connect(null, false);
            final String uri = registry.register(one, source);
            assertEquals(uri, registry.register(two, source));
            registry.retain(one, uri);
            registry.release(one, uri);
            assertThrows(IllegalStateException.class, () -> registry.read(one, uri));
            assertSame(source.context(), registry.source(two, uri).context());
            assertEquals(source.text(), registry.read(two, uri).text());
            assertThrows(
                    IllegalStateException.class,
                    () -> otherProject.read(otherProject.connect(null, false), uri));
            assertThrows(
                    IllegalStateException.class, () -> registry.read(two, "file:///etc/passwd"));
            registry.release(two, uri);
            assertThrows(IllegalStateException.class, () -> registry.read(two, uri));
        }
    }

    @Test
    void disconnectedDocumentsRequireRevalidationAndChangedRevisionCannotReplaceText() {
        try (var registry = new ExternalSourceRegistry()) {
            final String consumer = registry.connect(null, false);
            final var old = source("old");
            final String uri = registry.register(consumer, old);
            registry.retain(consumer, uri);
            registry.disconnect(consumer);
            assertThrows(IllegalStateException.class, () -> registry.read(consumer, uri));
            registry.connect(consumer, false);
            assertThrows(IllegalStateException.class, () -> registry.read(consumer, uri));
            assertThrows(
                    IllegalStateException.class,
                    () -> registry.revalidate(consumer, uri, p -> Optional.of(source("new"))));
            assertEquals(
                    "old",
                    registry.revalidate(consumer, uri, p -> Optional.of(source("old"))).text());
        }
    }

    @Test
    void taskConsumerOutlivesTransportButNotTaskOrProject() {
        final var registry = new ExternalSourceRegistry();
        final String consumer = registry.connect(null, true);
        final var snapshot = source("source");
        final String uri = registry.register(consumer, snapshot);
        registry.retain(consumer, uri);
        registry.disconnect(consumer);
        registry.connect(consumer, true);
        assertThrows(IllegalStateException.class, () -> registry.source(consumer, uri));
        registry.revalidate(consumer, uri, p -> Optional.of(source("source")));
        assertSame(snapshot, registry.source(consumer, uri));
        registry.release(consumer, null);
        assertThrows(IllegalStateException.class, () -> registry.connect(consumer, true));
        final String next = registry.connect(null, true);
        registry.register(next, snapshot);
        registry.close();
        assertThrows(IllegalStateException.class, () -> registry.read(next, uri));
    }

    @Test
    void generatedOriginMetadataSerializesWithoutFilesystemInternals() {
        var base = source("fn generated() {}");
        var generated =
                new FrontendSourceDocument(
                        base.path(),
                        base.text(),
                        "generated",
                        base.name(),
                        "pbs",
                        true,
                        base.context(),
                        List.of(
                                new FrontendSourceDocument.OriginSpan(
                                        0,
                                        10,
                                        Path.of("/project/assets/bank/animations.studio.json"),
                                        "/animators/0/id",
                                        "12345678-1234-1234-1234-123456789abc")),
                        "generator-revision");
        try (var registry = new ExternalSourceRegistry()) {
            String consumer = registry.connect(null, false);
            String uri = registry.register(consumer, generated);
            String json = new Gson().toJson(registry.read(consumer, uri));
            assertTrue(json.contains("file:///project/assets/bank/animations.studio.json"));
            assertTrue(json.contains("/animators/0/id"));
        }
    }

    @Test
    void cancelledOrUnopenedNavigationDoesNotRetainASnapshot() {
        try (var registry = new ExternalSourceRegistry()) {
            final String consumer = registry.connect(null, true);
            final String uri = registry.register(consumer, source("unused"));
            registry.disconnect(consumer);
            registry.connect(consumer, true);
            assertThrows(
                    IllegalStateException.class,
                    () -> registry.revalidate(consumer, uri, p -> Optional.of(source("unused"))));
        }
    }
}
