package p.studio.language.api;

import java.util.List;

public interface LexicalLanguage {
    LexicalDocument create();

    /** Earliest offset whose lexical classification may change; zero is the safe fallback. */
    default int safeRestart(String text, List<LexicalSegment> segments, int offset) {
        return 0;
    }
}
