package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineCallHierarchyItem(
        String name,
        boolean method,
        String uri,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineCallHierarchyItem {
        name = Objects.requireNonNull(name, "name").trim();
        uri = Objects.requireNonNull(uri, "uri").trim();
        if (name.isEmpty() || uri.isEmpty()) {
            throw new IllegalArgumentException("call hierarchy item identity must not be blank");
        }
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException(
                    "call hierarchy range coordinates must not be negative");
        }
    }
}
