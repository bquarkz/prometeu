package p.studio.api.session;

import java.util.*;

public record Position(int line, int character) {
    public Position {
        if (line < 0 || character < 0) {
            throw new IllegalArgumentException("Negative document position");
        }
    }
}
