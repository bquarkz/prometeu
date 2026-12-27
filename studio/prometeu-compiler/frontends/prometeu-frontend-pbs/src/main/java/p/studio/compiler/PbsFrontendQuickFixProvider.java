package p.studio.compiler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsQuickFixCollector;
import p.studio.compiler.services.FrontendQuickFixProvider;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

final class PbsFrontendQuickFixProvider implements FrontendQuickFixProvider {
    @Override
    public Result resolve(
            FrontendSourceDocument source, List<Problem> problems, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        if (source.readOnly() || source.sourceRole() == FrontendSourceRole.UNKNOWN)
            return new Result(Status.UNAVAILABLE, List.of());
        if (problems.isEmpty() || source.sourceRole() != FrontendSourceRole.SOURCE)
            return new Result(Status.COMPLETE, List.of());

        var text = source.text();
        var id = new FileId(0);
        var mode =
                switch (source.origin()) {
                    case "SDK", "CORE" -> PbsParser.ParseMode.INTERFACE_MODULE;
                    default -> PbsParser.ParseMode.ORDINARY;
                };
        var sink = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(text, id, sink, Integer.MAX_VALUE, check);
        var ast = PbsParser.parse(tokens, id, sink, mode, check);
        var offsets = PbsFrontendDiagnosticProvider.offsets(source, check);
        var repairs = new ArrayList<Repair>();
        if (sink.hasErrors()) {
            // Validate both the diagnostic and the proposed result with the parser. Other
            // syntax problems can make its recovery position unsuitable for a repair.
            if (sink.errorCount() == 1) {
                for (var diagnostic : sink) {
                    check.run();
                    if (!diagnostic.getCode().equals("E_PARSE_EXPECTED_TOKEN")) continue;
                    var span = diagnostic.getSpan();
                    var start = offsets.get(span.getStart());
                    var end = offsets.get(span.getEnd());
                    if (start == null || end == null) continue;
                    var matches =
                            matching(
                                    problems,
                                    diagnostic.getCode(),
                                    diagnostic.getReportedPhase(),
                                    diagnostic.getTemplateId(),
                                    diagnostic.getPlaceholders(),
                                    start,
                                    end,
                                    check);
                    if (matches.isEmpty()) continue;
                    String replacement;
                    String title;
                    String titleKey;
                    Integer insertion;
                    if (diagnostic.getMessage().startsWith("Expected ';' after ")) {
                        int previousEnd = previousTokenEnd(tokens, span.getStart(), check);
                        insertion = offsets.get((long) previousEnd);
                        title = "Insert missing semicolon";
                        titleKey = "quickFix.insertSemicolon";
                        replacement = ";";
                    } else if (start == text.length()
                            && end.equals(start)
                            && diagnostic.getMessage().startsWith("Expected '}' to end block")) {
                        insertion = start;
                        title = "Close block";
                        titleKey = "quickFix.closeBlock";
                        replacement = text.endsWith("\n") || text.endsWith("\r") ? "}" : "\n}";
                    } else continue;
                    if (insertion == null) continue;
                    var fixed =
                            text.substring(0, insertion) + replacement + text.substring(insertion);
                    var validation = DiagnosticSink.empty();
                    var fixedTokens = PbsLexer.lex(fixed, id, validation, Integer.MAX_VALUE, check);
                    PbsParser.parse(fixedTokens, id, validation, mode, check);
                    if (!validation.hasErrors()) {
                        for (var problem : matches)
                            repairs.add(
                                    new Repair(
                                            problem,
                                            title,
                                            insertion,
                                            insertion,
                                            replacement,
                                            titleKey));
                    }
                }
            }
        } else {
            for (var repair :
                    PbsQuickFixCollector.collect(
                            ast, mode == PbsParser.ParseMode.INTERFACE_MODULE, check)) {
                check.run();
                var start = offsets.get((long) repair.startOffset());
                var end = offsets.get((long) repair.endOffset());
                if (start == null || end == null || end <= start) continue;
                boolean removingDuplicate = repair.newText().isEmpty();
                String template =
                        removingDuplicate
                                ? repair.diagnosticCode()
                                : "pbs.semantic.E_SEM_MALFORMED_RESERVED_ATTRIBUTE.21";
                String titleKey =
                        removingDuplicate
                                ? "quickFix.removeDuplicateAttribute"
                                : "quickFix.removeInitAllowedArguments";
                for (var problem :
                        matching(
                                problems,
                                repair.diagnosticCode(),
                                "static-semantics",
                                template,
                                Map.of(),
                                start,
                                end,
                                check))
                    repairs.add(
                            new Repair(
                                    problem,
                                    repair.title(),
                                    start,
                                    end,
                                    repair.newText(),
                                    titleKey));
            }
        }
        check.run();
        return new Result(Status.COMPLETE, repairs);
    }

    private static List<Problem> matching(
            List<Problem> problems,
            String code,
            String phase,
            String template,
            Map<String, String> parameters,
            int start,
            int end,
            Runnable check) {
        var matches = new ArrayList<Problem>();
        for (var problem : problems) {
            check.run();
            if (start == problem.startUtf16()
                    && end == problem.endUtf16()
                    && code.equals(problem.code())
                    && phase.equals(problem.phase())
                    && template.equals(problem.messageTemplate())
                    && parameters.equals(problem.parameters())) matches.add(problem);
        }
        return matches;
    }

    private static int previousTokenEnd(
            Iterable<PbsToken> tokens, long followingStart, Runnable check) {
        int position = -1;
        for (var token : tokens) {
            check.run();
            if (token.start() >= followingStart) break;
            if (token.end() <= followingStart && token.kind() != PbsTokenKind.COMMENT)
                position = token.end();
        }
        return position;
    }
}
