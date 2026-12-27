package p.studio.language.api;

import java.util.List;
import java.util.Objects;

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
        boolean mutable,
        SymbolPresentation presentation) {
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

    public DocumentSymbol(
            String name,
            String kind,
            String detail,
            int startUtf16,
            int endUtf16,
            int selectionStartUtf16,
            int selectionEndUtf16,
            List<DocumentSymbol> children,
            boolean mutable) {
        this(
                name,
                kind,
                detail,
                startUtf16,
                endUtf16,
                selectionStartUtf16,
                selectionEndUtf16,
                children,
                mutable,
                SymbolPresentation.DEFAULT);
    }

    public DocumentSymbol {
        Objects.requireNonNull(presentation);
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
                mutable,
                presentation);
    }
}
