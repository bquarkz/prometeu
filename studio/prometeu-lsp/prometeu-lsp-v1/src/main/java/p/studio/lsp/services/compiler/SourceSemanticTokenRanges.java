package p.studio.lsp.services.compiler;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.lsp.messages.BaselineSemanticToken;

/** Projects frontend UTF-8 token spans to UTF-16 ranges, one per covered line. */
public final class SourceSemanticTokenRanges {
    private SourceSemanticTokenRanges() {}

    public static List<BaselineSemanticToken> project(
            String text, List<FrontendSemanticToken> tokens, int limit, Runnable checkCancelled) {
        checkCancelled.run();
        if (tokens.isEmpty() || limit <= 0) return List.of();
        final var positions = new DocumentPositionMapper(text, checkCancelled);
        final var mapped = new ArrayList<BaselineSemanticToken>();
        for (final var token : tokens) {
            checkCancelled.run();
            final var start = positions.positionOf(token.startOffset());
            final var end = positions.positionOf(token.endOffset());
            for (int line = start.line(); line <= end.line(); line++) {
                if (line % 256 == 0) checkCancelled.run();
                final int from = line == start.line() ? start.character() : 0;
                final int to = line == end.line() ? end.character() : positions.lineLength(line);
                if (to > from) {
                    mapped.add(
                            new BaselineSemanticToken(line, from, to - from, token.semanticKey()));
                    if (mapped.size() == limit) return List.copyOf(mapped);
                }
            }
        }
        return List.copyOf(mapped);
    }
}
