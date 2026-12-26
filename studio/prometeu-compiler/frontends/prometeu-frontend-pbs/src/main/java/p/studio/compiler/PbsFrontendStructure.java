package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.PbsStructureRanges;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialDocumentSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendFoldingRegion;
import p.studio.compiler.services.FrontendStructuralSelectionRange;
import p.studio.compiler.services.FrontendStructureDocument;
import p.studio.compiler.services.FrontendStructureResult;
import p.studio.compiler.services.FrontendStructureStatus;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendStructure {
    private static final FileId FILE = new FileId(0);

    private PbsFrontendStructure() {}

    static FrontendStructureResult<FrontendDocumentSymbol> symbols(
            FrontendStructureDocument document, BooleanSupplier cancelled) {
        Runnable check = cancellationCheck(cancelled);
        var source = parse(document, check);
        var symbolService = new PbsFrontendSymbolService(new PbsEditorialSupportService());
        var symbols =
                source.barrel() == null
                        ? symbolService.documentSymbols(source.file(), source.tokens(), check)
                        : symbolService.documentSymbols(source.barrel(), source.tokens(), check);
        check.run();
        return new FrontendStructureResult<>(source.status(), symbols);
    }

    static FrontendStructureResult<FrontendStructuralSelectionRange> structuralSelection(
            FrontendStructureDocument document, int anchor, int caret, BooleanSupplier cancelled) {
        Runnable check = cancellationCheck(cancelled);
        check.run();
        // The lexer and the UTF-8 encoder account for unpaired surrogates differently.
        // Wait for a well-formed buffer before mapping source spans back to the editor.
        if (hasUnpairedSurrogate(document.text(), check))
            return new FrontendStructureResult<>(FrontendStructureStatus.PARTIAL, List.of());
        var bytes = document.text().getBytes(StandardCharsets.UTF_8);
        if (!boundary(bytes, anchor) || !boundary(bytes, caret))
            return new FrontendStructureResult<>(FrontendStructureStatus.FAILED, List.of());
        var source = parse(document, check);
        var ranges =
                PbsStructureRanges.editorSelectionRanges(
                        document.text(),
                        bytes,
                        source.file(),
                        source.barrel(),
                        source.tokens(),
                        Math.min(anchor, caret),
                        Math.max(anchor, caret),
                        check);
        return new FrontendStructureResult<>(source.status(), ranges);
    }

    private static boolean hasUnpairedSurrogate(String text, Runnable check) {
        for (int i = 0; i < text.length(); i++) {
            check.run();
            char current = text.charAt(i);
            if (!Character.isSurrogate(current)) continue;
            if (i + 1 == text.length() || !Character.isSurrogatePair(current, text.charAt(i + 1)))
                return true;
            i++;
        }
        return false;
    }

    private static boolean boundary(byte[] bytes, int offset) {
        return offset >= 0
                && offset <= bytes.length
                && (offset == bytes.length || (bytes[offset] & 0xc0) != 0x80);
    }

    static FrontendStructureResult<FrontendFoldingRegion> folding(
            FrontendStructureDocument document, BooleanSupplier cancelled) {
        Runnable check = cancellationCheck(cancelled);
        var source = parse(document, check);
        var bytes = document.text().getBytes(StandardCharsets.UTF_8);
        var candidates = new ArrayList<FrontendFoldingRegion>();
        var identities = new HashMap<RegionBounds, Optional<String>>();
        if (source.status() == FrontendStructureStatus.COMPLETE && source.file() != null) {
            var declarations =
                    new PbsEditorialSupportService().documentSymbols(source.file(), check);
            indexDeclarations(declarations, "", identities, check);
        }
        boolean incomplete = source.status() == FrontendStructureStatus.PARTIAL;
        for (var range :
                PbsStructureRanges.editorFoldingRanges(
                        document.text(), source.file(), source.tokens(), check)) {
            check.run();
            int start = range.startOffset();
            int end = range.endOffset();
            if (end > bytes.length) {
                incomplete = true;
                continue;
            }
            // A line terminator at the end of the range alone cannot hide a line.
            if (!crossesLine(bytes, start, end)) continue;
            // Anonymous regions lack an authored identity. For declared regions, matching
            // both the structural owner path and the complete text guards against reusing
            // an unrelated block with identical contents or a replacement at the same position.
            var identity =
                    identities
                            .getOrDefault(new RegionBounds(start, end), Optional.empty())
                            .map(key ->
                                    key
                                            + new String(
                                                    bytes,
                                                    start,
                                                    end - start,
                                                    StandardCharsets.UTF_8));
            candidates.add(new FrontendFoldingRegion(start, end, identity));
        }
        check.run();
        return new FrontendStructureResult<>(
                incomplete ? FrontendStructureStatus.PARTIAL : FrontendStructureStatus.COMPLETE,
                candidates);
    }

    private static void indexDeclarations(
            List<PbsEditorialDocumentSymbol> declarations,
            String owner,
            Map<RegionBounds, Optional<String>> identities,
            Runnable check) {
        var counts = new HashMap<String, Integer>();
        for (var declaration : declarations) {
            check.run();
            counts.merge(declarationName(declaration), 1, Integer::sum);
        }
        for (var declaration : declarations) {
            check.run();
            var name = declarationName(declaration);
            var span = declaration.span();
            var bounds = new RegionBounds(span.getStart(), span.getEnd());
            // The display detail is not a canonical signature. Repeated names are deliberately
            // ineligible even when presentation can distinguish their labels.
            if (counts.get(name) != 1) {
                identities.put(bounds, Optional.empty());
                continue;
            }
            var key = owner + component(name + component(declaration.detail()));
            identities.merge(bounds, Optional.of(component(key)), (a, b) -> Optional.empty());
            indexDeclarations(declaration.children(), key, identities, check);
        }
    }

    private static String declarationName(PbsEditorialDocumentSymbol symbol) {
        return component(symbol.kind().name()) + component(symbol.name());
    }

    private static String component(String value) {
        return value.length() + ":" + value;
    }

    private record RegionBounds(long start, long end) {}

    private static boolean crossesLine(byte[] bytes, int start, int end) {
        for (int i = start; i < end - 1; i++) {
            if (bytes[i] == '\n') return true;
        }
        return false;
    }

    private static Syntax parse(FrontendStructureDocument document, Runnable check) {
        var sink = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(document.text(), FILE, sink, Integer.MAX_VALUE, check);
        boolean barrel =
                document.moduleSurface()
                        || "mod.barrel".equals(String.valueOf(document.path().getFileName()));
        if (barrel) {
            var tree = PbsBarrelParser.parse(tokens, FILE, sink, check);
            return new Syntax(null, tree, tokens, status(sink));
        }
        var mode =
                switch (document.origin()) {
                    case "SDK", "CORE" -> PbsParser.ParseMode.INTERFACE_MODULE;
                    default -> PbsParser.ParseMode.ORDINARY;
                };
        var tree = PbsParser.parse(tokens, FILE, sink, mode, check);
        return new Syntax(tree, null, tokens, status(sink));
    }

    private static FrontendStructureStatus status(DiagnosticSink sink) {
        return sink.hasErrors()
                ? FrontendStructureStatus.PARTIAL
                : FrontendStructureStatus.COMPLETE;
    }

    private static Runnable cancellationCheck(BooleanSupplier cancelled) {
        return () -> {
            if (cancelled.getAsBoolean()) throw new CancellationException();
        };
    }

    private record Syntax(
            PbsAst.File file,
            PbsAst.BarrelFile barrel,
            ReadOnlyList<PbsToken> tokens,
            FrontendStructureStatus status) {}
}
