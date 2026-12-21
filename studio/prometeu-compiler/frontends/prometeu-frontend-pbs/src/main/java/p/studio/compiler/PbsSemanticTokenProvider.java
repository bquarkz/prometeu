package p.studio.compiler;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.AppMode;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.models.FrontendSemanticTokenProvider;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.PbsSemanticTokenOverlay;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.stdlib.ResourceStdlibEnvironmentResolver;
import p.studio.compiler.pbs.stdlib.StdlibModuleSource;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.PbsFrontendPhaseService.BarrelDocument;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsSemanticTokenProvider implements FrontendSemanticTokenProvider {
    private static final Set<String> BUILTIN_TYPE_NAMES =
            Set.of("int", "long", "float", "bool", "string", "i32", "i64", "f32", "f64");
    private static final int DEFAULT_STDLIB_VERSION = 1;
    private static final AppMode DEFAULT_TARGET = AppMode.Game;
    private static final ResourceStdlibEnvironmentResolver STDLIB_RESOLVER =
            new ResourceStdlibEnvironmentResolver();
    private static final Map<PbsTokenKind, PbsSemanticKind> DECLARATION_KINDS = declarationKinds();

    @Override
    public List<FrontendSemanticToken> tokenize(final String documentText) {
        return tokenizeSource(documentText, PbsParser.ParseMode.ORDINARY).tokens();
    }

    @Override
    public List<FrontendSemanticToken> initialTokens(
            String documentText, int limit, Runnable checkCancelled) {
        final var tokens =
                PbsLexer.lex(
                        documentText, FileId.none(), DiagnosticSink.empty(), limit, checkCancelled);
        return classify(
                        tokens,
                        collectDeclaredKinds(tokens, null),
                        Set.of(),
                        Map.of(),
                        checkCancelled)
                .tokens();
    }

    PbsSemanticTokenization tokenizeSource(final String documentText, PbsParser.ParseMode mode) {
        final String effectiveText = documentText == null ? "" : documentText;
        final ReadOnlyList<PbsToken> tokens =
                PbsLexer.lex(effectiveText, FileId.none(), DiagnosticSink.empty());
        final var parsed = PbsParser.parseForPresentation(tokens, mode);
        return tokenize(tokens, parsed.file(), parsed.names());
    }

    List<FrontendSemanticToken> tokenizeBarrel(final String documentText) {
        final var tokens = PbsLexer.lex(documentText, FileId.none(), DiagnosticSink.empty());
        return tokenize(tokens, null, Map.of()).tokens();
    }

    List<FrontendSemanticToken> semanticTokens(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final PbsEditorialSupportService editorialSupportService) {
        final String text =
                request == null || request.documentText() == null ? "" : request.documentText();
        if (editorialContext != null
                && editorialContext.syntaxTree() instanceof BarrelDocument barrel) {
            return barrelTokens(tokenizeBarrel(text), barrel);
        }
        final var baseline = tokenizeSource(text, presentationParseMode(editorialContext));
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)) {
            return baseline.tokens();
        }
        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        return PbsSemanticTokenOverlay.apply(
                baseline.tokens(),
                text,
                ast,
                typedSupplementalTopDecls,
                feSurfaceContext,
                editorialSupportService,
                baseline.syntaxOffsets());
    }

    private static PbsParser.ParseMode presentationParseMode(FrontendEditorialContext context) {
        if (context != null
                && context.syntaxTree() instanceof PbsAst.File file
                && file.span() != null
                && context.projectSurface() instanceof PbsSemanticReadSurface surface
                && surface.sourceKindByFile().get(file.span().getFileId())
                        == SourceKind.SDK_INTERFACE) {
            return PbsParser.ParseMode.INTERFACE_MODULE;
        }
        return PbsParser.ParseMode.ORDINARY;
    }

    private static List<FrontendSemanticToken> barrelTokens(
            List<FrontendSemanticToken> baseline, BarrelDocument barrel) {
        final var kinds = new HashMap<Integer, PbsSemanticKind>();
        barrel.ast()
                .nameSpans()
                .forEach((item, span) -> {
                    if (barrel.boundSymbols().contains(item))
                        kinds.put(
                                Math.toIntExact(span.getStart()),
                                PbsFrontendDocumentSupport.barrelKind(item));
                    if (item instanceof PbsAst.BarrelRomItem rom
                            && rom.keywordSpan().length() > 0) {
                        kinds.put(
                                Math.toIntExact(rom.keywordSpan().getStart()),
                                PbsSemanticKind.KEYWORD);
                    }
                });
        barrel.ast()
                .parameterNameSpans()
                .forEach(span ->
                        kinds.put(Math.toIntExact(span.getStart()), PbsSemanticKind.PARAMETER));
        return baseline.stream()
                .map(token -> {
                    final var kind = kinds.get(token.startOffset());
                    return kind == null
                            ? token
                            : new FrontendSemanticToken(
                                    token.startOffset(), token.endOffset(), kind.semanticKey());
                })
                .toList();
    }

    private PbsSemanticTokenization tokenize(
            ReadOnlyList<PbsToken> tokens, PbsAst.File file, Map<Integer, PbsSemanticKind> syntax) {
        final Map<String, PbsSemanticKind> declaredKindsByName = collectDeclaredKinds(tokens, file);
        final Set<Integer> assetReferenceTokenIndexes = collectAssetReferenceTokenIndexes(tokens);
        return classify(tokens, declaredKindsByName, assetReferenceTokenIndexes, syntax, () -> {});
    }

    private PbsSemanticTokenization classify(
            ReadOnlyList<PbsToken> tokens,
            Map<String, PbsSemanticKind> declaredKindsByName,
            Set<Integer> assetReferenceTokenIndexes,
            Map<Integer, PbsSemanticKind> syntax,
            Runnable checkCancelled) {
        final ArrayList<FrontendSemanticToken> semanticTokens = new ArrayList<>();

        for (int index = 0; index < tokens.size(); index += 1) {
            if (index % 256 == 0) checkCancelled.run();
            final PbsToken token = tokens.get(index);
            final var parsedKind = syntax.get(token.start());
            final var semanticKind =
                    parsedKind != null
                            ? parsedKind
                            : classifyToken(
                                    tokens, index, declaredKindsByName, assetReferenceTokenIndexes);
            if (semanticKind == null) {
                continue;
            }
            semanticTokens.add(
                    new FrontendSemanticToken(
                            token.start(), token.end(), semanticKind.semanticKey()));
        }

        return new PbsSemanticTokenization(List.copyOf(semanticTokens), syntax.keySet());
    }

    private PbsSemanticKind classifyToken(
            final ReadOnlyList<PbsToken> tokens,
            final int index,
            final Map<String, PbsSemanticKind> declaredKindsByName,
            final Set<Integer> assetReferenceTokenIndexes) {
        final PbsToken token = tokens.get(index);
        final PbsSemanticKind lexicalKind = PbsSemanticKind.forToken(token);
        if (lexicalKind != null) {
            return lexicalKind;
        }
        if (token.kind() == PbsTokenKind.IDENTIFIER) {
            if (assetReferenceTokenIndexes.contains(index)) {
                return PbsSemanticKind.ASSET;
            }
            return classifyIdentifierToken(tokens, index, token, declaredKindsByName);
        }
        return null;
    }

    private PbsSemanticKind classifyIdentifierToken(
            final ReadOnlyList<PbsToken> tokens,
            final int index,
            final PbsToken token,
            final Map<String, PbsSemanticKind> declaredKindsByName) {
        final PbsTokenKind previousKind = previousSignificantKind(tokens, index);
        final PbsTokenKind nextKind = nextSignificantKind(tokens, index);
        final boolean typeReferenceContext = isTypeReferenceContext(previousKind);

        var previousWord = index > 0 ? tokens.get(index - 1).lexeme() : "";
        if (("mixin".equals(token.lexeme())
                        && (previousKind == PbsTokenKind.DECLARE
                                || previousKind == PbsTokenKind.PUB
                                || previousKind == PbsTokenKind.MOD))
                || (("extends".equals(token.lexeme()) || "with".equals(token.lexeme()))
                        && previousKind == PbsTokenKind.IDENTIFIER
                        && nextKind == PbsTokenKind.IDENTIFIER)
                || (("override".equals(token.lexeme()) || "sealed".equals(token.lexeme()))
                        && nextKind == PbsTokenKind.IMPLEMENTS)
                || ("override".equals(token.lexeme())
                        && index + 1 < tokens.size()
                        && "sealed".equals(tokens.get(index + 1).lexeme()))
                || ("private".equals(token.lexeme()) && nextKind == PbsTokenKind.FN))
            return PbsSemanticKind.KEYWORD;
        if (previousKind == PbsTokenKind.STRUCT
                || java.util.Set.of("mixin", "extends", "with").contains(previousWord)) {
            return PbsSemanticKind.STRUCT;
        }
        if (previousKind == PbsTokenKind.CONTRACT) {
            return PbsSemanticKind.CONTRACT;
        }
        if (previousKind == PbsTokenKind.HOST) {
            return PbsSemanticKind.HOST;
        }
        if (previousKind == PbsTokenKind.SERVICE) {
            return PbsSemanticKind.SERVICE;
        }
        if (previousKind == PbsTokenKind.ENUM || previousKind == PbsTokenKind.ERROR) {
            return PbsSemanticKind.ENUM;
        }
        if (previousKind == PbsTokenKind.CALLBACK) {
            return PbsSemanticKind.CALLBACK;
        }
        if (previousKind == PbsTokenKind.GLOBAL) {
            return PbsSemanticKind.GLOBAL;
        }
        if (previousKind == PbsTokenKind.CONST) {
            return PbsSemanticKind.CONST;
        }
        if (previousKind == PbsTokenKind.CTOR || previousKind == PbsTokenKind.NEW) {
            return PbsSemanticKind.CONSTRUCTOR;
        }
        if (previousKind == PbsTokenKind.BUILTIN) {
            return PbsSemanticKind.BUILTIN_TYPE;
        }
        final PbsSemanticKind declaredKind = declaredKindsByName.get(token.lexeme());
        if (declaredKind != null) {
            if (previousKind == PbsTokenKind.DOT && nextKind == PbsTokenKind.LEFT_PAREN) {
                return PbsSemanticKind.METHOD;
            }
            if (nextKind == PbsTokenKind.DOT
                    || previousKind == PbsTokenKind.NEW
                    || typeReferenceContext) {
                return declaredKind;
            }
        }
        if (previousKind == PbsTokenKind.DOT && nextKind == PbsTokenKind.LEFT_PAREN) {
            return PbsSemanticKind.METHOD;
        }
        if (nextKind == PbsTokenKind.LEFT_PAREN) {
            return PbsSemanticKind.FUNCTION;
        }
        if (typeReferenceContext && BUILTIN_TYPE_NAMES.contains(token.lexeme())) {
            return PbsSemanticKind.BUILTIN_TYPE;
        }
        return PbsSemanticKind.IDENTIFIER;
    }

    private Map<String, PbsSemanticKind> collectDeclaredKinds(
            final ReadOnlyList<PbsToken> tokens, PbsAst.File file) {
        final Map<String, PbsSemanticKind> declaredKindsByName = new HashMap<>();
        for (int index = 0; index < tokens.size() - 1; index += 1) {
            final PbsToken token = tokens.get(index);
            final PbsToken nextToken = tokens.get(index + 1);
            if (nextToken.kind() != PbsTokenKind.IDENTIFIER) {
                continue;
            }
            final PbsSemanticKind declarationKind = declarationKind(token.kind());
            if (declarationKind == null) {
                continue;
            }
            declaredKindsByName.put(nextToken.lexeme(), declarationKind);
        }
        if (file != null) declaredKindsByName.putAll(collectStdlibImportedKinds(file));
        return Map.copyOf(declaredKindsByName);
    }

    private Set<Integer> collectAssetReferenceTokenIndexes(final ReadOnlyList<PbsToken> tokens) {
        final Set<Integer> indexes = new HashSet<>();
        for (int index = 0; index < tokens.size(); index += 1) {
            final PbsToken token = tokens.get(index);
            if (token.kind() != PbsTokenKind.IDENTIFIER || !"assets".equals(token.lexeme())) {
                continue;
            }
            final Integer firstDotIndex = nextSignificantIndex(tokens, index);
            if (firstDotIndex == null || tokens.get(firstDotIndex).kind() != PbsTokenKind.DOT) {
                continue;
            }

            indexes.add(index);
            Integer cursor = firstDotIndex;
            while (cursor != null && tokens.get(cursor).kind() == PbsTokenKind.DOT) {
                final Integer memberIndex = nextSignificantIndex(tokens, cursor);
                if (memberIndex == null
                        || tokens.get(memberIndex).kind() != PbsTokenKind.IDENTIFIER) {
                    break;
                }
                indexes.add(memberIndex);
                cursor = nextSignificantIndex(tokens, memberIndex);
            }
        }
        return Set.copyOf(indexes);
    }

    private PbsSemanticKind declarationKind(final PbsTokenKind kind) {
        return DECLARATION_KINDS.get(kind);
    }

    private Map<String, PbsSemanticKind> collectStdlibImportedKinds(final PbsAst.File file) {
        final Map<String, PbsSemanticKind> importedKindsByLocalName = new HashMap<>();
        for (final PbsAst.ImportDecl importDecl : file.imports()) {
            if (importDecl.items().isEmpty()) {
                continue;
            }
            final Map<String, PbsSemanticKind> exportedKinds =
                    resolveStdlibExportKinds(importDecl.moduleRef());
            if (exportedKinds.isEmpty()) {
                continue;
            }
            for (final Map.Entry<String, PbsSemanticKind> entry : exportedKinds.entrySet()) {
                if (entry.getValue() == PbsSemanticKind.BUILTIN_TYPE) {
                    importedKindsByLocalName.put(entry.getKey(), entry.getValue());
                }
            }
            for (final PbsAst.ImportItem item : importDecl.items()) {
                final PbsSemanticKind semanticKind = exportedKinds.get(item.name());
                if (semanticKind == null) {
                    continue;
                }
                importedKindsByLocalName.put(
                        item.alias() == null ? item.name() : item.alias(), semanticKind);
            }
        }
        return importedKindsByLocalName;
    }

    private Map<String, PbsSemanticKind> resolveStdlibExportKinds(
            final PbsAst.ModuleRef moduleRef) {
        final var stdlibEnvironment =
                STDLIB_RESOLVER.resolve(DEFAULT_STDLIB_VERSION, DEFAULT_TARGET);
        return stdlibEnvironment
                .resolveModule(moduleRef.project(), moduleRef.pathSegments())
                .map(this::parseStdlibVisibleKinds)
                .orElseGet(Map::of);
    }

    private Map<String, PbsSemanticKind> parseStdlibVisibleKinds(
            final StdlibModuleSource moduleSource) {
        final Map<String, PbsSemanticKind> visibleKinds =
                new HashMap<>(parseBarrelExportKinds(moduleSource.barrelSource()));
        for (final StdlibModuleSource.SourceFile sourceFile : moduleSource.sourceFiles()) {
            visibleKinds.putAll(parseBuiltinTypeKinds(sourceFile.source()));
        }
        return visibleKinds;
    }

    private Map<String, PbsSemanticKind> parseBarrelExportKinds(final String barrelSource) {
        final ReadOnlyList<PbsToken> barrelTokens =
                PbsLexer.lex(barrelSource, FileId.none(), DiagnosticSink.empty());
        final PbsAst.BarrelFile barrelFile =
                PbsBarrelParser.parse(barrelTokens, FileId.none(), DiagnosticSink.empty());
        final Map<String, PbsSemanticKind> exportedKinds = new HashMap<>();
        for (final PbsAst.BarrelItem item : barrelFile.items()) {
            final PbsSemanticKind semanticKind = semanticKindForBarrelItem(item);
            if (semanticKind == null) {
                continue;
            }
            if (item instanceof PbsAst.BarrelStructItem structItem
                    && structItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(structItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelContractItem contractItem
                    && contractItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(contractItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelHostItem hostItem
                    && hostItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(hostItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelErrorItem errorItem
                    && errorItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(errorItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelEnumItem enumItem
                    && enumItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(enumItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelServiceItem serviceItem
                    && serviceItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(serviceItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelGlobalItem globalItem
                    && globalItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(globalItem.name(), semanticKind);
            } else if (item instanceof PbsAst.BarrelConstItem constItem
                    && constItem.visibility() == PbsAst.Visibility.PUB) {
                exportedKinds.put(constItem.name(), semanticKind);
            }
        }
        return exportedKinds;
    }

    private Map<String, PbsSemanticKind> parseBuiltinTypeKinds(final String source) {
        final ReadOnlyList<PbsToken> sourceTokens =
                PbsLexer.lex(source, FileId.none(), DiagnosticSink.empty());
        final PbsAst.File file =
                PbsParser.parse(
                        sourceTokens,
                        FileId.none(),
                        DiagnosticSink.empty(),
                        PbsParser.ParseMode.INTERFACE_MODULE);
        final Map<String, PbsSemanticKind> builtinKinds = new HashMap<>();
        for (final PbsAst.TopDecl topDecl : file.topDecls()) {
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                builtinKinds.put(builtinTypeDecl.name(), PbsSemanticKind.BUILTIN_TYPE);
            }
        }
        return builtinKinds;
    }

    private PbsSemanticKind semanticKindForBarrelItem(final PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelRomItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelStructItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> PbsSemanticKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> PbsSemanticKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> PbsSemanticKind.ENUM;
            case PbsAst.BarrelEnumItem ignored -> PbsSemanticKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> PbsSemanticKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> PbsSemanticKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> PbsSemanticKind.CONST;

            case PbsAst.BarrelFunctionItem ignored -> null;
        };
    }

    private static Map<PbsTokenKind, PbsSemanticKind> declarationKinds() {
        final Map<PbsTokenKind, PbsSemanticKind> kinds = new EnumMap<>(PbsTokenKind.class);
        kinds.put(PbsTokenKind.STRUCT, PbsSemanticKind.STRUCT);
        kinds.put(PbsTokenKind.CONTRACT, PbsSemanticKind.CONTRACT);
        kinds.put(PbsTokenKind.HOST, PbsSemanticKind.HOST);
        kinds.put(PbsTokenKind.SERVICE, PbsSemanticKind.SERVICE);
        kinds.put(PbsTokenKind.ENUM, PbsSemanticKind.ENUM);
        kinds.put(PbsTokenKind.ERROR, PbsSemanticKind.ENUM);
        kinds.put(PbsTokenKind.CALLBACK, PbsSemanticKind.CALLBACK);
        kinds.put(PbsTokenKind.GLOBAL, PbsSemanticKind.GLOBAL);
        kinds.put(PbsTokenKind.CONST, PbsSemanticKind.CONST);
        kinds.put(PbsTokenKind.CTOR, PbsSemanticKind.CONSTRUCTOR);
        kinds.put(PbsTokenKind.BUILTIN, PbsSemanticKind.BUILTIN_TYPE);
        return Map.copyOf(kinds);
    }

    private boolean isTypeReferenceContext(final PbsTokenKind previousKind) {
        if (previousKind == null) {
            return false;
        }
        if (previousKind != PbsTokenKind.COLON
                && previousKind != PbsTokenKind.ARROW
                && previousKind != PbsTokenKind.AS
                && previousKind != PbsTokenKind.IMPLEMENTS) {
            return false;
        }
        return true;
    }

    private PbsTokenKind previousSignificantKind(
            final ReadOnlyList<PbsToken> tokens, final int index) {
        for (int cursor = index - 1; cursor >= 0; cursor -= 1) {
            final PbsTokenKind kind = tokens.get(cursor).kind();
            if (kind == PbsTokenKind.COMMENT || kind == PbsTokenKind.EOF) {
                continue;
            }
            return kind;
        }
        return null;
    }

    private PbsTokenKind nextSignificantKind(final ReadOnlyList<PbsToken> tokens, final int index) {
        final Integer cursor = nextSignificantIndex(tokens, index);
        return cursor == null ? null : tokens.get(cursor).kind();
    }

    private Integer nextSignificantIndex(final ReadOnlyList<PbsToken> tokens, final int index) {
        for (int cursor = index + 1; cursor < tokens.size(); cursor += 1) {
            final PbsTokenKind kind = tokens.get(cursor).kind();
            if (kind == PbsTokenKind.COMMENT || kind == PbsTokenKind.EOF) {
                continue;
            }
            return cursor;
        }
        return null;
    }
}
