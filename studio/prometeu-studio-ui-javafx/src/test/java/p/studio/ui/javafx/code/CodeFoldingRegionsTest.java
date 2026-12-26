package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.language.api.FoldingRegion;

class CodeFoldingRegionsTest {
    @Test
    void keepsNestedRegionsAndDropsCrossingAndSingleLineRanges() {
        var regions =
                CodeFoldingRegions.project(
                        "🙂a\nb\nc\nd\ne\n",
                        List.of(
                                region(0, 10, "outer"),
                                region(4, 8, "inner"),
                                region(6, 12, "crosses"),
                                region(0, 3, "single"),
                                region(1, 8, "splitsSurrogate"),
                                region(4, 99, "outside")));

        assertEquals(
                List.of(
                        new CodeFoldingRegions.Region(0, 3, Optional.of("outer")),
                        new CodeFoldingRegions.Region(1, 2, Optional.of("inner"))),
                regions);
    }

    @Test
    void carriesCollapseOnlyToUniqueConfirmedIdentitiesAfterAnEdit() {
        var first =
                CodeFoldingRegions.project(
                        "a\nb\nc\nd\n", List.of(region(0, 4, "keep"), region(4, 8, "ambiguous")));
        var remembered = CodeFoldingRegions.identities(Set.copyOf(first));
        var second =
                CodeFoldingRegions.project(
                        "header\na\nb\nc\nd\ne\nf\n",
                        List.of(
                                region(7, 11, "keep"),
                                region(11, 15, "ambiguous"),
                                region(15, 19, "ambiguous"),
                                new FoldingRegion(7, 15, Optional.empty())));

        var restored = CodeFoldingRegions.reconcile(second, remembered);
        assertEquals(Set.of(new CodeFoldingRegions.Region(1, 2, Optional.of("keep"))), restored);
        assertTrue(
                second.stream().filter(r -> r.first() >= 3).allMatch(r -> r.identity().isEmpty()));
    }

    @Test
    void keepsDeclarationIdentityWhenItsAnonymousBodyHasTheSameVisualRange() {
        var document = "fn f() {\n    work();\n}";
        var declaration = region(0, document.length(), "function");
        var body = new FoldingRegion(document.indexOf('{'), document.length(), Optional.empty());
        var expected = new CodeFoldingRegions.Region(0, 2, Optional.of("function"));
        assertEquals(
                List.of(expected),
                CodeFoldingRegions.project(document, List.of(declaration, body)));
        assertEquals(
                List.of(expected),
                CodeFoldingRegions.project(document, List.of(body, declaration)));
        assertEquals(
                List.of(new CodeFoldingRegions.Region(0, 2, Optional.empty())),
                CodeFoldingRegions.project(
                        document, List.of(declaration, region(3, document.length(), "other"))));
    }

    private static FoldingRegion region(int start, int end, String identity) {
        return new FoldingRegion(start, end, Optional.of(identity));
    }
}
