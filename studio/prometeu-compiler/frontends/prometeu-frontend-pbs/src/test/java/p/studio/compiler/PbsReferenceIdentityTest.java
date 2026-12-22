package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.semantics.PbsSourceBindings;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

class PbsReferenceIdentityTest {
    @Test
    void usesSourcePathsToSeparateIdenticalSpansAndRejectsSyntheticFiles() {
        var source =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        "",
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null));
        var context =
                new PbsDeclarationContext(
                        List.of(),
                        new PbsSourceBindings(Map.of()),
                        Map.of(
                                new FileId(1),
                                Path.of("first.pbs"),
                                new FileId(2),
                                Path.of("second.pbs")),
                        Map.of(),
                        Map.of(),
                        false);
        var document =
                new PbsReferenceDocument(
                        source, null, context, null, Map.of(), false, null, null, null);
        var first = PbsReferenceIdentity.of(document, new Span(new FileId(1), 0, 3));
        var second = PbsReferenceIdentity.of(document, new Span(new FileId(2), 0, 3));
        assertNotEquals(first, second);
        assertNull(PbsReferenceIdentity.of(document, new Span(FileId.none(), 0, 3)));
        assertEquals(
                source.path(),
                PbsReferenceIdentity.of(document, new Span(new FileId(Integer.MAX_VALUE), 0, 3))
                        .sourceKey());
    }
}
