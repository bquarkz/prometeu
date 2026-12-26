package p.studio.language.api;

import java.util.List;

/** A declaration and its name selection, in end-exclusive UTF-16 offsets of the source. */
public record DocumentSymbol(
        String name,
        String kind,
        String detail,
        int startUtf16,
        int endUtf16,
        int selectionStartUtf16,
        int selectionEndUtf16,
        List<DocumentSymbol> children,
        boolean mutable) {
    public DocumentSymbol(
            String name,
            String kind,
            String detail,
            int startUtf16,
            int endUtf16,
            int selectionStartUtf16,
            int selectionEndUtf16,
            List<DocumentSymbol> children) {
        this(
                name,
                kind,
                detail,
                startUtf16,
                endUtf16,
                selectionStartUtf16,
                selectionEndUtf16,
                children,
                false);
    }

    public DocumentSymbol {
        children = List.copyOf(children);
    }

    public DocumentSymbol withChildren(List<DocumentSymbol> children) {
        return new DocumentSymbol(
                name,
                kind,
                detail,
                startUtf16,
                endUtf16,
                selectionStartUtf16,
                selectionEndUtf16,
                children,
                mutable);
    }
}
