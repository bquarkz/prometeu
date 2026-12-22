package p.studio.compiler;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.services.*;
import p.studio.utilities.structures.ReadOnlyList;

/** Completion contexts use the lexer and the parser's captured import, never edited source. */
final class PbsImportCompletion {
    private PbsImportCompletion() {}

    static FrontendCompletionResult complete(
            String text,
            int caret,
            int byteOffset,
            ReadOnlyList<PbsToken> tokens,
            PbsAst.File ast,
            PbsDeclarationContext context,
            boolean complete,
            Runnable check) {
        // A missing alias makes the parser discard the import. The lexer still gives an
        // unambiguous `identifier as` pair inside the named-import braces.
        for (int i = 2; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() != PbsTokenKind.AS
                    || token.end() > byteOffset
                    || tokens.get(i - 1).kind() != PbsTokenKind.IDENTIFIER) continue;
            if (i + 1 >= tokens.size()
                    || (tokens.get(i + 1).kind() != PbsTokenKind.RIGHT_BRACE
                            && tokens.get(i + 1).kind() != PbsTokenKind.COMMA)
                    || byteOffset > tokens.get(i + 1).start()) continue;
            int left = i - 2;
            while (left >= 0
                    && tokens.get(left).kind() != PbsTokenKind.LEFT_BRACE
                    && tokens.get(left).kind() != PbsTokenKind.SEMICOLON) left--;
            if (left <= 0 || tokens.get(left - 1).kind() != PbsTokenKind.IMPORT) continue;
            return result(
                    text,
                    caret,
                    caret,
                    caret,
                    List.of(tokens.get(i - 1).lexeme()),
                    complete,
                    "alias");
        }
        for (var imp : ast.imports()) {
            check.run();
            int first = -1;
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i).start() == imp.span().getStart()
                        && tokens.get(i).kind() == PbsTokenKind.IMPORT) {
                    first = i;
                    break;
                }
            }
            if (first < 0) continue;
            int last = first + 1;
            while (last < tokens.size()
                    && tokens.get(last).kind() != PbsTokenKind.SEMICOLON
                    && tokens.get(last).kind() != PbsTokenKind.EOF
                    && tokens.get(last).kind() != PbsTokenKind.IMPORT) last++;
            int statementEnd = last < tokens.size() ? tokens.get(last).start() : byteOffset;
            if (byteOffset < tokens.get(first).end() || byteOffset > statementEnd) continue;
            int left = -1, right = -1, from = -1, at = -1;
            for (int i = first + 1; i < last; i++) {
                var kind = tokens.get(i).kind();
                if (kind == PbsTokenKind.LEFT_BRACE && left < 0) left = i;
                else if (kind == PbsTokenKind.RIGHT_BRACE && right < 0) right = i;
                else if (kind == PbsTokenKind.FROM && from < 0) from = i;
                else if (kind == PbsTokenKind.AT && at < 0) at = i;
            }
            if (at >= 0 && byteOffset >= tokens.get(at).start()) {
                int endIndex = at;
                while (endIndex + 1 < last) {
                    var kind = tokens.get(endIndex + 1).kind();
                    if (kind != PbsTokenKind.IDENTIFIER
                            && kind != PbsTokenKind.STRING_LITERAL
                            && kind != PbsTokenKind.COLON
                            && kind != PbsTokenKind.SLASH) break;
                    endIndex++;
                }
                int start = PbsFrontendCompletionProvider.utf16(text, tokens.get(at).start());
                int end = PbsFrontendCompletionProvider.utf16(text, tokens.get(endIndex).end());
                if (start < 0 || end < caret) return null;
                var labels = new ArrayList<String>();
                for (var module : context.exports().keySet()) {
                    check.run();
                    if (module.size() < 2) continue;
                    labels.add(
                            "@"
                                    + PbsSourceNames.project(module.getFirst())
                                    + ":"
                                    + String.join("/", module.subList(1, module.size())));
                }
                labels.sort(String::compareTo);
                return result(text, caret, start, end, labels, complete, "module");
            }
            if (left >= 0
                    && byteOffset >= tokens.get(left).end()
                    && (right < 0 || byteOffset <= tokens.get(right).start())) {
                int current = -1, previous = left;
                for (int i = left + 1; i < (right < 0 ? last : right); i++) {
                    var token = tokens.get(i);
                    if (token.kind() == PbsTokenKind.COMMENT
                            || token.kind() == PbsTokenKind.STRING_LITERAL) {
                        if (byteOffset >= token.start() && byteOffset <= token.end())
                            return empty(caret, complete);
                    }
                    if (token.kind() == PbsTokenKind.IDENTIFIER
                            && token.start() <= byteOffset
                            && byteOffset <= token.end()) current = i;
                    if (token.end() <= byteOffset && i != current) previous = i;
                }
                int start = caret, end = caret;
                if (current >= 0) {
                    start = PbsFrontendCompletionProvider.utf16(text, tokens.get(current).start());
                    end = PbsFrontendCompletionProvider.utf16(text, tokens.get(current).end());
                    previous = current - 1;
                }
                if (start < 0 || end < caret) return null;
                if (previous > left && tokens.get(previous).kind() == PbsTokenKind.AS) {
                    if (previous - 1 <= left
                            || tokens.get(previous - 1).kind() != PbsTokenKind.IDENTIFIER)
                        return empty(caret, complete);
                    return result(
                            text,
                            caret,
                            start,
                            end,
                            List.of(tokens.get(previous - 1).lexeme()),
                            complete,
                            "alias");
                }
                if (imp.moduleRef() == null || imp.moduleRef().project() == null)
                    return empty(caret, complete);
                var module = new ArrayList<String>();
                module.add(imp.moduleRef().project());
                module.addAll(imp.moduleRef().pathSegments().asList());
                return result(
                        text,
                        caret,
                        start,
                        end,
                        context.exports().getOrDefault(module, List.of()),
                        complete,
                        "import");
            }
            return empty(caret, complete);
        }
        return null;
    }

    private static FrontendCompletionResult result(
            String text,
            int caret,
            int start,
            int end,
            List<String> labels,
            boolean complete,
            String kind) {
        String prefix = text.substring(start, caret);
        var items =
                labels.stream()
                        .filter(label -> label.startsWith(prefix))
                        .map(label ->
                                new FrontendCompletionItem(
                                        kind + ":" + label,
                                        label,
                                        "",
                                        new FrontendCompletionEdit(
                                                start, caret, label, start + label.length()),
                                        new FrontendCompletionEdit(
                                                start, end, label, start + label.length())))
                        .toList();
        return new FrontendCompletionResult(
                complete ? FrontendCompletionStatus.COMPLETE : FrontendCompletionStatus.PARTIAL,
                start,
                caret,
                items);
    }

    private static FrontendCompletionResult empty(int caret, boolean complete) {
        return new FrontendCompletionResult(
                complete ? FrontendCompletionStatus.COMPLETE : FrontendCompletionStatus.PARTIAL,
                caret,
                caret,
                List.of());
    }
}
