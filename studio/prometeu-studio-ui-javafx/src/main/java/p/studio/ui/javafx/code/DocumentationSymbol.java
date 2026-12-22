package p.studio.ui.javafx.code;

import java.util.*;

public record DocumentationSymbol(
        String name,
        String qualifiedName,
        String detail,
        String origin,
        String markdown,
        DefinitionTarget target,
        boolean publicApi) {
    public DocumentationSymbol(
            String name,
            String qualifiedName,
            String detail,
            String origin,
            String markdown,
            DefinitionTarget target) {
        this(name, qualifiedName, detail, origin, markdown, target, false);
    }
}
