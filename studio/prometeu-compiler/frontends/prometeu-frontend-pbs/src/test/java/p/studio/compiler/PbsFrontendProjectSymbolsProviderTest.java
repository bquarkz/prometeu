package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendStructureStatus;

class PbsFrontendProjectSymbolsProviderTest {
    private final PbsFrontendProjectSymbolsProvider provider =
            new PbsFrontendProjectSymbolsProvider();

    @Test
    void searchesCapturedClosedAndOverlaySourcesWithDistinctHomonyms() {
        var closed = source("closed.pbs", "fn find() {}", "PROJECT");
        var overlay = source("open.pbs", "// 🐧\nfn find() {}\nfn changed() {}", "PROJECT");
        var dependency = source("dependency.pbs", "fn find() {}", "PROJECT");
        var installed = source("sdk.pbs", "fn find() -> int;", "SDK");
        var matches =
                provider.search(
                        List.of(closed, overlay, dependency, installed), "FIND", () -> false);

        assertEquals(4, matches.items().size());
        assertEquals(4, matches.items().stream().map(item -> item.path()).distinct().count());
        var selected =
                matches.items().stream()
                        .filter(item -> item.path().equals(overlay.path()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                "find",
                new String(
                        overlay.text().getBytes(StandardCharsets.UTF_8),
                        selected.startOffset(),
                        selected.endOffset() - selected.startOffset(),
                        StandardCharsets.UTF_8));
        assertEquals(
                1,
                provider.search(List.of(closed, overlay), "changed", () -> false).items().size());
    }

    @Test
    void returnsOnlyConfirmedMatchesWithSyntaxErrorsOrCollidingSourceKeys() {
        var broken = source("broken.pbs", "fn keep() {}\nfn broken(", "PROJECT");
        var duplicate = source("dup.pbs", "fn colliding() {}", "PROJECT");
        var result = provider.search(List.of(broken, duplicate, duplicate), "", () -> false);

        assertEquals(FrontendStructureStatus.PARTIAL, result.status());
        assertTrue(result.items().stream().anyMatch(symbol -> symbol.name().equals("keep")));
        assertFalse(result.items().stream().anyMatch(symbol -> symbol.name().equals("colliding")));
        assertThrows(
                CancellationException.class,
                () -> provider.search(List.of(broken), "", () -> true));
    }

    private static FrontendSourceDocument source(String path, String text, String origin) {
        return new FrontendSourceDocument(
                Path.of(path),
                text,
                origin,
                path,
                "pbs",
                !origin.equals("PROJECT"),
                new FrontendEditorialContext(null, null, null));
    }
}
