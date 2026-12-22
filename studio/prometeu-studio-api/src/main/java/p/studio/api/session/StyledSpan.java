package p.studio.api.session;

import java.util.*;

public record StyledSpan(Position start, Position end, TokenStyle style, String semanticKey) {
    public StyledSpan(Position start, Position end, TokenStyle style) {
        this(start, end, style, "");
    }

    public StyledSpan {
        Objects.requireNonNull(semanticKey, "semanticKey");
    }
}
