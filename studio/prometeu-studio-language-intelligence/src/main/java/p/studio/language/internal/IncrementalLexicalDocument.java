package p.studio.language.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.language.api.LexicalDocument;
import p.studio.language.api.LexicalResult;
import p.studio.language.api.LexicalSegment;

final class IncrementalLexicalDocument implements LexicalDocument {
    private final FrontendLexicalScanner scanner;

    IncrementalLexicalDocument(FrontendLexicalScanner scanner) {
        this.scanner = scanner;
    }

    private String text;
    private List<LexicalSegment> segments = List.of();
    private boolean closed;

    public List<LexicalSegment> analyze(String text, Runnable checkCancelled) {
        return analyzeResult(text, checkCancelled).segments();
    }

    public LexicalResult analyzeResult(String text, Runnable checkCancelled) {
        ensureOpen();
        var result = scan(text, 0, List.of(), checkCancelled, null, 0, 0, new int[] {-1});
        this.text = text;
        this.segments = result;
        return LexicalResult.full(text, result);
    }

    public List<LexicalSegment> update(
            String text,
            int offset,
            int removedLength,
            int insertedLength,
            Runnable checkCancelled) {
        return updateResult(text, offset, removedLength, insertedLength, checkCancelled).segments();
    }

    public LexicalResult updateResult(
            String text,
            int offset,
            int removedLength,
            int insertedLength,
            Runnable checkCancelled) {
        ensureOpen();
        if (!scanner.supportsLineBasedRestart()) return analyzeResult(text, checkCancelled);
        if (this.text == null
                || offset < 0
                || removedLength < 0
                || insertedLength < 0
                || offset + removedLength > this.text.length()
                || offset + insertedLength > text.length()
                || this.text.length() - removedLength + insertedLength != text.length()
                || !this.text.regionMatches(0, text, 0, offset)
                || !this.text.regionMatches(
                        offset + removedLength,
                        text,
                        offset + insertedLength,
                        this.text.length() - offset - removedLength)) {
            return analyzeResult(text, checkCancelled);
        }
        if (this.text.equals(text)) return analyzeResult(text, checkCancelled);
        String base = this.text;
        int[] matched = {-1};
        int restart = new FrontendLexicalLanguage(scanner).safeRestart(this.text, segments, offset);
        var prefix = new ArrayList<LexicalSegment>();
        for (var segment : segments) {
            if (segment.end() <= restart) prefix.add(segment);
            else break;
        }
        var result =
                scan(
                        text,
                        restart,
                        prefix,
                        checkCancelled,
                        segments,
                        offset + insertedLength,
                        insertedLength - removedLength,
                        matched);
        int baseConvergence = matched[0] < 0 ? -1 : segments.get(matched[0]).end();
        int convergence =
                baseConvergence < 0 ? -1 : baseConvergence + insertedLength - removedLength;
        var lexicalResult =
                new LexicalResult(
                        base,
                        text,
                        restart,
                        convergence < 0 ? text.length() : convergence,
                        baseConvergence,
                        convergence,
                        result);
        this.text = text;
        this.segments = result;
        return lexicalResult;
    }

    private List<LexicalSegment> scan(
            String text,
            int offset,
            List<LexicalSegment> prefix,
            Runnable checkCancelled,
            List<LexicalSegment> old,
            int changedEnd,
            int shift,
            int[] matched) {
        var result = new ArrayList<>(prefix);
        var oldStarts = new HashMap<Integer, Integer>();
        if (old != null) {
            for (int i = 0; i < old.size(); i++) oldStarts.put(old.get(i).start() + shift, i);
        }
        var layout =
                scanner.scan(
                        text,
                        offset,
                        checkCancelled,
                        token -> {
                            if (old == null || token.start() < changedEnd) return false;
                            var index = oldStarts.get(token.start());
                            if (index != null) {
                                var segment = old.get(index);
                                if (segment.end() + shift == token.end()
                                        && segment.category().equals(token.category())
                                        && java.util.Objects.equals(
                                                segment.styleKey(), token.styleKey())) {
                                    matched[0] = index;
                                    return true;
                                }
                            }
                            return false;
                        });
        int cursor = offset;
        for (var token : layout) {
            if (cursor < token.start())
                result.add(new LexicalSegment(cursor, token.start(), "plain"));
            result.add(
                    new LexicalSegment(
                            token.start(), token.end(), token.category(), token.styleKey()));
            cursor = token.end();
        }
        if (matched[0] >= 0) {
            for (int i = matched[0] + 1; i < old.size(); i++) {
                var segment = old.get(i);
                result.add(
                        new LexicalSegment(
                                segment.start() + shift,
                                segment.end() + shift,
                                segment.category(),
                                segment.styleKey()));
            }
        } else if (cursor < text.length()) {
            result.add(new LexicalSegment(cursor, text.length(), "plain"));
        }
        return List.copyOf(result);
    }

    public void close() {
        closed = true;
        text = null;
        segments = List.of();
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Document closed");
    }
}
