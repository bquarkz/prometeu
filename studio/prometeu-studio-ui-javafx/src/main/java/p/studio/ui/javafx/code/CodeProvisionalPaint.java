package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import p.studio.editor.CodeTextSplice;

/** Maps the last applied colors through textual replacements without claiming lexical validity. */
final class CodeProvisionalPaint {
    private CodeProvisionalPaint() {}

    static List<CodeMarkup.Span> after(List<CodeMarkup.Span> spans, CodeTextSplice splice) {
        var mapped = new ArrayList<CodeMarkup.Span>();
        int shift = splice.inserted().length() - (splice.end() - splice.start());
        for (var span : spans) {
            int prefixEnd = Math.min(span.end(), splice.start());
            if (span.start() < prefixEnd) {
                mapped.add(new CodeMarkup.Span(span.start(), prefixEnd, span.style()));
            }
            int suffixStart = Math.max(span.start(), splice.end());
            if (suffixStart < span.end()) {
                mapped.add(
                        new CodeMarkup.Span(suffixStart + shift, span.end() + shift, span.style()));
            }
        }
        return List.copyOf(mapped);
    }
}
