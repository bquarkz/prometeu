package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialSignature;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendCompletionProvider implements FrontendCompletionProvider {
    static final List<String> COMPLETION_TRIGGERS = List.of(".", "@", "/", ":", "-");
    private static final Set<String> TRIGGER_CHARACTERS = Set.copyOf(COMPLETION_TRIGGERS);

    @Override
    public boolean triggersAutomatically(int codePoint) {
        return PbsLexer.isIdentifierPart(codePoint)
                || FrontendCompletionProvider.super.triggersAutomatically(codePoint);
    }

    @Override
    public Set<String> triggerCharacters() {
        return TRIGGER_CHARACTERS;
    }

    @Override
    public FrontendCompletionResult complete(
            FrontendCompletionRequest request, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        try {
            check.run();
            String text = request.sources().document().text();
            int caret = request.caretUtf16();
            if (!validUtf16(text)) return empty(FrontendCompletionStatus.UNAVAILABLE, caret);
            if (caret != request.anchorUtf16())
                return empty(FrontendCompletionStatus.UNAVAILABLE, caret);
            int byteOffset = text.substring(0, caret).getBytes(StandardCharsets.UTF_8).length;
            var id = new FileId(Integer.MAX_VALUE);
            var tokens = PbsLexer.lex(text, id, DiagnosticSink.empty(), Integer.MAX_VALUE, check);
            var document = request.sources().document();
            var mode =
                    document.origin().equals("CORE") || document.origin().equals("SDK")
                            ? PbsParser.ParseMode.INTERFACE_MODULE
                            : PbsParser.ParseMode.ORDINARY;
            var parsed = PbsParser.parseForPresentation(tokens, id, mode, check);
            var holder = new PbsDeclarationContext[1];
            PbsHighlightImports.captureCompletion(
                    request.sources(), parsed.file(), check, context -> holder[0] = context);
            if (holder[0] == null) return empty(FrontendCompletionStatus.UNAVAILABLE, caret);
            var context = holder[0];
            var importResult =
                    PbsImportCompletion.complete(
                            text,
                            caret,
                            byteOffset,
                            tokens,
                            parsed.file(),
                            context,
                            request.contextComplete() && !context.incomplete(),
                            check);
            if (importResult != null) return importResult;
            var completion =
                    new PbsEditorialSupportService()
                            .completionWithBindings(
                                    text,
                                    parsed.file(),
                                    ReadOnlyList.wrap(context.supplemental()),
                                    byteOffset,
                                    check,
                                    context.bindings(),
                                    request.trigger() == FrontendCompletionTrigger.EXPLICIT);
            int start = utf16(text, completion.start());
            int end = utf16(text, completion.end());
            if (start < 0 || end < caret || start > caret)
                return empty(FrontendCompletionStatus.UNAVAILABLE, caret);
            var items = new ArrayList<FrontendCompletionItem>();
            for (var candidate : completion.candidates()) {
                check.run();
                if (!candidate.label().startsWith(completion.prefix())) continue;
                if (candidate.signatures().size() <= 1) {
                    items.add(item(candidate, text, start, end, caret));
                    continue;
                }
                var labels = new HashSet<String>();
                for (var signature : candidate.signatures()) {
                    check.run();
                    if (labels.add(signature.label()))
                        items.add(item(candidate, text, start, end, caret, signature));
                }
            }
            return new FrontendCompletionResult(
                    request.contextComplete() && !context.incomplete()
                            ? FrontendCompletionStatus.COMPLETE
                            : FrontendCompletionStatus.PARTIAL,
                    start,
                    caret,
                    items);
        } catch (CancellationException ex) {
            return empty(FrontendCompletionStatus.CANCELLED, request.caretUtf16());
        }
    }

    // Unknown arity leaves the caret inside the confirmed callable invocation.
    static FrontendCompletionItem item(
            PbsEditorialCompletionCandidate candidate, String text, int start, int end, int caret) {
        var signature = candidate.signatures().isEmpty() ? null : candidate.signatures().getFirst();
        return item(candidate, text, start, end, caret, signature);
    }

    private static FrontendCompletionItem item(
            PbsEditorialCompletionCandidate candidate,
            String text,
            int start,
            int end,
            int caret,
            PbsEditorialSignature signature) {
        boolean callable =
                candidate.kind() == PbsEditorialSymbolKind.FUNCTION
                        || candidate.kind() == PbsEditorialSymbolKind.METHOD;
        int next = end;
        while (next < text.length() && Character.isWhitespace(text.charAt(next))) next++;
        boolean hasParen = next < text.length() && text.charAt(next) == '(';
        String insert = candidate.label() + (callable && !hasParen ? "()" : "");
        boolean args =
                signature == null
                        ? !Boolean.FALSE.equals(candidate.requiresArguments())
                        : !signature.parameterLabels().isEmpty();
        int enterCaret = start + insert.length() - (callable && !hasParen && args ? 1 : 0);
        int tabCaret = enterCaret;
        if (callable && hasParen) {
            int target = next + 1;
            if (!args && target < text.length() && text.charAt(target) == ')') target++;
            enterCaret = target + insert.length() - (caret - start);
            tabCaret = target + insert.length() - (end - start);
        }
        var enter = new FrontendCompletionEdit(start, caret, insert, enterCaret);
        var tab = new FrontendCompletionEdit(start, end, insert, tabCaret);
        String id = candidate.kind() + ":" + candidate.label();
        return new FrontendCompletionItem(
                signature == null ? id : id + ":" + signature.label(),
                candidate.label(),
                signature == null ? candidate.detail() : signature.label(),
                enter,
                tab);
    }

    private static FrontendCompletionResult empty(FrontendCompletionStatus status, int caret) {
        return new FrontendCompletionResult(status, caret, caret, List.of());
    }

    private static boolean validUtf16(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
            } else if (Character.isLowSurrogate(ch)) return false;
        }
        return true;
    }

    static int utf16(String text, int bytes) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            if (count == bytes) return i;
            int cp = text.codePointAt(i);
            count += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        return count == bytes ? text.length() : -1;
    }
}
