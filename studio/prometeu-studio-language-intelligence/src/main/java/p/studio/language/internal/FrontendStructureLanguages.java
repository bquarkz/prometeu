package p.studio.language.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendDocumentSymbolsProvider;
import p.studio.compiler.services.FrontendFoldingProvider;
import p.studio.compiler.services.FrontendStructuralSelectionProvider;
import p.studio.compiler.services.FrontendStructureDocument;
import p.studio.compiler.services.FrontendSymbolPresentation;
import p.studio.language.api.DocumentSymbol;
import p.studio.language.api.DocumentSymbolsLanguage;
import p.studio.language.api.FoldingLanguage;
import p.studio.language.api.FoldingRegion;
import p.studio.language.api.StructuralSelectionLanguage;
import p.studio.language.api.StructuralSelectionRange;
import p.studio.language.api.StructureDocument;
import p.studio.language.api.StructureResult;
import p.studio.language.api.StructureStatus;
import p.studio.language.api.SymbolPresentation;

final class FrontendStructureLanguages {
    private FrontendStructureLanguages() {}

    static DocumentSymbolsLanguage symbols(FrontendDocumentSymbolsProvider provider) {
        return (document, cancelled) -> {
            check(cancelled);
            var result = provider.analyze(input(document), cancelled);
            check(cancelled);
            var status = StructureStatus.valueOf(result.status().name());
            if (result.items().isEmpty()) return new StructureResult<>(status, List.of());
            var offsets = new Offsets(document.text(), cancelled);
            var items = symbols(result.items(), offsets, cancelled);
            return new StructureResult<>(
                    offsets.rejected ? StructureStatus.PARTIAL : status, items);
        };
    }

    static FoldingLanguage folding(FrontendFoldingProvider provider) {
        return (document, cancelled) -> {
            check(cancelled);
            var result = provider.analyze(input(document), cancelled);
            check(cancelled);
            var status = StructureStatus.valueOf(result.status().name());
            if (result.items().isEmpty()) return new StructureResult<>(status, List.of());
            var offsets = new Offsets(document.text(), cancelled);
            var items = new ArrayList<FoldingRegion>();
            for (var fold : result.items()) {
                check(cancelled);
                int start = offsets.at(fold.startOffset());
                int end = offsets.at(fold.endOffset());
                if (start >= 0 && end > start)
                    items.add(new FoldingRegion(start, end, fold.identity()));
            }
            return new StructureResult<>(
                    offsets.rejected ? StructureStatus.PARTIAL : status, items);
        };
    }

    static StructuralSelectionLanguage selection(FrontendStructuralSelectionProvider provider) {
        return (document, anchor, caret, cancelled) -> {
            check(cancelled);
            var text = document.text();
            if (!boundary(text, anchor) || !boundary(text, caret))
                return new StructureResult<>(StructureStatus.FAILED, List.of());
            var offsets = new Offsets(text, cancelled);
            var result =
                    provider.analyze(
                            input(document),
                            offsets.byteAt(anchor, cancelled),
                            offsets.byteAt(caret, cancelled),
                            cancelled);
            check(cancelled);
            var status = StructureStatus.valueOf(result.status().name());
            if (status != StructureStatus.COMPLETE && status != StructureStatus.PARTIAL)
                return new StructureResult<>(status, List.of());
            var items = new ArrayList<StructuralSelectionRange>();
            int lower = Math.min(anchor, caret);
            int upper = Math.max(anchor, caret);
            for (var range : result.items()) {
                check(cancelled);
                int start = offsets.at(range.startOffset());
                int end = offsets.at(range.endOffset());
                if (start == lower && end == upper) continue;
                if (start < 0
                        || start > lower
                        || end < upper
                        || end <= start
                        || lower == upper && end == upper) {
                    offsets.rejected = true;
                    continue;
                }
                items.add(new StructuralSelectionRange(start, end));
                lower = start;
                upper = end;
            }
            return new StructureResult<>(
                    offsets.rejected ? StructureStatus.PARTIAL : status, items);
        };
    }

    private static boolean boundary(String text, int offset) {
        return offset >= 0
                && offset <= text.length()
                && !(offset > 0
                        && offset < text.length()
                        && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset)));
    }

    private static List<DocumentSymbol> symbols(
            List<FrontendDocumentSymbol> raw, Offsets offsets, BooleanSupplier cancelled) {
        var items = new ArrayList<DocumentSymbol>();
        for (var symbol : raw) {
            check(cancelled);
            int start = offsets.at(symbol.rangeStart());
            int end = offsets.at(symbol.rangeEnd());
            int selectionStart = offsets.at(symbol.selectionStart());
            int selectionEnd = offsets.at(symbol.selectionEnd());
            if (start < 0
                    || end < start
                    || selectionStart < start
                    || selectionEnd < selectionStart
                    || selectionEnd > end) {
                offsets.rejected = true;
                continue;
            }
            items.add(
                    new DocumentSymbol(
                            symbol.name(),
                            symbol.kind().name(),
                            symbol.detail(),
                            start,
                            end,
                            selectionStart,
                            selectionEnd,
                            symbols(symbol.children(), offsets, cancelled),
                            symbol.mutable(),
                            presentation(symbol.presentation())));
        }
        return items;
    }

    static SymbolPresentation presentation(FrontendSymbolPresentation presentation) {
        return new SymbolPresentation(
                presentation.declaration(), presentation.kindLabel(), presentation.modifier());
    }

    private static FrontendStructureDocument input(StructureDocument document) {
        return new FrontendStructureDocument(
                document.path(), document.text(), document.origin(), document.moduleSurface());
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    static final class Offsets {
        private final int[] byByte;
        private boolean rejected;

        Offsets(String source, BooleanSupplier cancelled) {
            byByte = new int[source.getBytes(StandardCharsets.UTF_8).length + 1];
            Arrays.fill(byByte, -1);
            int bytes = 0;
            for (int i = 0; i < source.length(); ) {
                check(cancelled);
                byByte[bytes] = i;
                int cp = source.codePointAt(i);
                // The UTF-8 encoder replaces an unpaired surrogate with one ASCII byte.
                if (cp <= 0x7f || cp >= 0xd800 && cp <= 0xdfff) bytes++;
                else if (cp <= 0x7ff) bytes += 2;
                else if (cp <= 0xffff) bytes += 3;
                else bytes += 4;
                i += Character.charCount(cp);
            }
            byByte[bytes] = source.length();
        }

        private int byteAt(int utf16, BooleanSupplier cancelled) {
            for (int i = 0; i < byByte.length; i++) {
                check(cancelled);
                if (byByte[i] == utf16) return i;
            }
            throw new IllegalArgumentException("Invalid UTF-16 boundary");
        }

        int at(int offset) {
            int value = offset >= 0 && offset < byByte.length ? byByte[offset] : -1;
            if (value < 0) rejected = true;
            return value;
        }
    }
}
