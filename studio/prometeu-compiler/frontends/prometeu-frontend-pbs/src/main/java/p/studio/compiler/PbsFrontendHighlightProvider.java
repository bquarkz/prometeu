package p.studio.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendHighlightProvider;
import p.studio.compiler.services.FrontendHighlightResult;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendHighlightSpan;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Parser-confirmed presentation roles; unresolved names retain lexical styling. */
public final class PbsFrontendHighlightProvider implements FrontendHighlightProvider {
    @Override
    public FrontendHighlightResult analyze(
            FrontendHighlightSnapshot snapshot, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        String source = snapshot.document().text();
        var tokens =
                PbsLexer.lex(
                        source, FileId.none(), DiagnosticSink.empty(), Integer.MAX_VALUE, check);
        var mode =
                snapshot.document().origin().equals("SDK")
                                || snapshot.document().origin().equals("CORE")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var offsets = new HashMap<Integer, Integer>();
        int bytes = 0;
        for (int i = 0; i < source.length(); ) {
            check.run();
            offsets.put(bytes, i);
            int cp = source.codePointAt(i);
            bytes += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        offsets.put(bytes, source.length());
        if (snapshot.document().sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
            var barrel =
                    PbsBarrelParser.parse(tokens, FileId.none(), DiagnosticSink.empty(), check);
            var spans = new ArrayList<FrontendHighlightSpan>();
            for (var entry : barrel.nameSpans().entrySet()) {
                check.run();
                if (entry.getKey() instanceof PbsAst.BarrelRomItem rom) {
                    var keywordStart = offsets.get((int) rom.keywordSpan().getStart());
                    var keywordEnd = offsets.get((int) rom.keywordSpan().getEnd());
                    if (keywordStart != null && keywordEnd != null && keywordEnd > keywordStart)
                        spans.add(
                                new FrontendHighlightSpan(
                                        keywordStart,
                                        keywordEnd,
                                        PbsSemanticKind.KEYWORD.semanticKey()));
                }
                var kind = PbsHighlightImports.kind(entry.getKey());
                var start = offsets.get((int) entry.getValue().getStart());
                var end = offsets.get((int) entry.getValue().getEnd());
                if (kind != null && start != null && end != null && end > start)
                    spans.add(new FrontendHighlightSpan(start, end, kind.semanticKey()));
            }
            spans.sort(java.util.Comparator.comparingInt(FrontendHighlightSpan::startUtf16));
            return new FrontendHighlightResult(snapshot, spans);
        }
        var parsed = PbsParser.parseForPresentation(tokens, mode, check);
        check.run();
        var declarations = new HashMap<String, Integer>();
        var declarationOffsets = new HashMap<String, Integer>();
        var memberOffsets = new HashMap<String, java.util.List<Integer>>();
        for (var token : tokens) {
            check.run();
            var kind = parsed.names().get(token.start());
            if (kind == PbsSemanticKind.METHOD || kind == PbsSemanticKind.FIELD)
                memberOffsets
                        .computeIfAbsent(token.lexeme(), ignored -> new ArrayList<>())
                        .add(token.start());
            if (kind == PbsSemanticKind.LOCAL
                    || kind == PbsSemanticKind.PARAMETER
                    || kind == PbsSemanticKind.FUNCTION
                    || kind == PbsSemanticKind.BUILTIN_TYPE
                    || kind == PbsSemanticKind.STRUCT) {
                declarations.merge(token.lexeme(), 1, Integer::sum);
                declarationOffsets.put(token.lexeme(), token.start());
            }
        }
        var resolve =
                new PbsEditorialSupportService()
                        .hoverResolver(
                                source,
                                parsed.file(),
                                ReadOnlyList.empty(),
                                FESurfaceContext.empty(),
                                check);
        check.run();
        var imports = PbsHighlightImports.resolve(snapshot, parsed.file(), check);
        var spans = new ArrayList<FrontendHighlightSpan>();
        for (var token : tokens) {
            check.run();
            var kind = parsed.names().get(token.start());
            if (kind == null || kind == PbsSemanticKind.MODULE) kind = imports.get(token.start());
            if (kind == null
                    && token.kind() == PbsTokenKind.IDENTIFIER
                    && memberOffsets.containsKey(token.lexeme())) {
                var symbol = resolve.apply(token.start());
                if (symbol.isPresent()
                        && symbol.get().declarationSpan() != null
                        && memberOffsets.get(token.lexeme()).stream()
                                        .filter(symbol.get().declarationSpan()::contains)
                                        .count()
                                == 1) {
                    kind =
                            switch (symbol.get().kind()) {
                                case METHOD -> PbsSemanticKind.METHOD;
                                case FIELD -> PbsSemanticKind.FIELD;
                                default -> null;
                            };
                }
            }
            if (kind == null
                    && token.kind() == PbsTokenKind.IDENTIFIER
                    && declarations.containsKey(token.lexeme())) {
                var symbol = resolve.apply(token.start());
                if (symbol.isPresent()) {
                    kind =
                            switch (symbol.get().kind()) {
                                case LOCAL -> PbsSemanticKind.LOCAL;
                                case PARAMETER -> PbsSemanticKind.PARAMETER;
                                case FUNCTION, STRUCT, BUILTIN_TYPE -> {
                                    var declaration = symbol.get().declarationSpan();
                                    var offset = declarationOffsets.get(token.lexeme());
                                    if (declarations.getOrDefault(token.lexeme(), 0) == 1
                                            && declaration != null
                                            && offset != null
                                            && declaration.contains(offset))
                                        yield switch (symbol.get().kind()) {
                                            case FUNCTION -> PbsSemanticKind.FUNCTION;
                                            case BUILTIN_TYPE -> PbsSemanticKind.BUILTIN_TYPE;
                                            default -> PbsSemanticKind.STRUCT;
                                        };
                                    yield null;
                                }
                                default -> null;
                            };
                }
            }
            if (kind == null) continue;
            var start = offsets.get(token.start());
            var end = offsets.get(token.end());
            if (start != null && end != null && end > start)
                spans.add(new FrontendHighlightSpan(start, end, kind.semanticKey()));
        }
        return new FrontendHighlightResult(snapshot, spans);
    }
}
