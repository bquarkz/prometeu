package p.studio.compiler.services;

import java.util.Objects;

public record FrontendCallSite(
        FrontendCallHierarchyItem item,
        int startOffset,
        int endOffset) {

    public FrontendCallSite {
        item = Objects.requireNonNull(item, "item");
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("call site range is invalid");
        }
    }
}
