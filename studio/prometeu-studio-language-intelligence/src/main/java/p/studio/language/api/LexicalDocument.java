package p.studio.language.api;

import java.util.List;

public interface LexicalDocument extends AutoCloseable {
    List<LexicalSegment> analyze(String text, Runnable checkCancelled);

    List<LexicalSegment> update(
            String text,
            int offset,
            int removedLength,
            int insertedLength,
            Runnable checkCancelled);

    default LexicalResult analyzeResult(String text, Runnable checkCancelled) {
        return LexicalResult.full(text, analyze(text, checkCancelled));
    }

    default LexicalResult updateResult(
            String text,
            int offset,
            int removedLength,
            int insertedLength,
            Runnable checkCancelled) {
        return LexicalResult.full(
                text, update(text, offset, removedLength, insertedLength, checkCancelled));
    }

    void close();
}
