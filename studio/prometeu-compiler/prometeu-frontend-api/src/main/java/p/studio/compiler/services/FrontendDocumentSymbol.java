package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendDocumentSymbol(
        String name,
        FrontendSymbolKind kind,
        String detail,
        int rangeStart,
        int rangeEnd,
        int selectionStart,
        int selectionEnd,
        List<FrontendDocumentSymbol> children,
        boolean mutable,
        FrontendSymbolPresentation presentation) {

    public FrontendDocumentSymbol(
            String name,
            FrontendSymbolKind kind,
            String detail,
            int rangeStart,
            int rangeEnd,
            int selectionStart,
            int selectionEnd,
            List<FrontendDocumentSymbol> children) {
        this(
                name,
                kind,
                detail,
                rangeStart,
                rangeEnd,
                selectionStart,
                selectionEnd,
                children,
                false);
    }

    public FrontendDocumentSymbol(
            String name,
            FrontendSymbolKind kind,
            String detail,
            int rangeStart,
            int rangeEnd,
            int selectionStart,
            int selectionEnd,
            List<FrontendDocumentSymbol> children,
            boolean mutable) {
        this(
                name,
                kind,
                detail,
                rangeStart,
                rangeEnd,
                selectionStart,
                selectionEnd,
                children,
                mutable,
                FrontendSymbolPresentation.DEFAULT);
    }

    public FrontendDocumentSymbol {
        Objects.requireNonNull(presentation);
        name = Objects.requireNonNull(name, "name").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("name must not be blank");
        Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail.trim();
        if (rangeStart < 0) {
            throw new IllegalArgumentException("rangeStart must not be negative");
        }
        if (rangeEnd < rangeStart) {
            throw new IllegalArgumentException("rangeEnd must not be before rangeStart");
        }
        if (selectionStart < 0) {
            throw new IllegalArgumentException("selectionStart must not be negative");
        }
        if (selectionEnd < selectionStart) {
            throw new IllegalArgumentException("selectionEnd must not be before selectionStart");
        }
        children = children == null ? List.of() : List.copyOf(children);
    }
}
