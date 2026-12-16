package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineCallSite(
        BaselineCallHierarchyItem item,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineCallSite {
        item = Objects.requireNonNull(item, "item");
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("call site coordinates must not be negative");
        }
    }
}
