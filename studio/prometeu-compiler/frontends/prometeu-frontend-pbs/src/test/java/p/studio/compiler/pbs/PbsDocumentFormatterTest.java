package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.FrontendDocumentLayout.Indentation;

class PbsDocumentFormatterTest {

    @Test
    void indentsOnlyWhereBraceOrParenNestingChanges() {
        final String source =
                """
                fn length(value: int) -> int {
                return value;
                }
                fn other() -> int {
                return 1;
                }
                """;

        final String formatted = PbsDocumentFormatter.format(source);

        assertEquals(
                """
                fn length(value: int) -> int {
                    return value;
                }
                fn other() -> int {
                    return 1;
                }
                """,
                formatted);
        assertTrue(formatted.indexOf("fn length") < formatted.indexOf("fn other"));
        assertFalse(formatted.contains("\nreturn value;\nreturn 1;"));
    }

    @Test
    void leavesDocTextBlockInteriorAndTrailingCommentUntouched() {
        final String source =
                """
                [Doc(markdown = \"\"\"
                  hello
                \"\"\")]
                fn length() -> int { // keep
                return 1;
                }
                """;

        final String formatted = PbsDocumentFormatter.format(source);

        assertTrue(formatted.contains("  hello\n"));
        assertTrue(formatted.contains("fn length() -> int { // keep"));
        assertTrue(formatted.contains("\n    return 1;\n"));
    }

    @Test
    void preservesOpaquePayloadsAndPhysicalLineEndingsWithProjectWidths() {
        String source =
                "\uFEFFfn f() {\r\n\tlet note = \"😀 {\r\n  payload\r\n"
                        + "\t\";\r\n  // { }\r\n\t[Doc(markdown = \"\"\"\r\n  payload\r\n"
                        + "\t\"\"\")]\r\n}";
        for (int width : new int[] {2, 8}) {
            String prefix = " ".repeat(width);
            String expected =
                    "\uFEFFfn f() {\r\n"
                            + prefix
                            + "let note = \"😀 {\r\n  payload\r\n"
                            + "\t\";\r\n"
                            + prefix
                            + "// { }\r\n"
                            + prefix
                            + "[Doc(markdown = \"\"\"\r\n  payload\r\n"
                            + "\t\"\"\")]\r\n}";
            var layout = PbsDocumentFormatter.prepare(source, () -> {});
            String formatted = layout.format(new Indentation(false, width), () -> {}).orElseThrow();
            assertEquals(expected, formatted);
            var fixed = PbsDocumentFormatter.prepare(formatted, () -> {});
            assertTrue(fixed.warnings(new Indentation(false, width), 10, () -> {}).isEmpty());
            assertEquals(
                    formatted, fixed.format(new Indentation(false, width), () -> {}).orElseThrow());
        }
    }

    @Test
    void unfinishedOpaqueTokensAndEmbeddedBomKeepTheirMeaning() {
        for (String opener : new String[] {"\"", "\"\"\""}) {
            String source = "fn f() {\n" + opener + "😀\n\t{\n  }";
            var layout = PbsDocumentFormatter.prepare(source, () -> {});
            assertEquals(
                    "fn f() {\n    " + opener + "😀\n\t{\n  }",
                    layout.format(new Indentation(false, 4), () -> {}).orElseThrow());
            assertTrue(
                    layout.afterOpening(source.indexOf('{', source.indexOf(opener)) + 1).isEmpty());
            assertTrue(layout.beforeClosing(source.lastIndexOf('}'), "}").isEmpty());
            assertTrue(layout.afterInsertingOpening(source.length(), "{").isEmpty());
        }
        String embedded = " \uFEFF {\n}";
        assertEquals(embedded, PbsDocumentFormatter.format(embedded));
    }

    @Test
    void sharesBlockDepthAcrossGestureCandidatesAndWarnings() {
        String source = "fn f() {\n  if yes\n        \n} // {";
        var layout = PbsDocumentFormatter.prepare(source, () -> {});
        int opened = source.indexOf('{') + 1;
        int insertion = source.indexOf("\n", source.indexOf("if"));
        int closer = source.indexOf("\n", insertion + 1);
        assertEquals(1, layout.afterOpening(opened).orElseThrow());
        assertEquals(2, layout.afterInsertingOpening(insertion, "{").orElseThrow());
        assertEquals(0, layout.beforeClosing(closer, "}").orElseThrow());
        assertTrue(layout.afterInsertingOpening(source.length(), "{").isEmpty());
        assertEquals(1, layout.warnings(new Indentation(false, 4), 10, () -> {}).size());
        assertTrue(layout.warnings(new Indentation(false, 2), 10, () -> {}).isEmpty());
    }

    @Test
    void reusesLexicalContextForAChangedLineInALargeDocument() {
        String prefix = "// unchanged source context\n".repeat(1600) + "fn f() {\n";
        String source = prefix + "    if yes }\n";
        var layout = PbsDocumentFormatter.prepare(source, () -> {});
        int insertOffset = source.lastIndexOf('}');

        assertEquals(2, layout.afterInsertingOpening(insertOffset, "{").orElseThrow());
        assertEquals(2, layout.afterEditingLine(prefix.length(), "    if no {").orElseThrow());
        assertTrue(layout.afterEditingLine(prefix.length(), "    // {").isEmpty());
        assertTrue(layout.afterEditingLine(prefix.length(), "    let s = \"{").isEmpty());

        String docPrefix = prefix + "[Doc(markdown = \"\"\"\n";
        var withDoc = PbsDocumentFormatter.prepare(docPrefix + "    prose\n\"\"\")]\n}", () -> {});
        assertTrue(withDoc.afterEditingLine(docPrefix.length(), "    prose {").isEmpty());
    }

    @Test
    void formatsAndWarnsInTabsWhenTheProjectUsesTabs() {
        var indentation = new Indentation(true, 8);
        String source = "fn f() {\n if yes {\n  return;\n }\n}";
        String expected = "fn f() {\n\tif yes {\n\t\treturn;\n\t}\n}";
        var layout = PbsDocumentFormatter.prepare(source, () -> {});
        assertEquals(expected, layout.format(indentation, () -> {}).orElseThrow());
        var warnings = layout.warnings(indentation, 10, () -> {});
        assertEquals(3, warnings.size());
        assertEquals("Expected 1 tab of indentation", warnings.getFirst().message());
        assertTrue(
                PbsDocumentFormatter.prepare(expected, () -> {})
                        .warnings(indentation, 10, () -> {})
                        .isEmpty());
    }
}
