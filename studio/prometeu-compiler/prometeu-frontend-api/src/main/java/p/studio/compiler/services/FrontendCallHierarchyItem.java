package p.studio.compiler.services;

import java.util.Objects;

public record FrontendCallHierarchyItem(
        String name,
        boolean method,
        int startOffset,
        int endOffset) {

    public FrontendCallHierarchyItem {
        name = Objects.requireNonNull(name, "name").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("call hierarchy range is invalid");
        }
    }
}
