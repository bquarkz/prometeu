package p.studio.language.internal;

import java.util.List;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.language.api.LexicalDocument;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.LexicalSegment;

final class FrontendLexicalLanguage implements LexicalLanguage {
    private final FrontendLexicalScanner scanner;

    FrontendLexicalLanguage(FrontendLexicalScanner scanner) {
        this.scanner = scanner;
    }

    public LexicalDocument create() {
        return new IncrementalLexicalDocument(scanner);
    }

    public int safeRestart(String text, List<LexicalSegment> segments, int offset) {
        if (!scanner.supportsLineBasedRestart() || offset < 0 || offset > text.length()) return 0;
        int line = text.lastIndexOf('\n', Math.max(-1, offset - 1));
        int restart = line < 0 ? 0 : text.lastIndexOf('\n', line - 1) + 1;
        for (var segment : segments) {
            if (segment.start() < restart && segment.end() > restart) {
                restart = segment.start();
                break;
            }
        }
        int preceding = 0;
        for (int i = segments.size() - 1; i >= 0 && preceding < 2; i--) {
            var segment = segments.get(i);
            if (segment.end() <= restart) {
                restart = segment.start();
                preceding++;
            }
        }
        return restart;
    }
}
