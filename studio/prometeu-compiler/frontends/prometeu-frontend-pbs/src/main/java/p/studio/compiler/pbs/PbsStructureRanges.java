package p.studio.compiler.pbs;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsLambdaTraversal;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendSelectionRange;
import p.studio.compiler.services.FrontendStructuralSelectionRange;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsStructureRanges {
    private PbsStructureRanges() {}

    public static List<FrontendFoldingRange> foldingRanges(final String documentText) {
        final String text = documentText == null ? "" : documentText;
        final ReadOnlyList<PbsToken> tokens =
                PbsLexer.lex(text, FileId.none(), DiagnosticSink.empty());
        final PbsAst.File ast = PbsParser.parse(tokens, FileId.none(), DiagnosticSink.empty());
        return foldingRanges(text, ast, tokens);
    }

    public static List<FrontendSelectionRange> selectionRanges(
            final String documentText, final List<Integer> offsets) {
        final String text = documentText == null ? "" : documentText;
        final ReadOnlyList<PbsToken> tokens =
                PbsLexer.lex(text, FileId.none(), DiagnosticSink.empty());
        final PbsAst.File ast = PbsParser.parse(tokens, FileId.none(), DiagnosticSink.empty());
        if (offsets == null || offsets.isEmpty()) {
            return List.of();
        }
        final Collected collected = collect(ast);
        final List<SpanPair> delimiters = delimiters(tokens, textEnd(text), () -> {});
        final ArrayList<FrontendSelectionRange> ranges = new ArrayList<>();
        for (final Integer offset : offsets) {
            if (offset == null || offset < 0) {
                continue;
            }
            final FrontendSelectionRange range = selectionAt(offset, tokens, collected, delimiters);
            if (range != null) {
                ranges.add(range);
            }
        }
        return List.copyOf(ranges);
    }

    public static List<FrontendStructuralSelectionRange> editorSelectionRanges(
            String text,
            byte[] bytes,
            PbsAst.File file,
            PbsAst.BarrelFile barrel,
            ReadOnlyList<PbsToken> tokens,
            int start,
            int end,
            Runnable check) {
        var collected = collect(file, true, true, check);
        var candidates = collected.selection;
        candidates.addAll(collected.blocks());
        candidates.addAll(delimiters(tokens, bytes.length, true, check));
        candidates.addAll(opaqueRanges(text, check));
        if (barrel != null) {
            for (var item : barrel.items()) {
                check.run();
                addSpan(candidates, item.span());
            }
        }
        for (var token : tokens) {
            check.run();
            switch (token.kind()) {
                case IDENTIFIER, STRING_LITERAL, COMMENT ->
                        addPair(candidates, token.start(), token.end());
                default -> {}
            }
        }

        candidates.sort(
                Comparator.comparingInt((SpanPair span) -> span.end() - span.start())
                        .thenComparingInt(SpanPair::start));
        var result = new ArrayList<FrontendStructuralSelectionRange>();
        for (var candidate : candidates) {
            check.run();
            if (candidate.start() <= start
                    && candidate.end() >= end
                    && (candidate.start() < start || candidate.end() > end)
                    && (start != end || candidate.end() > end)
                    && isByteBoundary(bytes, candidate.start())
                    && isByteBoundary(bytes, candidate.end())) {
                result.add(
                        new FrontendStructuralSelectionRange(candidate.start(), candidate.end()));
                start = candidate.start();
                end = candidate.end();
            }
        }
        return List.copyOf(result);
    }

    private static boolean isByteBoundary(byte[] bytes, int offset) {
        return offset >= 0
                && offset <= bytes.length
                && (offset == bytes.length || (bytes[offset] & 0xc0) != 0x80);
    }

    private static List<FrontendFoldingRange> foldingRanges(
            final String text, final PbsAst.File ast, final ReadOnlyList<PbsToken> tokens) {
        return foldingRanges(text, ast, tokens, false, () -> {});
    }

    public static List<FrontendFoldingRange> editorFoldingRanges(
            String text, PbsAst.File ast, ReadOnlyList<PbsToken> tokens, Runnable check) {
        return foldingRanges(text, ast, tokens, true, check);
    }

    private static List<FrontendFoldingRange> foldingRanges(
            String text,
            PbsAst.File ast,
            ReadOnlyList<PbsToken> tokens,
            boolean editor,
            Runnable check) {
        final Collected collected = collect(ast, editor, check);
        final LinkedHashSet<String> emitted = new LinkedHashSet<>();
        final ArrayList<SpanPair> ranges = new ArrayList<>();
        for (final SpanPair span : collected.folding()) {
            addRange(ranges, emitted, span);
        }
        for (final SpanPair delimiter : delimiters(tokens, textEnd(text), check)) {
            if (collected.coveredKeys().contains(delimiter.key())) {
                continue;
            }
            addRange(ranges, emitted, delimiter);
        }
        if (editor) {
            for (var range : opaqueRanges(text, check)) addRange(ranges, emitted, range);
        }
        check.run();
        ranges.sort(Comparator.comparingInt(SpanPair::start).thenComparingInt(SpanPair::end));
        return ranges.stream()
                .map(span -> new FrontendFoldingRange(span.start(), span.end()))
                .toList();
    }

    private static FrontendSelectionRange selectionAt(
            final int offset,
            final ReadOnlyList<PbsToken> tokens,
            final Collected collected,
            final List<SpanPair> delimiters) {
        final SpanPair identifier = smallest(identifierSpans(tokens), offset);
        final SpanPair parameters = smallest(delimiters, offset);
        final SpanPair block = smallest(collected.blocks(), offset);
        final SpanPair declaration = smallest(collected.declarations(), offset);
        FrontendSelectionRange node = null;
        SpanPair previous = null;
        for (final SpanPair layer : new SpanPair[] {declaration, block, parameters, identifier}) {
            if (layer == null) {
                continue;
            }
            if (previous != null
                    && previous.start() == layer.start()
                    && previous.end() == layer.end()) {
                continue;
            }
            node = new FrontendSelectionRange(layer.start(), layer.end(), node);
            previous = layer;
        }
        return node;
    }

    private static Collected collect(final PbsAst.File ast) {
        return collect(ast, false, () -> {});
    }

    private static Collected collect(PbsAst.File ast, boolean editor, Runnable check) {
        return collect(ast, editor, false, check);
    }

    private static Collected collect(
            PbsAst.File ast, boolean editor, boolean selection, Runnable check) {
        final Collected collected = new Collected(editor, selection, check);
        if (ast == null || ast.topDecls() == null) {
            return collected;
        }
        for (final PbsAst.TopDecl topDecl : ast.topDecls()) {
            visitTop(topDecl, true, collected);
        }
        return collected;
    }

    private static void visitTop(
            final PbsAst.TopDecl topDecl, final boolean topLevel, final Collected collected) {
        collected.check.run();
        if (topDecl == null) {
            return;
        }
        if ((topLevel || collected.editor) && (isListedDeclaration(topDecl) || collected.editor)) {
            addSpan(collected.folding(), topDecl.span());
        }
        if (isListedDeclaration(topDecl) || topDecl instanceof PbsAst.FunctionDecl) {
            addSpan(collected.declarations(), topDecl.span());
        }
        collected.select(topDecl.span());
        switch (topDecl) {
            case PbsAst.FunctionDecl functionDecl -> visitFunction(functionDecl, collected);
            case PbsAst.StructDecl structDecl -> {
                visitAttributes(structDecl.attributes(), collected);
                if (collected.selecting) {
                    for (var field : structDecl.fields()) {
                        collected.select(field.span());
                        coverExpression(field.defaultValue(), collected);
                    }
                }
                if (structDecl.methods() != null) {
                    for (final PbsAst.FunctionDecl method : structDecl.methods()) {
                        visitTop(method, false, collected);
                    }
                }
                if (structDecl.ctors() != null) {
                    for (final PbsAst.CtorDecl ctor : structDecl.ctors()) {
                        visitCtor(ctor, collected);
                    }
                }
            }
            case PbsAst.ServiceDecl serviceDecl -> {
                visitAttributes(serviceDecl.attributes(), collected);
                if (collected.selecting)
                    for (var constant : serviceDecl.constants())
                        visitTop(constant, false, collected);
                if (serviceDecl.methods() != null) {
                    for (final PbsAst.FunctionDecl method : serviceDecl.methods()) {
                        visitTop(method, false, collected);
                    }
                }
            }
            case PbsAst.ImplementsDecl implementation -> {
                if (collected.editor)
                    for (var method : implementation.methods()) visitTop(method, false, collected);
            }
            case PbsAst.ContractDecl contractDecl -> {
                visitAttributes(contractDecl.attributes(), collected);
                selectSignatures(contractDecl.signatures(), collected);
            }
            case PbsAst.HostDecl hostDecl -> {
                visitAttributes(hostDecl.attributes(), collected);
                selectSignatures(hostDecl.signatures(), collected);
            }
            case PbsAst.BuiltinTypeDecl builtin -> {
                if (collected.selecting) {
                    builtin.fields().forEach(field -> collected.select(field.span()));
                    selectSignatures(builtin.signatures(), collected);
                }
            }
            case PbsAst.EnumDecl enumDecl -> visitAttributes(enumDecl.attributes(), collected);
            case PbsAst.ErrorDecl errorDecl -> visitAttributes(errorDecl.attributes(), collected);

            case PbsAst.ConstDecl constant -> {
                if (collected.selecting) coverExpression(constant.initializer(), collected);
            }
            case PbsAst.GlobalDecl global -> {
                if (collected.selecting) coverExpression(global.initializer(), collected);
            }
            default -> {}
        }
    }

    private static void selectSignatures(
            ReadOnlyList<PbsAst.FunctionSignature> signatures, Collected collected) {
        if (!collected.selecting) return;
        for (var signature : signatures) {
            collected.select(signature.span());
            signature.parameters().forEach(parameter -> collected.select(parameter.span()));
        }
    }

    private static void visitFunction(
            final PbsAst.FunctionDecl functionDecl, final Collected collected) {
        visitAttributes(functionDecl.attributes(), collected);
        if (collected.selecting)
            functionDecl.parameters().forEach(parameter -> collected.select(parameter.span()));
        coverBlock(functionDecl.body(), true, collected);
    }

    private static void visitCtor(final PbsAst.CtorDecl ctor, final Collected collected) {
        if (ctor == null) {
            return;
        }
        addSpan(collected.declarations(), ctor.span());
        collected.select(ctor.span());
        if (collected.selecting)
            ctor.parameters().forEach(parameter -> collected.select(parameter.span()));
        coverBlock(ctor.body(), true, collected);
    }

    private static void visitAttributes(
            final ReadOnlyList<PbsAst.Attribute> attributes, final Collected collected) {
        if (attributes == null) {
            return;
        }
        for (final PbsAst.Attribute attribute : attributes) {
            if (attribute == null || attribute.arguments() == null) {
                continue;
            }
            for (final PbsAst.AttributeArgument argument : attribute.arguments()) {
                if (argument != null
                        && argument.value() instanceof PbsAst.AttributeDocTextBlockValue doc) {
                    addSpan(collected.folding(), doc.span());
                    addSpan(collected.blocks(), doc.span());
                    collected.cover(doc.span());
                }
            }
        }
    }

    private static void coverBlock(
            final PbsAst.Block block, final boolean emit, final Collected collected) {
        collected.check.run();
        if (block == null) {
            return;
        }
        if (emit || collected.editor) {
            addSpan(collected.folding(), block.span());
        }
        addSpan(collected.blocks(), block.span());
        collected.cover(block.span());
        if (collected.selecting) coverExpression(block.tailExpression(), collected);
        if (block.statements() == null) {
            return;
        }
        for (final PbsAst.Statement statement : block.statements()) {
            coverStatement(statement, collected);
        }
    }

    private static void coverStatement(
            final PbsAst.Statement statement, final Collected collected) {
        if (statement != null) {
            collected.select(statement.span());
            for (var expression : PbsLambdaTraversal.expressions(statement)) {
                if (collected.selecting) coverExpression(expression, collected);
                else
                    PbsLambdaTraversal.visit(
                            expression, lambda -> coverBlock(lambda.body(), true, collected));
            }
        }
        switch (statement) {
            case null -> {}
            case PbsAst.IfStatement ifStatement -> {
                coverBlock(ifStatement.thenBlock(), false, collected);
                coverBlock(ifStatement.elseBlock(), false, collected);
                coverStatement(ifStatement.elseIf(), collected);
            }
            case PbsAst.ForStatement forStatement ->
                    coverBlock(forStatement.body(), false, collected);
            case PbsAst.WhileStatement whileStatement ->
                    coverBlock(whileStatement.body(), false, collected);
            default -> {}
        }
    }

    private static void coverExpression(PbsAst.Expression expression, Collected collected) {
        if (expression == null) return;
        collected.select(expression.span());
        switch (expression) {
            case PbsAst.LambdaExpr lambda -> coverBlock(lambda.body(), true, collected);
            case PbsAst.BlockExpr block -> coverBlock(block.block(), true, collected);
            case PbsAst.IfExpr conditional -> {
                coverExpression(conditional.condition(), collected);
                coverBlock(conditional.thenBlock(), true, collected);
                coverExpression(conditional.elseExpression(), collected);
            }
            case PbsAst.SwitchExpr selection -> {
                coverExpression(selection.selector(), collected);
                selection.arms().forEach(arm -> coverBlock(arm.block(), true, collected));
            }
            case PbsAst.HandleExpr handler -> {
                coverExpression(handler.value(), collected);
                handler.arms().forEach(arm -> coverBlock(arm.block(), true, collected));
            }
            default ->
                    PbsLambdaTraversal.children(expression)
                            .forEach(child -> coverExpression(child, collected));
        }
    }

    private static boolean isListedDeclaration(final PbsAst.TopDecl topDecl) {
        return topDecl instanceof PbsAst.FunctionDecl
                || topDecl instanceof PbsAst.StructDecl
                || topDecl instanceof PbsAst.ServiceDecl
                || topDecl instanceof PbsAst.ContractDecl
                || topDecl instanceof PbsAst.HostDecl
                || topDecl instanceof PbsAst.EnumDecl
                || topDecl instanceof PbsAst.ErrorDecl;
    }

    private static List<SpanPair> delimiters(
            final ReadOnlyList<PbsToken> tokens, final int textEnd, Runnable check) {
        return delimiters(tokens, textEnd, false, check);
    }

    private static List<SpanPair> delimiters(
            ReadOnlyList<PbsToken> tokens, int textEnd, boolean selection, Runnable check) {
        final ArrayList<PbsToken> stack = new ArrayList<>();
        final ArrayList<SpanPair> pairs = new ArrayList<>();
        if (tokens == null) {
            return pairs;
        }
        for (final PbsToken token : tokens) {
            check.run();
            if (token == null) {
                continue;
            }
            if (token.kind() == PbsTokenKind.LEFT_BRACE
                    || token.kind() == PbsTokenKind.LEFT_PAREN
                    || selection && token.kind() == PbsTokenKind.LEFT_BRACKET) {
                stack.add(token);
                continue;
            }
            if (token.kind() == PbsTokenKind.DOC_TEXT_BLOCK) {
                addPair(pairs, token.start(), token.end());
                continue;
            }
            if (token.kind() == PbsTokenKind.RIGHT_BRACE
                    || token.kind() == PbsTokenKind.RIGHT_PAREN
                    || selection && token.kind() == PbsTokenKind.RIGHT_BRACKET) {
                final PbsTokenKind openKind =
                        switch (token.kind()) {
                            case RIGHT_BRACE -> PbsTokenKind.LEFT_BRACE;
                            case RIGHT_BRACKET -> PbsTokenKind.LEFT_BRACKET;
                            default -> PbsTokenKind.LEFT_PAREN;
                        };
                if (!stack.isEmpty() && stack.getLast().kind() == openKind) {
                    final PbsToken open = stack.removeLast();
                    if (selection) addPair(pairs, open.end(), token.start());
                    addPair(pairs, open.start(), token.end());
                } else if (selection) stack.clear();
            }
        }
        if (!selection)
            for (final PbsToken open : stack) {
                addPair(pairs, open.start(), textEnd);
            }
        return pairs;
    }

    private static List<SpanPair> opaqueRanges(String text, Runnable check) {
        var ranges = new ArrayList<SpanPair>();
        var tokens = PbsLexer.layoutTokens(text, check).tokens();
        int byteOffset = 0;
        int previous = 0;
        int commentStart = -1;
        int commentEnd = -1;
        for (var token : tokens) {
            check.run();
            int start = byteOffset + utf8Bytes(text, previous, token.start());
            int end = start + utf8Bytes(text, token.start(), token.end());
            if (token.kind() == PbsTokenKind.COMMENT) {
                if (commentStart < 0 || !adjacentCommentLines(text, previous, token.start())) {
                    addPair(ranges, commentStart, commentEnd);
                    commentStart = start;
                }
                commentEnd = end;
            } else {
                addPair(ranges, commentStart, commentEnd);
                commentStart = -1;
                if (token.kind() == PbsTokenKind.DOC_TEXT_BLOCK) addPair(ranges, start, end);
            }
            byteOffset = end;
            previous = token.end();
        }
        addPair(ranges, commentStart, commentEnd);
        return ranges;
    }

    private static boolean adjacentCommentLines(String text, int start, int end) {
        int lines = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == '\n') lines++;
            else if (!Character.isWhitespace(c)) return false;
        }
        return lines == 1;
    }

    private static int utf8Bytes(String text, int start, int end) {
        int length = 0;
        for (int i = start; i < end; ) {
            int cp = text.codePointAt(i);
            length += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        return length;
    }

    private static List<SpanPair> identifierSpans(final ReadOnlyList<PbsToken> tokens) {
        final ArrayList<SpanPair> spans = new ArrayList<>();
        if (tokens == null) {
            return spans;
        }
        for (final PbsToken token : tokens) {
            if (token != null && token.kind() == PbsTokenKind.IDENTIFIER) {
                addPair(spans, token.start(), token.end());
            }
        }
        return spans;
    }

    private static SpanPair smallest(final List<SpanPair> spans, final int offset) {
        SpanPair best = null;
        for (final SpanPair span : spans) {
            if (span.start() > offset || offset >= span.end()) {
                continue;
            }
            if (best == null
                    || span.end() - span.start() < best.end() - best.start()
                    || (span.end() - span.start() == best.end() - best.start()
                            && span.start() > best.start())) {
                best = span;
            }
        }
        return best;
    }

    private static void addSpan(final List<SpanPair> spans, final Span span) {
        if (span == null) {
            return;
        }
        addPair(spans, toOffset(span.getStart()), toOffset(span.getEnd()));
    }

    private static void addPair(final List<SpanPair> spans, final int start, final int end) {
        if (start < 0 || end <= start) {
            return;
        }
        spans.add(new SpanPair(start, end));
    }

    private static void addRange(
            final List<SpanPair> ranges, final LinkedHashSet<String> emitted, final SpanPair span) {
        if (span == null || !emitted.add(span.key())) {
            return;
        }
        ranges.add(span);
    }

    private static int textEnd(final String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int toOffset(final long value) {
        if (value <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, value);
    }

    private record SpanPair(int start, int end) {
        private String key() {
            return start + ":" + end;
        }
    }

    private static final class Collected {
        private final boolean editor;
        private final Runnable check;
        private final boolean selecting;
        private final ArrayList<SpanPair> selection = new ArrayList<>();
        private final ArrayList<SpanPair> folding = new ArrayList<>();
        private final ArrayList<SpanPair> covered = new ArrayList<>();
        private final ArrayList<SpanPair> blocks = new ArrayList<>();
        private final ArrayList<SpanPair> declarations = new ArrayList<>();

        private Collected(boolean editor, boolean selecting, Runnable check) {
            this.editor = editor;
            this.selecting = selecting;
            this.check = check;
        }

        private void select(Span span) {
            if (selecting) {
                check.run();
                addSpan(selection, span);
            }
        }

        private List<SpanPair> folding() {
            return folding;
        }

        private void cover(final Span span) {
            addSpan(covered, span);
        }

        private LinkedHashSet<String> coveredKeys() {
            final LinkedHashSet<String> keys = new LinkedHashSet<>();
            for (final SpanPair span : covered) {
                keys.add(span.key());
            }
            return keys;
        }

        private List<SpanPair> blocks() {
            return blocks;
        }

        private List<SpanPair> declarations() {
            return declarations;
        }
    }
}
