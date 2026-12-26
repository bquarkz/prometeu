package p.studio.compiler;

import static p.studio.compiler.PbsFrontendDocumentSupport.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialDocumentSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind;
import p.studio.compiler.pbs.semantics.PbsEditorialWorkspaceSymbol;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.services.FrontendWorkspaceRequest;
import p.studio.compiler.services.FrontendWorkspaceSymbol;
import p.studio.compiler.services.PbsFrontendPhaseService.BarrelDocument;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendSymbolService {
    private final PbsEditorialSupportService editorialSupportService;

    PbsFrontendSymbolService(PbsEditorialSupportService editorialSupportService) {
        this.editorialSupportService = editorialSupportService;
    }

    public List<FrontendDocumentSymbol> documentSymbols(final FrontendDocumentRequest request) {
        final var file = new FileId(0);
        final var diagnostics = DiagnosticSink.empty();
        final var syntax =
                PbsParser.parse(
                        PbsLexer.lex(request.documentText(), file, diagnostics), file, diagnostics);
        return documentSymbols(request, new FrontendEditorialContext(syntax, null, null));
    }

    public List<FrontendDocumentSymbol> documentSymbols(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        if (editorialContext != null
                && editorialContext.syntaxTree() instanceof BarrelDocument barrel) {
            return documentSymbols(
                    barrel.ast(),
                    declarationTokens(
                            request == null ? "" : request.documentText(),
                            barrel.ast().span().getFileId()),
                    () -> {});
        }
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)) {
            return List.of();
        }
        final var tokens =
                declarationTokens(
                        request == null ? "" : request.documentText(), ast.span().getFileId());
        return documentSymbols(ast, tokens, () -> {});
    }

    List<FrontendDocumentSymbol> documentSymbols(
            PbsAst.BarrelFile barrel, ReadOnlyList<PbsToken> tokens, Runnable check) {
        return barrel.items().stream()
                .peek(ignored -> check.run())
                .flatMap(item ->
                        Optional.ofNullable(barrel.nameSpans().get(item)).stream()
                                .map(name ->
                                        new FrontendDocumentSymbol(
                                                item.name(),
                                                barrelSymbolKind(item),
                                                barrelDetail(item, name, tokens, check),
                                                toOffset(item.span().getStart()),
                                                toOffset(item.span().getEnd()),
                                                toOffset(name.getStart()),
                                                toOffset(name.getEnd()),
                                                List.of())))
                .toList();
    }

    List<FrontendDocumentSymbol> documentSymbols(
            PbsAst.File ast, ReadOnlyList<PbsToken> tokens, Runnable check) {
        return editorialSupportService.documentSymbols(ast, check).stream()
                .map(symbol -> toFrontendDocumentSymbol(symbol, tokens, check))
                .toList();
    }

    public Set<Integer> publicDocumentationOffsets(
            final FrontendDocumentRequest request, final FrontendEditorialContext context) {
        if (context == null
                || !(context.projectSurface() instanceof PbsSemanticReadSurface surface)) {
            return Set.of();
        }
        if (!(context.syntaxTree() instanceof PbsAst.File ast)) return Set.of();
        var exported = new HashSet<RenameSourceSpan>();
        for (var barrel : surface.barrelsByFile().values()) {
            for (var binding : barrel.declarations().entrySet()) {
                if (binding.getKey().visibility() == PbsAst.Visibility.PUB) {
                    exported.add(new RenameSourceSpan(binding.getValue()));
                }
            }
        }
        var offsets = new HashSet<Integer>();
        var symbols =
                documentSymbols(request, context).stream()
                        .collect(Collectors.groupingBy(FrontendDocumentSymbol::rangeStart));
        for (var declaration : ast.topDecls()) {
            if (!exported.contains(new RenameSourceSpan(declaration.span()))) continue;
            for (var symbol :
                    symbols.getOrDefault(toOffset(declaration.span().getStart()), List.of())) {
                if (symbol.rangeEnd() != declaration.span().getEnd()) continue;
                offsets.add(symbol.selectionStart());
                for (var child : symbol.children()) {
                    if (publicDocumentationMember(declaration, child))
                        offsets.add(child.selectionStart());
                }
            }
        }
        return Set.copyOf(offsets);
    }

    private static boolean publicDocumentationMember(
            PbsAst.TopDecl declaration, FrontendDocumentSymbol child) {
        if (declaration instanceof PbsAst.StructDecl struct) {
            if (child.kind() == FrontendSymbolKind.CONSTRUCTOR
                    && PbsStdlibConstruction.factoryOnly(struct)) return false;
            for (var field : struct.fields()) {
                if (field.span().getStart() == child.rangeStart()
                        && field.span().getEnd() == child.rangeEnd()) return field.isPublic();
            }
            if (child.kind() == FrontendSymbolKind.METHOD) {
                return struct.methods().stream()
                        .noneMatch(method ->
                                method.name().equals(child.name())
                                        && (PbsMixins.privateMethod(method)
                                                || PbsSdkCollections.attribute(
                                                                method.attributes(), "SdkPrivate")
                                                        != null));
            }
            return child.kind() == FrontendSymbolKind.CONSTRUCTOR;
        }
        if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) {
            for (var field : builtin.fields()) {
                if (field.span().getStart() == child.rangeStart()
                        && field.span().getEnd() == child.rangeEnd()) return field.isPublic();
            }
            return child.kind() == FrontendSymbolKind.METHOD;
        }
        if (declaration instanceof PbsAst.ContractDecl || declaration instanceof PbsAst.HostDecl) {
            return child.kind() == FrontendSymbolKind.METHOD;
        }
        if (declaration instanceof PbsAst.ServiceDecl) {
            return child.kind() == FrontendSymbolKind.METHOD
                    || child.kind() == FrontendSymbolKind.CONST;
        }
        if (declaration instanceof PbsAst.EnumDecl) return child.kind() == FrontendSymbolKind.ENUM;
        if (declaration instanceof PbsAst.ErrorDecl)
            return child.kind() == FrontendSymbolKind.ERROR;
        return false;
    }

    private static String barrelDetail(
            PbsAst.BarrelItem item, Span name, ReadOnlyList<PbsToken> tokens, Runnable check) {
        if (!(item instanceof PbsAst.BarrelFunctionItem function)) return "";
        var detail = new StringBuilder();
        PbsToken previous = null;
        for (int i = firstToken(tokens, name.getEnd()); i < tokens.size(); i++) {
            check.run();
            var token = tokens.get(i);
            if (token.end() > item.span().getEnd() || token.kind() == PbsTokenKind.SEMICOLON) break;
            if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) continue;
            if (previous != null
                    && previous.end() < token.start()
                    && previous.kind() != PbsTokenKind.LEFT_PAREN
                    && previous.kind() != PbsTokenKind.LESS
                    && token.kind() != PbsTokenKind.RIGHT_PAREN
                    && token.kind() != PbsTokenKind.GREATER
                    && token.kind() != PbsTokenKind.COMMA) detail.append(' ');
            detail.append(token.lexeme());
            previous = token;
        }
        if (!detail.isEmpty() && function.returnKind() == PbsAst.ReturnKind.INFERRED_UNIT)
            detail.append(" -> void");
        return detail.toString();
    }

    private static FrontendSymbolKind barrelSymbolKind(PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelFunctionItem ignored -> FrontendSymbolKind.FUNCTION;
            case PbsAst.BarrelStructItem ignored -> FrontendSymbolKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> FrontendSymbolKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> FrontendSymbolKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> FrontendSymbolKind.ERROR;
            case PbsAst.BarrelEnumItem ignored -> FrontendSymbolKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> FrontendSymbolKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> FrontendSymbolKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> FrontendSymbolKind.CONST;
            case PbsAst.BarrelRomItem ignored -> FrontendSymbolKind.GLOBAL;
        };
    }

    public List<FrontendWorkspaceSymbol> workspaceSymbols(
            final FrontendWorkspaceRequest request,
            final FrontendEditorialContext editorialContext) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)
                || !(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.astByFile() == null
                || surface.astByFile().isEmpty()) {
            return List.of();
        }
        final ArrayList<FrontendWorkspaceSymbol> symbols = new ArrayList<>();
        for (final var entry : surface.astByFile().entrySet()) {
            final Path path = pathForRegularSource(entry.getKey(), fileTable);
            if (path == null) {
                continue;
            }
            final PbsAst.File fileAst = entry.getValue();
            if (fileAst == null) {
                continue;
            }
            final var matches = editorialSupportService.workspaceSymbols(fileAst, request.query());
            if (matches.isEmpty()) continue;
            final var text = fileTable.get(entry.getKey()).observedText();
            if (text.isEmpty()) continue;
            final var tokens = declarationTokens(text.orElseThrow(), entry.getKey());
            for (final var symbol : matches) {
                toFrontendWorkspaceSymbol(symbol, path, tokens).ifPresent(symbols::add);
            }
        }
        symbols.sort(
                Comparator.comparing(FrontendWorkspaceSymbol::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(symbol -> symbol.path().toString())
                        .thenComparingInt(FrontendWorkspaceSymbol::startOffset));
        return List.copyOf(symbols);
    }

    static FrontendSymbolKind toFrontendSymbolKind(final PbsEditorialSymbolKind kind) {
        return FrontendSymbolKind.valueOf(kind.name());
    }

    private Optional<FrontendWorkspaceSymbol> toFrontendWorkspaceSymbol(
            final PbsEditorialWorkspaceSymbol symbol,
            final Path path,
            final ReadOnlyList<PbsToken> tokens) {
        if (symbol == null || path == null || symbol.span() == null || symbol.span().isNone()) {
            return Optional.empty();
        }
        final var selection =
                declarationSelection(symbol.name(), symbol.kind(), symbol.span(), tokens);
        return Optional.of(
                new FrontendWorkspaceSymbol(
                        symbol.name(),
                        toFrontendSymbolKind(symbol.kind()),
                        symbol.detail(),
                        symbol.containerName(),
                        path,
                        toOffset(selection.getStart()),
                        toOffset(selection.getEnd())));
    }

    private FrontendDocumentSymbol toFrontendDocumentSymbol(
            PbsEditorialDocumentSymbol symbol, ReadOnlyList<PbsToken> tokens, Runnable check) {
        check.run();
        final var declaration = symbol.span();
        final var selection =
                declarationSelection(symbol.name(), symbol.kind(), declaration, tokens);
        boolean errorDeclaration = symbol.kind() == PbsEditorialSymbolKind.ERROR;
        var errorCases =
                errorDeclaration && !symbol.children().isEmpty()
                        ? errorCaseSpans(declaration, tokens, check)
                        : Map.<String, Optional<Span>>of();
        return new FrontendDocumentSymbol(
                symbol.name(),
                toFrontendSymbolKind(symbol.kind()),
                symbol.detail(),
                toOffset(declaration.getStart()),
                toOffset(declaration.getEnd()),
                toOffset(selection.getStart()),
                toOffset(selection.getEnd()),
                symbol.children().stream()
                        .map(child ->
                                errorDeclaration
                                        ? errorCaseSymbol(
                                                child,
                                                errorCases.getOrDefault(
                                                        child.name(), Optional.empty()),
                                                check)
                                        : toFrontendDocumentSymbol(child, tokens, check))
                        .toList(),
                symbol.mutable());
    }

    private static FrontendDocumentSymbol errorCaseSymbol(
            PbsEditorialDocumentSymbol child, Optional<Span> span, Runnable check) {
        check.run();
        var spanStart = span.map(Span::getStart).orElse(child.span().getStart());
        var spanEnd = span.map(Span::getEnd).orElse(spanStart);
        return new FrontendDocumentSymbol(
                child.name(),
                toFrontendSymbolKind(child.kind()),
                child.detail(),
                toOffset(spanStart),
                toOffset(spanEnd),
                toOffset(spanStart),
                toOffset(spanEnd),
                List.of());
    }

    private static Map<String, Optional<Span>> errorCaseSpans(
            Span declaration, ReadOnlyList<PbsToken> tokens, Runnable check) {
        var cases = new HashMap<String, Optional<Span>>();
        boolean inBody = false;
        boolean afterErrorKeyword = false;
        int tokensInCase = 0;
        PbsToken label = null;
        for (int i = firstToken(tokens, declaration.getStart()); i < tokens.size(); i++) {
            check.run();
            var token = tokens.get(i);
            if (token.start() >= declaration.getEnd()) break;
            if (token.kind() == PbsTokenKind.COMMENT) continue;
            if (!inBody) {
                if (token.kind() == PbsTokenKind.ERROR) afterErrorKeyword = true;
                inBody = afterErrorKeyword && token.kind() == PbsTokenKind.LEFT_BRACE;
                continue;
            }
            if (token.kind() == PbsTokenKind.RIGHT_BRACE) break;
            if (token.kind() == PbsTokenKind.SEMICOLON) {
                if (label != null && tokensInCase == 1) {
                    cases.merge(
                            label.lexeme(),
                            Optional.of(
                                    new Span(declaration.getFileId(), label.start(), label.end())),
                            (previous, duplicate) -> Optional.empty());
                }
                tokensInCase = 0;
                label = null;
            } else if (tokensInCase++ == 0 && token.kind() == PbsTokenKind.IDENTIFIER) {
                label = token;
            }
        }
        return cases;
    }

    private static ReadOnlyList<PbsToken> declarationTokens(String text, FileId file) {
        return PbsLexer.lex(text, file, DiagnosticSink.empty());
    }

    /** Narrows the authored declaration envelope to its name when the grammar identifies it. */
    private static Span declarationSelection(
            String name,
            PbsEditorialSymbolKind kind,
            Span declaration,
            ReadOnlyList<PbsToken> tokens) {
        int low = firstToken(tokens, declaration.getStart());
        if (kind == PbsEditorialSymbolKind.CONTRACT
                && low < tokens.size()
                && tokens.get(low).kind() == PbsTokenKind.IMPLEMENTS) {
            return implementedContractName(name, declaration, tokens, low + 1);
        }
        final var prefix =
                switch (kind) {
                    case FUNCTION, METHOD -> PbsTokenKind.FN;
                    case CONSTRUCTOR -> PbsTokenKind.CTOR;
                    case STRUCT -> PbsTokenKind.STRUCT;
                    case BUILTIN_TYPE -> PbsTokenKind.TYPE;
                    case SERVICE -> PbsTokenKind.SERVICE;
                    case CONTRACT -> PbsTokenKind.CONTRACT;
                    case HOST -> PbsTokenKind.HOST;
                    case ENUM -> PbsTokenKind.ENUM;
                    case ERROR -> PbsTokenKind.ERROR;
                    case GLOBAL -> PbsTokenKind.GLOBAL;
                    case CONST -> PbsTokenKind.CONST;
                    default -> null;
                };
        PbsToken previous = null;
        for (int i = low; i < tokens.size(); i++) {
            final var token = tokens.get(i);
            if (token.start() >= declaration.getEnd()
                    || token.kind() == PbsTokenKind.LEFT_BRACE
                    || token.kind() == PbsTokenKind.LEFT_PAREN) break;
            if (token.kind() == PbsTokenKind.COMMENT) continue;
            if (token.kind() == PbsTokenKind.IDENTIFIER
                    && token.lexeme().equals(name)
                    && (i == low
                            || previous != null && previous.kind() == prefix
                            || kind == PbsEditorialSymbolKind.STRUCT
                                    && previous != null
                                    && previous.lexeme().equals("mixin")
                            || kind == PbsEditorialSymbolKind.FIELD
                                    && i + 1 < tokens.size()
                                    && tokens.get(i + 1).kind() == PbsTokenKind.COLON)) {
                return new Span(declaration.getFileId(), token.start(), token.end());
            }
            previous = token;
        }
        return new Span(declaration.getFileId(), declaration.getStart(), declaration.getStart());
    }

    private static Span implementedContractName(
            String name, Span declaration, ReadOnlyList<PbsToken> tokens, int start) {
        int typeArguments = name.indexOf('<');
        String baseName = typeArguments < 0 ? name : name.substring(0, typeArguments);
        int typeParameters = 0;
        for (int i = start; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.start() >= declaration.getEnd()) break;
            switch (token.kind()) {
                case LESS -> typeParameters++;
                case GREATER -> typeParameters--;
                case COMMENT -> {}
                case IDENTIFIER -> {
                    if (typeParameters == 0 && token.lexeme().equals(baseName))
                        return new Span(declaration.getFileId(), token.start(), token.end());
                    if (typeParameters == 0)
                        return new Span(
                                declaration.getFileId(),
                                declaration.getStart(),
                                declaration.getStart());
                }
                default -> {
                    if (typeParameters == 0)
                        return new Span(
                                declaration.getFileId(),
                                declaration.getStart(),
                                declaration.getStart());
                }
            }
        }
        return new Span(declaration.getFileId(), declaration.getStart(), declaration.getStart());
    }

    private static int firstToken(ReadOnlyList<PbsToken> tokens, long start) {
        int low = 0;
        int high = tokens.size();
        while (low < high) {
            final int middle = (low + high) >>> 1;
            if (tokens.get(middle).start() < start) low = middle + 1;
            else high = middle;
        }
        return low;
    }
}
