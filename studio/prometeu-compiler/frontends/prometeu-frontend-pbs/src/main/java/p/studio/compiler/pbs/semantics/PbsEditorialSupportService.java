package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsDocumentationTextBlockNormalizer;
import p.studio.compiler.pbs.PbsFieldDefaults;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.PbsGenericInstantiation.Source;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsPrimitiveTypes;
import p.studio.compiler.pbs.PbsSdkCollections;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.ast.PbsLambdaTraversal;
import p.studio.compiler.pbs.ast.PbsTypeTraversal;
import p.studio.compiler.pbs.lexer.LexErrors;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.PbsTypeDependencies;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsEditorialSupportService {
    private static final List<String> KEYWORDS =
            List.of(
                    "fn",
                    "declare",
                    "mixin",
                    "extends",
                    "with",
                    "override",
                    "sealed",
                    "private",
                    "let",
                    "const",
                    "global",
                    "struct",
                    "service",
                    "host",
                    "contract",
                    "enum",
                    "error",
                    "Fn",
                    "if",
                    "else",
                    "switch",
                    "for",
                    "iterate",
                    "from",
                    "until",
                    "step",
                    "while",
                    "break",
                    "continue",
                    "return",
                    "new",
                    "apply",
                    "handle",
                    "some",
                    "none",
                    "ok",
                    "err",
                    "true",
                    "false");

    public List<PbsEditorialCompletionCandidate> completion(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return completion(sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public List<PbsEditorialCompletionCandidate> completion(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return completionWithRange(sourceText, ast, supplementalTopDecls, feSurfaceContext, offset)
                .candidates();
    }

    public record Completion(
            int start, int end, String prefix, List<PbsEditorialCompletionCandidate> candidates) {}

    public Completion completionWithRange(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        final var context = buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext);
        if (context.inCompletionLiteralOrComment(offset)) {
            return new Completion(offset, offset, "", List.of());
        }
        var route =
                PbsAssetCompletion.at(
                        sourceText, offset, feSurfaceContext, context.model.romModels);
        if (route != null) return route;
        final var word = context.completionWord(offset);
        final int start = word == null ? offset : word.start();
        final int end = word == null ? offset : word.end();
        final String prefix =
                start == offset
                        ? ""
                        : new String(
                                word.lexeme().getBytes(StandardCharsets.UTF_8),
                                0,
                                offset - start,
                                StandardCharsets.UTF_8);
        return new Completion(start, end, prefix, completionCandidates(context, offset, start));
    }

    /** Completion for a captured project, restricted to compiler-resolved source bindings. */
    public Completion completionWithBindings(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            int offset,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        var context =
                new DocumentContext(sourceText, ast, supplemental, FESurfaceContext.empty(), check);
        var bindings =
                new LinkedHashMap<String, List<PbsAst.TopDecl>>(sourceBindings.declarations());
        var locals = new LinkedHashMap<String, List<PbsAst.TopDecl>>();
        for (var declaration : ast.topDecls()) {
            check.run();
            PbsSourceBindings.add(locals, context.topDeclName(declaration), declaration);
        }
        bindings.putAll(locals);
        context.model.applySourceBindings(new PbsSourceBindings(bindings), ast);
        if (context.inCompletionLiteralOrComment(offset))
            return new Completion(offset, offset, "", List.of());
        var word = context.completionWord(offset);
        int start = word == null ? offset : word.start();
        int end = word == null ? offset : word.end();
        String prefix =
                start == offset
                        ? ""
                        : new String(
                                word.lexeme().getBytes(StandardCharsets.UTF_8),
                                0,
                                offset - start,
                                StandardCharsets.UTF_8);
        var candidates = completionCandidates(context, offset, start, bindings.keySet());
        check.run();
        return new Completion(start, end, prefix, candidates);
    }

    private List<PbsEditorialCompletionCandidate> completionCandidates(
            DocumentContext context, int offset, int replacementStart) {
        return completionCandidates(context, offset, replacementStart, null);
    }

    private List<PbsEditorialCompletionCandidate> completionCandidates(
            DocumentContext context, int offset, int replacementStart, Set<String> visible) {
        final var scopeState = context.scopeStateAt(offset);
        final Integer previousTokenIndex =
                context.previousSignificantTokenIndexAt(replacementStart);
        if (previousTokenIndex != null
                && context.token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
            if (visible != null && !visibleReceiver(context, previousTokenIndex)) return List.of();
            if (context.isBaseReceiver(previousTokenIndex, scopeState)) {
                return context.baseCompletions(scopeState);
            }
            final TypeView receiverType =
                    context.resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
            return context.memberCompletions(
                    receiverType,
                    context.receiverExpressionBefore(previousTokenIndex)
                            instanceof PbsAst.ThisExpr);
        }
        if (previousTokenIndex != null
                && Set.of("with", "extends").contains(context.token(previousTokenIndex).lexeme())) {
            var mixins = new LinkedHashMap<String, PbsEditorialCompletionCandidate>();
            if (visible != null) {
                for (var entry : context.model.sourceBindings.declarations().entrySet()) {
                    for (var declaration : entry.getValue()) {
                        if (PbsMixins.isMixin(declaration))
                            mixins.putIfAbsent(
                                    entry.getKey(),
                                    new PbsEditorialCompletionCandidate(
                                            entry.getKey(),
                                            PbsEditorialSymbolKind.STRUCT,
                                            "mixin " + entry.getKey(),
                                            "source"));
                    }
                }
            } else {
                for (var symbols :
                        List.of(
                                context.topLevelSymbols,
                                context.importedSymbols,
                                context.supplementalSymbols))
                    for (var symbol : symbols.values())
                        if (PbsMixins.isMixin(symbol.decl()))
                            mixins.putIfAbsent(
                                    symbol.localName(),
                                    new PbsEditorialCompletionCandidate(
                                            symbol.localName(),
                                            PbsEditorialSymbolKind.STRUCT,
                                            "mixin " + symbol.localName(),
                                            symbol.origin()));
            }
            return List.copyOf(mixins.values());
        }
        return context.generalCompletions(scopeState, visible);
    }

    private boolean visibleReceiver(DocumentContext context, int dot) {
        Predicate<String> visibleType =
                name ->
                        PbsSourceNominalVisibility.isPrimitive(name)
                                || context
                                        .model
                                        .sourceBindings
                                        .declarations()
                                        .getOrDefault(name, List.of())
                                        .stream()
                                        .anyMatch(PbsTypeDependencies::isTypeDecl);
        var root = context.receiverExpressionBefore(dot);
        while (true) {
            if (root instanceof PbsAst.MemberExpr member) root = member.receiver();
            else if (root instanceof PbsAst.CallExpr call) root = call.callee();
            else if (root instanceof PbsAst.GroupExpr group) root = group.expression();
            else if (root instanceof PbsAst.IndexExpr index) root = index.receiver();
            else if (root instanceof PbsAst.AsExpr cast) {
                if (cast.contractType() != null && !visibleType.test(cast.contractType().name()))
                    return false;
                root = cast.expression();
            } else break;
        }
        if (root instanceof PbsAst.NewExpr allocation && !visibleType.test(allocation.typeName()))
            return false;
        if (root instanceof PbsAst.IdentifierExpr id && !visibleType.test(id.name())) {
            var symbol = hover(context, (int) id.span().getStart());
            if (symbol.isPresent()
                    && switch (symbol.get().kind()) {
                        case BUILTIN_TYPE, STRUCT, HOST, SERVICE, CONTRACT, ENUM, ERROR -> true;
                        default -> false;
                    }) return false;
        }
        return true;
    }

    public Optional<PbsEditorialResolvedSymbol> hover(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return hover(sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public Optional<PbsEditorialResolvedSymbol> hover(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return hover(buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext), offset);
    }

    public IntFunction<Optional<PbsEditorialResolvedSymbol>> hoverResolver(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext surface) {
        return hoverResolver(sourceText, ast, supplementalTopDecls, surface, () -> {});
    }

    public IntFunction<Optional<PbsEditorialResolvedSymbol>> hoverResolver(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext surface,
            Runnable check) {
        return hoverResolver(sourceText, ast, supplementalTopDecls, surface, check, null);
    }

    public IntFunction<Optional<PbsEditorialResolvedSymbol>> hoverResolver(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext surface,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        final var context =
                new DocumentContext(sourceText, ast, supplementalTopDecls, surface, check);
        if (sourceBindings != null) {
            var bindings =
                    new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>(
                            sourceBindings.declarations());
            var localBindings =
                    new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>();
            for (var declaration : ast.topDecls()) {
                check.run();
                PbsSourceBindings.add(localBindings, context.topDeclName(declaration), declaration);
            }
            bindings.putAll(localBindings);
            context.model.applySourceBindings(new PbsSourceBindings(bindings), ast);
        }
        return offset -> {
            check.run();
            Predicate<String> visibleType =
                    name ->
                            sourceBindings == null
                                    || PbsSourceNominalVisibility.isPrimitive(name)
                                    || context
                                            .model
                                            .sourceBindings
                                            .declarations()
                                            .getOrDefault(name, java.util.List.of())
                                            .stream()
                                            .anyMatch(PbsTypeDependencies::isTypeDecl);
            final Integer index = context.identifierTokenIndexAt(offset);
            if (index != null) {
                final Integer previous = context.previousSignificantTokenIndex(index);
                if (previous != null && context.token(previous).kind() == PbsTokenKind.DOT) {
                    var root = context.receiverExpressionBefore(previous);
                    while (true) {
                        if (root instanceof PbsAst.MemberExpr member) root = member.receiver();
                        else if (root instanceof PbsAst.CallExpr call) root = call.callee();
                        else if (root instanceof PbsAst.GroupExpr group) root = group.expression();
                        else if (root instanceof PbsAst.IndexExpr indexExpr)
                            root = indexExpr.receiver();
                        else if (root instanceof PbsAst.AsExpr cast) {
                            if (cast.contractType() != null
                                    && !visibleType.test(cast.contractType().name()))
                                return Optional.empty();
                            root = cast.expression();
                        } else break;
                    }
                    if (root instanceof PbsAst.NewExpr allocation
                            && !visibleType.test(allocation.typeName())) return Optional.empty();
                    if (root instanceof PbsAst.IdentifierExpr id && !visibleType.test(id.name())) {
                        var symbol = hover(context, (int) id.span().getStart());
                        if (symbol.isPresent()
                                && switch (symbol.get().kind()) {
                                    case BUILTIN_TYPE,
                                            STRUCT,
                                            HOST,
                                            SERVICE,
                                            CONTRACT,
                                            ENUM,
                                            ERROR ->
                                            true;
                                    default -> false;
                                }) return Optional.empty();
                    }
                }
            }
            return hover(context, offset);
        };
    }

    private static Optional<PbsEditorialResolvedSymbol> hover(DocumentContext context, int offset) {
        final Integer tokenIndex = context.identifierTokenIndexAt(offset);
        if (tokenIndex == null) {
            return Optional.empty();
        }
        final var scopeState = context.scopeStateAt(offset);
        final var token = context.token(tokenIndex);
        final var declaration = context.memberDeclarationHover(token.lexeme(), offset);
        if (declaration.isPresent()) return declaration;
        var generic = context.genericHover(token.lexeme(), offset);
        if (generic.isPresent()) return generic;
        final Integer previousTokenIndex = context.previousSignificantTokenIndex(tokenIndex);
        if (previousTokenIndex != null
                && context.token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
            if (context.isBaseReceiver(previousTokenIndex, scopeState)) {
                return context.baseMemberHover(token.lexeme(), scopeState);
            }
            final TypeView receiverType =
                    context.resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
            if (!context.visibleMember(
                    receiverType,
                    token.lexeme(),
                    context.receiverExpressionBefore(previousTokenIndex)
                            instanceof PbsAst.ThisExpr)) return Optional.empty();
            return context.resolveMemberHover(receiverType, token.lexeme());
        }
        return context.resolveSymbolHover(token.lexeme(), tokenIndex, scopeState);
    }

    public List<PbsEditorialDocumentSymbol> documentSymbols(final PbsAst.File ast) {
        return PbsAstDocumentSymbols.list(ast);
    }

    public List<PbsEditorialWorkspaceSymbol> workspaceSymbols(
            final PbsAst.File ast, final String query) {
        return PbsAstWorkspaceSymbols.list(ast, query);
    }

    public List<PbsEditorialLocation> definition(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return definition(sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public List<PbsEditorialLocation> definition(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext)
                .definitionAt(offset);
    }

    public List<PbsEditorialLocation> definition(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            int offset,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        final var context = new DocumentContext(sourceText, ast, supplemental, surface, check);
        var bindings =
                new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>(
                        sourceBindings.declarations());
        var locals = new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>();
        for (var declaration : ast.topDecls()) {
            check.run();
            PbsSourceBindings.add(locals, context.topDeclName(declaration), declaration);
        }
        bindings.putAll(locals);
        context.model.applySourceBindings(new PbsSourceBindings(bindings), ast);
        return context.definitionAt(offset);
    }

    /** Identifies declaration names without treating references inside declarations as names. */
    public IntFunction<Span> referenceDeclarations(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            Runnable check) {
        final var context = new DocumentContext(sourceText, ast, supplemental, surface, check);
        return offset -> {
            check.run();
            return context.declarationAt(offset);
        };
    }

    /** Builds one bound document context for repeated reference identity lookups. */
    public IntFunction<List<PbsEditorialLocation>> referenceDefinitions(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        return referenceDefinitions(
                sourceText, ast, supplemental, surface, check, sourceBindings, false);
    }

    public IntFunction<List<PbsEditorialLocation>> referenceDefinitions(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            Runnable check,
            PbsSourceBindings sourceBindings,
            boolean includeAmbiguousCandidates) {
        final var context = new DocumentContext(sourceText, ast, supplemental, surface, check);
        var bindings =
                new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>(
                        sourceBindings.declarations());
        var locals = new java.util.LinkedHashMap<String, java.util.List<PbsAst.TopDecl>>();
        for (var declaration : ast.topDecls()) {
            check.run();
            PbsSourceBindings.add(locals, context.topDeclName(declaration), declaration);
        }
        bindings.putAll(locals);
        context.model.applySourceBindings(new PbsSourceBindings(bindings), ast);
        return offset -> {
            check.run();
            var declaration = context.declarationAt(offset);
            return declaration == null
                    ? context.definitionAt(offset, includeAmbiguousCandidates)
                    : List.of(new PbsEditorialLocation(declaration));
        };
    }

    public List<PbsEditorialLocation> references(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return references(sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public List<PbsEditorialLocation> references(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        final EditorialDocument cursor =
                new EditorialDocument(sourceText, ast, supplementalTopDecls, feSurfaceContext);
        return references(cursor, offset, List.of(cursor));
    }

    public List<PbsEditorialLocation> references(
            final EditorialDocument cursorDocument,
            final int offset,
            final List<EditorialDocument> projectDocuments) {
        if (cursorDocument == null) {
            return List.of();
        }
        final List<PbsEditorialLocation> identity =
                definition(
                        cursorDocument.sourceText(),
                        cursorDocument.ast(),
                        cursorDocument.supplementalTopDecls(),
                        cursorDocument.feSurfaceContext(),
                        offset);
        if (identity.isEmpty()) {
            return List.of();
        }
        return matchingUsages(cursorDocument, projectDocuments, locationKeys(identity), false);
    }

    /**
     * Resolves the selected declaration by its name token, then scans the same reference surface.
     */
    public Optional<List<PbsEditorialLocation>> usagesAtDeclaration(
            final EditorialDocument cursorDocument,
            final int offset,
            final Supplier<List<EditorialDocument>> projectDocuments) {
        final var context =
                buildContext(
                        cursorDocument.sourceText(),
                        cursorDocument.ast(),
                        cursorDocument.supplementalTopDecls(),
                        cursorDocument.feSurfaceContext());
        final var declaration = context.declarationAt(offset);
        if (declaration == null) return Optional.empty();
        return Optional.of(
                matchingUsages(
                        cursorDocument,
                        projectDocuments.get(),
                        Set.of(locationKey(declaration)),
                        true));
    }

    private List<PbsEditorialLocation> matchingUsages(
            final EditorialDocument cursorDocument,
            final List<EditorialDocument> projectDocuments,
            final Set<String> identityKeys,
            final boolean usagesOnly) {
        final LinkedHashMap<String, PbsEditorialLocation> usages = new LinkedHashMap<>();
        final List<EditorialDocument> documents =
                projectDocuments == null || projectDocuments.isEmpty()
                        ? List.of(cursorDocument)
                        : projectDocuments;
        for (final EditorialDocument document : documents) {
            if (document == null || document.ast() == null) {
                continue;
            }
            for (final PbsEditorialLocation usage :
                    buildContext(
                                    document.sourceText(),
                                    document.ast(),
                                    document.supplementalTopDecls(),
                                    document.feSurfaceContext())
                            .usagesMatching(identityKeys, usagesOnly)) {
                usages.putIfAbsent(locationKey(usage.span()), usage);
            }
        }
        return List.copyOf(usages.values());
    }

    public Optional<PbsEditorialLocation> prepareRename(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return prepareRename(
                sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public Optional<PbsEditorialLocation> prepareRename(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        final EditorialDocument cursor =
                new EditorialDocument(sourceText, ast, supplementalTopDecls, feSurfaceContext);
        return prepareRename(cursor, offset, List.of(cursor));
    }

    public Optional<PbsEditorialLocation> prepareRename(
            final EditorialDocument cursorDocument,
            final int offset,
            final List<EditorialDocument> projectDocuments) {
        final PbsEditorialRename planned =
                planRename(cursorDocument, offset, projectDocuments, null);
        if (!planned.allowed()) {
            return Optional.empty();
        }
        return Optional.of(planned.placeholder());
    }

    public PbsEditorialRename rename(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset,
            final String newName) {
        return rename(
                sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset, newName);
    }

    public PbsEditorialRename rename(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset,
            final String newName) {
        final EditorialDocument cursor =
                new EditorialDocument(sourceText, ast, supplementalTopDecls, feSurfaceContext);
        return rename(cursor, offset, newName, List.of(cursor));
    }

    public PbsEditorialRename rename(
            final EditorialDocument cursorDocument,
            final int offset,
            final String newName,
            final List<EditorialDocument> projectDocuments) {
        return planRename(cursorDocument, offset, projectDocuments, newName);
    }

    public record BankReference(Span span, boolean prefixed) {}

    public List<BankReference> assetReferences(EditorialDocument document, int assetId) {
        var context =
                buildContext(
                        document.sourceText(),
                        document.ast(),
                        document.supplementalTopDecls(),
                        document.feSurfaceContext());
        var uses = new ArrayList<BankReference>();
        var explicitStarts = new HashSet<Long>();
        for (var token : context.tokens) {
            if (token.kind() != PbsTokenKind.ASSET_ROUTE) continue;
            explicitStarts.add((long) token.start());
            int separator = token.lexeme().indexOf('/');
            int end = separator < 0 ? token.lexeme().length() : separator;
            String address = token.lexeme().substring(2, end);
            while (context.model.resolveAssetId(address) == null && address.lastIndexOf('.') > 0) {
                address = address.substring(0, address.lastIndexOf('.'));
            }
            end = 2 + address.length();
            if (Objects.equals(context.model.resolveAssetId(address), assetId)) {
                uses.add(
                        new BankReference(
                                new Span(
                                        document.ast().span().getFileId(),
                                        token.start(),
                                        token.start() + end),
                                true));
            }
        }
        new PbsAstRewriter() {
            @Override
            public PbsAst.Expression expression(
                    PbsAst.Expression expression, PbsAst.TypeRef expected) {
                if (expression instanceof PbsAst.MemberExpr member
                        && !explicitStarts.contains(member.span().getStart())) {
                    var scope = context.scopeStateAt((int) member.span().getEnd() - 1);
                    var type =
                            context.analyzeExpressionType(
                                    member,
                                    scope.scope(),
                                    null,
                                    scope.returnType(),
                                    scope.resultErrorName(),
                                    scope.receiverType());
                    String address =
                            type.kind() == Kind.ROM
                                    ? PbsFlowCallableResolutionAnalyzer.flattenAssetReference(
                                            member)
                                    : type.name();
                    if ((type.kind() == Kind.ROM || type.kind() == Kind.ADDRESSABLE)
                            && address != null
                            && Objects.equals(context.model.resolveAssetId(address), assetId))
                        uses.add(new BankReference(member.span(), false));
                }
                return super.expression(expression, expected);
            }
        }.file(document.ast());
        return List.copyOf(uses);
    }

    public record EditorialDocument(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext) {
        public EditorialDocument {
            sourceText = sourceText == null ? "" : sourceText;
            Objects.requireNonNull(ast, "ast");
            supplementalTopDecls =
                    supplementalTopDecls == null ? ReadOnlyList.empty() : supplementalTopDecls;
            feSurfaceContext =
                    feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext;
        }
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final int offset) {
        return signatureHelp(
                sourceText, ast, supplementalTopDecls, FESurfaceContext.empty(), offset);
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        final var context = buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext);
        final var callSite = context.callSiteAt(offset);
        if (callSite == null) {
            return Optional.empty();
        }
        final var scopeState = context.scopeStateAt(offset);
        final List<PbsEditorialSignature> signatures =
                switch (callSite.kind()) {
                    case FUNCTION -> context.resolveCallableSignatures(callSite.name(), scopeState);
                    case MEMBER -> {
                        if (context.isBaseReceiver(callSite.memberDotTokenIndex(), scopeState)) {
                            yield context.baseMemberHover(callSite.name(), scopeState)
                                    .map(PbsEditorialResolvedSymbol::signatures)
                                    .orElse(List.of());
                        }
                        final TypeView receiverType =
                                context.resolveReceiverTypeBeforeDot(
                                        callSite.memberDotTokenIndex(), scopeState);
                        yield context.resolveMemberSignatures(receiverType, callSite.name());
                    }
                    case CONSTRUCTOR -> context.resolveConstructorSignatures(callSite.name());
                    case NAMED_CONSTRUCTOR ->
                            context.resolveNamedConstructorSignatures(
                                    callSite.name(), callSite.constructorName());
                };
        if (signatures.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(
                new PbsEditorialSignatureHelp(signatures, 0, callSite.activeParameter()));
    }

    private PbsEditorialRename planRename(
            final EditorialDocument cursorDocument,
            final int offset,
            final List<EditorialDocument> projectDocuments,
            final String newName) {
        if (cursorDocument == null || cursorDocument.ast() == null) {
            return PbsEditorialRename.refused("not renameable");
        }
        final DocumentContext cursor =
                buildContext(
                        cursorDocument.sourceText(),
                        cursorDocument.ast(),
                        cursorDocument.supplementalTopDecls(),
                        cursorDocument.feSurfaceContext());
        final RenameCursor renameCursor = cursor.renameCursorAt(offset);
        if (renameCursor.refusal() != null) {
            return PbsEditorialRename.refused(renameCursor.refusal());
        }
        if (newName != null) {
            if (!PbsLexer.isIdentifierLexeme(newName)) {
                return PbsEditorialRename.refused("invalid identifier");
            }
            if (cursor.collides(newName, renameCursor)) {
                return PbsEditorialRename.refused("name collision");
            }
        }
        final List<EditorialDocument> documents =
                projectDocuments == null || projectDocuments.isEmpty()
                        ? List.of(cursorDocument)
                        : projectDocuments;
        final LinkedHashMap<String, PbsEditorialLocation> sites = new LinkedHashMap<>();
        sites.putIfAbsent(
                locationKey(renameCursor.placeholder().span()), renameCursor.placeholder());
        final Set<String> identityKeys = locationKeys(renameCursor.identity());
        final Map<String, PbsEditorialLocation> declarations = new LinkedHashMap<>();
        for (final var location : renameCursor.identity())
            declarations.put(locationKey(location.span()), location);
        for (final EditorialDocument document : documents) {
            if (document == null || document.ast() == null) {
                continue;
            }
            final DocumentContext documentContext =
                    buildContext(
                            document.sourceText(),
                            document.ast(),
                            document.supplementalTopDecls(),
                            document.feSurfaceContext());
            for (final PbsEditorialLocation site :
                    documentContext.renameSitesMatching(
                            identityKeys, renameCursor.originalName())) {
                if (newName != null
                        && documentContext.collides(
                                newName,
                                new RenameCursor(
                                        renameCursor.originalName(),
                                        site,
                                        renameCursor.identity(),
                                        null))) {
                    return PbsEditorialRename.refused("name collision");
                }
                sites.putIfAbsent(locationKey(site.span()), site);
                final var declaration = documentContext.declarationAt((int) site.span().getStart());
                if (declaration != null) {
                    declarations.putIfAbsent(
                            locationKey(declaration), new PbsEditorialLocation(declaration));
                }
            }
            final FileId documentFileId =
                    document.ast().span() == null
                            ? FileId.none()
                            : document.ast().span().getFileId();
            for (final PbsEditorialLocation location : renameCursor.identity()) {
                if (location == null || location.span() == null || location.span().isNone()) {
                    continue;
                }
                if (location.span().length() != renameCursor.originalName().length()) {
                    continue;
                }
                if (location.span().getFileId() == null
                        || !location.span().getFileId().equals(documentFileId)) {
                    continue;
                }
                sites.putIfAbsent(locationKey(location.span()), location);
            }
        }
        if (sites.isEmpty()) {
            return PbsEditorialRename.refused("not renameable");
        }
        return PbsEditorialRename.applied(
                renameCursor.originalName(),
                renameCursor.placeholder(),
                List.copyOf(declarations.values()),
                List.copyOf(sites.values()));
    }

    private DocumentContext buildContext(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext) {
        return new DocumentContext(sourceText, ast, supplementalTopDecls, feSurfaceContext);
    }

    private static Set<String> locationKeys(final List<PbsEditorialLocation> locations) {
        final LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (locations == null) {
            return Set.of();
        }
        for (final PbsEditorialLocation location : locations) {
            if (location != null && location.span() != null) {
                keys.add(locationKey(location.span()));
            }
        }
        return Set.copyOf(keys);
    }

    private static String locationKey(final Span span) {
        final FileId fileId = span.getFileId();
        final int fileNumber = fileId == null ? -1 : fileId.getId();
        return fileNumber + ":" + span.getStart() + ":" + span.getEnd();
    }

    private static final class DocumentContext {
        private final String sourceText;
        private final Runnable check;
        private final PbsAst.File ast;
        private final PbsAst.File semanticAst;
        private final Map<Span, String> genericResolutions;
        private final Map<String, PbsAst.TopDecl> concreteSymbols;
        private final ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls;
        private final ReadOnlyList<PbsToken> tokens;
        private final List<Span> unterminatedLiterals;
        private final Model model;
        private final PbsFlowTypeOps typeOps = new PbsFlowTypeOps();
        private final PbsFlowExpressionAnalyzer expressionAnalyzer =
                new PbsFlowExpressionAnalyzer(typeOps);
        private final PbsSourceTypeFormatter typeFormatter;
        private final Map<String, TopDeclSymbol> topLevelSymbols;
        private final Map<String, TopDeclSymbol> importedSymbols;
        private final Map<String, TopDeclSymbol> supplementalSymbols;
        private final Map<String, PbsAst.TypeRef> aliasedTypeRefs;

        private DocumentContext(
                final String sourceText,
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final FESurfaceContext feSurfaceContext) {
            this(sourceText, ast, supplementalTopDecls, feSurfaceContext, () -> {});
        }

        private DocumentContext(
                final String sourceText,
                final PbsAst.File ast,
                final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
                final FESurfaceContext feSurfaceContext,
                final Runnable check) {
            this.check = check;
            check.run();
            this.sourceText = sourceText == null ? "" : sourceText;
            this.ast = Objects.requireNonNull(ast, "ast");
            final ArrayList<PbsAst.TopDecl> expandedSupplementals =
                    new ArrayList<>(
                            supplementalTopDecls == null
                                    ? List.of()
                                    : supplementalTopDecls.asList());
            this.importedSymbols = buildImportedSymbols(expandedSupplementals);
            this.editorialSupplementalTopDecls = ReadOnlyList.wrap(expandedSupplementals);
            final var lexicalIssues = DiagnosticSink.empty();
            this.tokens =
                    PbsLexer.lex(
                            this.sourceText,
                            FileId.none(),
                            lexicalIssues,
                            Integer.MAX_VALUE,
                            check);
            this.unterminatedLiterals =
                    lexicalIssues.stream()
                            .filter(issue ->
                                    LexErrors.E_LEX_UNTERMINATED_STRING
                                                    .name()
                                                    .equals(issue.getCode())
                                            || LexErrors.E_LEX_UNTERMINATED_DOC_TEXT_BLOCK
                                                    .name()
                                                    .equals(issue.getCode()))
                            .map(issue -> issue.getSpan())
                            .toList();
            var projection =
                    PbsGenericInstantiation.needed(ast)
                            || expandedSupplementals.stream()
                                    .anyMatch(d ->
                                            !PbsGenericInstantiation.parameters(
                                                                    d
                                                                                    instanceof
                                                                                    PbsAst
                                                                                                    .TypeBindingDecl
                                                                                            b
                                                                            ? b.declaration()
                                                                            : d)
                                                            .isEmpty()
                                                    && !(d instanceof PbsAst.ContractDecl));
            var concrete = new LinkedHashMap<String, PbsAst.TopDecl>();
            if (projection) {
                var prepared =
                        new PbsGenericInstantiation(
                                        List.of(new Source(ast, editorialSupplementalTopDecls)),
                                        DiagnosticSink.empty(),
                                        feSurfaceContext,
                                        check)
                                .prepare();
                semanticAst = prepared.files().get(ast.span().getFileId());
                genericResolutions = prepared.resolutions();
                for (var d : semanticAst.topDecls())
                    if (PbsContractTypes.applicationOrigin(d) != null)
                        concrete.put(PbsGenericInstantiation.name(d), d);
            } else {
                semanticAst = ast;
                genericResolutions = Map.of();
            }
            concreteSymbols = Map.copyOf(concrete);
            var modelSupplemental =
                    ReadOnlyList.wrap(
                            editorialSupplementalTopDecls.stream()
                                    .filter(d ->
                                            !projection
                                                    || PbsGenericInstantiation.parameters(
                                                                    d
                                                                                    instanceof
                                                                                    PbsAst
                                                                                                    .TypeBindingDecl
                                                                                            b
                                                                            ? b.declaration()
                                                                            : d)
                                                            .isEmpty())
                                    .toList());
            this.model =
                    Model.from(
                            semanticAst,
                            modelSupplemental,
                            feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext,
                            DiagnosticSink.empty(),
                            check);
            this.typeFormatter = new PbsSourceTypeFormatter(model.contractTypes);
            this.topLevelSymbols = buildTopLevelSymbols();
            this.supplementalSymbols = buildSupplementalSymbols();
            this.aliasedTypeRefs = buildAliasedTypeRefs();
        }

        private Map<String, TopDeclSymbol> buildTopLevelSymbols() {
            final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
            for (final var topDecl : ast.topDecls()) {
                check.run();
                final String name = topDeclName(topDecl);
                if (name == null || symbols.containsKey(name)) {
                    continue;
                }
                symbols.put(name, new TopDeclSymbol(name, topDecl, "current module"));
            }
            return Map.copyOf(symbols);
        }

        private Map<String, TopDeclSymbol> buildImportedSymbols(
                final ArrayList<PbsAst.TopDecl> expandedSupplementals) {
            final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
            for (final var importDecl : ast.imports()) {
                check.run();
                final String moduleLabel = formatModuleRef(importDecl.moduleRef());
                for (final var item : importDecl.items()) {
                    check.run();
                    final String localName =
                            item.alias() == null || item.alias().isBlank()
                                    ? item.name()
                                    : item.alias();
                    final var bindings =
                            expandedSupplementals.stream()
                                    .filter(d ->
                                            d instanceof PbsAst.TypeBindingDecl b
                                                    && b.name().equals(localName)
                                                    && b.span()
                                                            .getFileId()
                                                            .equals(ast.span().getFileId()))
                                    .map(d -> ((PbsAst.TypeBindingDecl) d).declaration())
                                    .distinct()
                                    .toList();
                    final PbsAst.TopDecl target =
                            bindings.size() == 1
                                    ? bindings.getFirst()
                                    : bindings.isEmpty()
                                            ? findSupplementalTopDecl(
                                                    item.name(), expandedSupplementals)
                                            : null;
                    if (target == null) {
                        continue;
                    }
                    symbols.put(
                            localName,
                            new TopDeclSymbol(
                                    localName,
                                    cloneTopDeclWithName(target, localName),
                                    moduleLabel));
                    if (!localName.equals(item.name())) {
                        expandedSupplementals.add(cloneTopDeclWithName(target, localName));
                    }
                }
            }
            return Map.copyOf(symbols);
        }

        private Map<String, TopDeclSymbol> buildSupplementalSymbols() {
            final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
            for (final var topDecl : editorialSupplementalTopDecls) {
                check.run();
                final String name = topDeclName(topDecl);
                if (name == null
                        || importedSymbols.containsKey(name)
                        || symbols.containsKey(name)) {
                    continue;
                }
                symbols.put(name, new TopDeclSymbol(name, topDecl, "imported context"));
            }
            return Map.copyOf(symbols);
        }

        private Map<String, PbsAst.TypeRef> buildAliasedTypeRefs() {
            final Map<String, PbsAst.TypeRef> typeRefs = new HashMap<>();
            for (final var entry : importedSymbols.entrySet()) {
                if (entry.getValue().decl() instanceof PbsAst.StructDecl structDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(structDecl.name(), structDecl.span()));
                } else if (entry.getValue().decl()
                        instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(builtinTypeDecl.name(), builtinTypeDecl.span()));
                } else if (entry.getValue().decl() instanceof PbsAst.ServiceDecl serviceDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(serviceDecl.name(), serviceDecl.span()));
                } else if (entry.getValue().decl() instanceof PbsAst.HostDecl hostDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(hostDecl.name(), hostDecl.span()));
                } else if (entry.getValue().decl() instanceof PbsAst.ContractDecl contractDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(contractDecl.name(), contractDecl.span()));
                } else if (entry.getValue().decl() instanceof PbsAst.EnumDecl enumDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(enumDecl.name(), enumDecl.span()));
                } else if (entry.getValue().decl() instanceof PbsAst.ErrorDecl errorDecl) {
                    typeRefs.put(
                            entry.getKey(),
                            PbsAst.TypeRef.simple(errorDecl.name(), errorDecl.span()));
                }
            }
            return Map.copyOf(typeRefs);
        }

        private ScopeState scopeStateAt(final int offset) {
            final CallableFrame callableFrame = callableFrameAt(offset);
            if (callableFrame == null) {
                return new ScopeState(new Scope(), null, TypeView.unit(), null, Set.of(), null);
            }
            final Scope scope = new Scope();
            if (callableFrame.implementation() != null) {
                scope.bind(
                        callableFrame.implementation().binderName(), callableFrame.receiverType());
            }
            for (final var parameter : callableFrame.parameters()) {
                scope.bindParameter(
                        parameter.name(),
                        typeOps.typeFromTypeRef(
                                parameter.typeRef(), model, callableFrame.receiverType()));
            }
            final Scope resolvedScope =
                    populateScopeUntilOffset(callableFrame.body(), scope, callableFrame, offset);
            return new ScopeState(
                    resolvedScope,
                    callableFrame.receiverType(),
                    callableFrame.returnType(),
                    callableFrame.resultErrorName(),
                    callableFrame.parameterNames(),
                    callableFrame.implementation());
        }

        private Scope populateScopeUntilOffset(
                final PbsAst.Block block,
                final Scope seedScope,
                final CallableFrame frame,
                final int offset) {
            final Scope scope = seedScope.copy();
            for (final var statement : block.statements()) {
                if (statement.span().getStart() >= offset) {
                    break;
                }
                if (statement.span().contains(offset)) {
                    var lambda = PbsLambdaTraversal.enclosing(statement, offset);
                    if (lambda != null
                            && (lambda.body().span().contains(offset)
                                    || lambda.parameters().stream()
                                            .anyMatch(p -> p.span().contains(offset)))) {
                        var captured = new Scope();
                        for (var capture : lambda.captures()) {
                            var type = scope.resolve(capture.name());
                            if (type != null) captured.bind(capture.name(), type, false);
                        }
                        for (var parameter : lambda.parameters())
                            captured.bindParameter(
                                    parameter.name(),
                                    typeOps.typeFromTypeRef(
                                            parameter.typeRef(), model, frame.receiverType()));
                        return lambda.body().span().contains(offset)
                                ? populateScopeUntilOffset(lambda.body(), captured, frame, offset)
                                : captured;
                    }
                    if (statement instanceof PbsAst.IfStatement ifStatement) {
                        if (ifStatement.thenBlock().span().contains(offset)
                                || (ifStatement.bindingSpan() != null
                                        && ifStatement.bindingSpan().contains(offset))) {
                            var successScope = scope.copy();
                            if (ifStatement.bindingName() != null) {
                                var optional =
                                        analyzeExpressionType(
                                                ifStatement.condition(),
                                                scope,
                                                null,
                                                frame.returnType(),
                                                frame.resultErrorName(),
                                                frame.receiverType());
                                if (optional.kind() == Kind.OPTIONAL)
                                    successScope.bind(ifStatement.bindingName(), optional.inner());
                            }
                            if (ifStatement.bindingSpan() != null
                                    && ifStatement.bindingSpan().contains(offset))
                                return successScope;
                            return populateScopeUntilOffset(
                                    ifStatement.thenBlock(), successScope, frame, offset);
                        }
                        if (ifStatement.elseBlock() != null
                                && ifStatement.elseBlock().span().contains(offset)) {
                            return populateScopeUntilOffset(
                                    ifStatement.elseBlock(), scope, frame, offset);
                        }
                        if (ifStatement.elseIf() != null
                                && ifStatement.elseIf().span().contains(offset)) {
                            final var nestedBlock =
                                    new PbsAst.Block(
                                            ReadOnlyList.wrap(List.of(ifStatement.elseIf())),
                                            null,
                                            ifStatement.elseIf().span());
                            return populateScopeUntilOffset(nestedBlock, scope, frame, offset);
                        }
                    } else if (statement instanceof PbsAst.ForStatement forStatement) {
                        if (forStatement.body().span().contains(offset)) {
                            final Scope loopScope = scope.copy();
                            loopScope.bind(
                                    forStatement.iteratorName(),
                                    typeOps.typeFromTypeRef(
                                            forStatement.iteratorType(),
                                            model,
                                            frame.receiverType()));
                            return populateScopeUntilOffset(
                                    forStatement.body(), loopScope, frame, offset);
                        }
                    } else if (statement instanceof PbsAst.WhileStatement whileStatement
                            && whileStatement.body().span().contains(offset)) {
                        return populateScopeUntilOffset(
                                whileStatement.body(), scope, frame, offset);
                    }
                    return scope;
                }
                applyStatementEffects(statement, scope, frame);
            }
            return scope;
        }

        private void applyStatementEffects(
                final PbsAst.Statement statement, final Scope scope, final CallableFrame frame) {
            if (statement instanceof PbsAst.LetStatement letStatement) {
                final PbsAst.TypeRef explicitType =
                        aliasExpandedTypeRef(letStatement.explicitType());
                final TypeView expectedType =
                        explicitType == null
                                ? null
                                : typeOps.typeFromTypeRef(
                                        explicitType, model, frame.receiverType());
                final TypeView inferredType =
                        analyzeExpressionType(
                                letStatement.initializer(),
                                scope,
                                expectedType,
                                frame.returnType(),
                                frame.resultErrorName(),
                                frame.receiverType());
                final TypeView resolvedType = expectedType == null ? inferredType : expectedType;
                scope.bind(letStatement.name(), resolvedType, !letStatement.isConst());
            }
        }

        private TypeView analyzeExpressionType(
                final PbsAst.Expression expression,
                final Scope scope,
                final TypeView expectedType,
                final TypeView returnType,
                final String resultErrorName,
                final TypeView receiverType) {
            return expressionAnalyzer
                    .analyzeExpression(
                            expression,
                            scope,
                            expectedType,
                            returnType,
                            resultErrorName,
                            receiverType,
                            model,
                            DiagnosticSink.empty(),
                            ExprUse.VALUE,
                            true,
                            this::analyzeNestedBlock)
                    .type();
        }

        private TypeView analyzeNestedBlock(
                final PbsAst.Block block,
                final Scope outerScope,
                final TypeView returnType,
                final String resultErrorName,
                final TypeView receiverType,
                final Model ignoredModel,
                final DiagnosticSink diagnostics,
                final boolean valueContext,
                final TypeView blockExpectedType) {
            final Scope scoped = outerScope.copy();
            for (final var statement : block.statements()) {
                if (statement instanceof PbsAst.LetStatement letStatement) {
                    final PbsAst.TypeRef explicitType =
                            aliasExpandedTypeRef(letStatement.explicitType());
                    final TypeView expectedType =
                            explicitType == null
                                    ? null
                                    : typeOps.typeFromTypeRef(explicitType, model, receiverType);
                    final TypeView inferredType =
                            expressionAnalyzer
                                    .analyzeExpression(
                                            letStatement.initializer(),
                                            scoped,
                                            expectedType,
                                            returnType,
                                            resultErrorName,
                                            receiverType,
                                            model,
                                            diagnostics,
                                            ExprUse.VALUE,
                                            true,
                                            this::analyzeNestedBlock)
                                    .type();
                    scoped.bind(
                            letStatement.name(),
                            expectedType == null ? inferredType : expectedType,
                            !letStatement.isConst());
                }
            }
            if (block.tailExpression() == null) {
                return TypeView.unit();
            }
            return expressionAnalyzer
                    .analyzeExpression(
                            block.tailExpression(),
                            scoped,
                            blockExpectedType,
                            returnType,
                            resultErrorName,
                            receiverType,
                            model,
                            diagnostics,
                            ExprUse.VALUE,
                            valueContext,
                            this::analyzeNestedBlock)
                    .type();
        }

        private CallableFrame callableFrameAt(final int offset) {
            return callableFrameAt(offset, false);
        }

        private CallableFrame callableFrameAt(
                final int offset, final boolean includeImplementationHeaders) {
            for (var declaration : ast.topDecls()) {
                if (!(declaration instanceof PbsAst.ImplementsDecl implementation)
                        || !implementation.span().contains(offset)) {
                    continue;
                }
                for (var method : implementation.methods()) {
                    if (method.body() != null
                            && (includeImplementationHeaders ? method.span() : method.body().span())
                                    .contains(offset)) {
                        return new CallableFrame(
                                method.parameters(),
                                method.body(),
                                TypeView.struct(implementation.ownerType().name()),
                                typeOps.callableReturnType(
                                        method.returnKind(),
                                        method.returnType(),
                                        method.resultErrorType(),
                                        model),
                                errorName(method.resultErrorType()),
                                implementation);
                    }
                }
            }
            var declarations = new ArrayList<PbsAst.TopDecl>();
            for (var d : ast.topDecls())
                if (!PbsGenericInstantiation.parameters(d).isEmpty()) declarations.add(d);
            declarations.addAll(semanticAst.topDecls().asList());
            for (final var topDecl : declarations) {
                if (topDecl instanceof PbsAst.FunctionDecl functionDecl
                        && functionDecl.span().contains(offset)) {
                    return new CallableFrame(
                            functionDecl.parameters(),
                            functionDecl.body(),
                            null,
                            typeOps.callableReturnType(
                                    functionDecl.returnKind(),
                                    functionDecl.returnType(),
                                    functionDecl.resultErrorType(),
                                    model),
                            errorName(functionDecl.resultErrorType()));
                }
                if (topDecl instanceof PbsAst.StructDecl structDecl
                        && structDecl.span().contains(offset)) {
                    final TypeView receiverType = TypeView.struct(structDecl.name());
                    for (final var method : structDecl.methods()) {
                        if (method.span().getFileId().equals(ast.span().getFileId())
                                && method.span().contains(offset)) {
                            return new CallableFrame(
                                    method.parameters(),
                                    method.body(),
                                    receiverType,
                                    typeOps.callableReturnType(
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType(),
                                            model),
                                    errorName(method.resultErrorType()));
                        }
                    }
                    for (final var ctor : structDecl.ctors()) {
                        if (ctor.span().contains(offset)) {
                            return new CallableFrame(
                                    ctor.parameters(),
                                    ctor.body(),
                                    receiverType,
                                    TypeView.unit(),
                                    null);
                        }
                    }
                }
                if (topDecl instanceof PbsAst.ServiceDecl serviceDecl
                        && serviceDecl.span().contains(offset)) {
                    final TypeView receiverType = TypeView.service(serviceDecl.name());
                    for (final var method : serviceDecl.methods()) {
                        if (method.span().getFileId().equals(ast.span().getFileId())
                                && method.span().contains(offset)) {
                            return new CallableFrame(
                                    method.parameters(),
                                    method.body(),
                                    receiverType,
                                    typeOps.callableReturnType(
                                            method.returnKind(),
                                            method.returnType(),
                                            method.resultErrorType(),
                                            model),
                                    errorName(method.resultErrorType()));
                        }
                    }
                }
            }
            return null;
        }

        private List<PbsEditorialCompletionCandidate> generalCompletions(
                final ScopeState scopeState, Set<String> visible) {
            final Map<String, PbsEditorialCompletionCandidate> completions = new LinkedHashMap<>();
            if (visible == null && model.hasAssetNamespaceRoot())
                completions.put(
                        "assets",
                        new PbsEditorialCompletionCandidate(
                                "assets", PbsEditorialSymbolKind.FIELD, "Project assets", ""));
            for (final var keyword : KEYWORDS) {
                final String detail =
                        switch (keyword) {
                            case "for" -> "for i: int from start until end { ... }";
                            case "iterate" -> "iterate array using item { ... }";
                            case "until" -> "Exclusive upper bound of a for loop";
                            case "from" -> "Starting value of a for loop";
                            case "step" -> "Optional increment of a for loop";
                            default -> "";
                        };
                completions.put(
                        keyword,
                        new PbsEditorialCompletionCandidate(
                                keyword, PbsEditorialSymbolKind.KEYWORD, detail, ""));
            }
            for (final var parameterName : scopeState.parameterNames()) {
                final TypeView type = scopeState.scope().resolve(parameterName);
                completions.put(
                        parameterName,
                        new PbsEditorialCompletionCandidate(
                                parameterName,
                                PbsEditorialSymbolKind.PARAMETER,
                                formatType(type),
                                "local parameter"));
            }
            for (final var entry : scopeState.scope().entries().entrySet()) {
                if (scopeState.parameterNames().contains(entry.getKey())
                        || entry.getKey().startsWith("$iterate_")) {
                    continue;
                }
                completions.put(
                        entry.getKey(),
                        new PbsEditorialCompletionCandidate(
                                entry.getKey(),
                                PbsEditorialSymbolKind.LOCAL,
                                formatType(entry.getValue().type()),
                                entry.getValue().mutable()
                                        ? "local mutable binding"
                                        : "local const binding"));
            }
            if (visible != null) {
                for (var entry : model.sourceBindings.declarations().entrySet()) {
                    check.run();
                    if (entry.getValue().isEmpty()) continue;
                    var first = entry.getValue().getFirst();
                    var candidate =
                            completionFromTopDecl(
                                    new TopDeclSymbol(entry.getKey(), first, "source"));
                    if (first instanceof PbsAst.FunctionDecl) {
                        boolean requiresArguments =
                                entry.getValue().stream()
                                        .filter(PbsAst.FunctionDecl.class::isInstance)
                                        .map(PbsAst.FunctionDecl.class::cast)
                                        .anyMatch(function -> !function.parameters().isEmpty());
                        candidate =
                                new PbsEditorialCompletionCandidate(
                                        candidate.label(),
                                        candidate.kind(),
                                        candidate.detail(),
                                        candidate.origin(),
                                        candidate.documentation(),
                                        requiresArguments);
                    }
                    completions.putIfAbsent(entry.getKey(), candidate);
                }
            } else {
                for (final var entry : importedSymbols.entrySet())
                    completions.putIfAbsent(
                            entry.getKey(), completionFromTopDecl(entry.getValue()));
                for (final var entry : supplementalSymbols.entrySet())
                    completions.putIfAbsent(
                            entry.getKey(), completionFromTopDecl(entry.getValue()));
                for (final var entry : topLevelSymbols.entrySet())
                    completions.putIfAbsent(
                            entry.getKey(), completionFromTopDecl(entry.getValue()));
            }
            return List.copyOf(completions.values());
        }

        private boolean isBaseReceiver(final int dotTokenIndex, final ScopeState scopeState) {
            final Integer receiverIndex = previousSignificantTokenIndex(dotTokenIndex);
            return scopeState.implementation() != null
                    && scopeState.implementation().override()
                    && !scopeState.scope().entries().containsKey("base")
                    && receiverIndex != null
                    && token(receiverIndex).lexeme().equals("base")
                    && receiverExpressionBefore(dotTokenIndex) instanceof PbsAst.IdentifierExpr id
                    && !id.applied()
                    && id.name().equals("base");
        }

        private PbsEditorialSignature baseSignature(final PbsAst.FunctionDecl method) {
            return signatureFromFunction(
                    method.name(),
                    method.parameters(),
                    method.returnKind(),
                    method.returnType(),
                    method.resultErrorType());
        }

        private List<PbsEditorialCompletionCandidate> baseCompletions(final ScopeState scopeState) {
            final var previous = scopeState.implementation().previousImplementation();
            if (previous == null) return List.of();
            final Map<String, PbsEditorialCompletionCandidate> completions = new LinkedHashMap<>();
            for (var method : previous.methods()) {
                completions.putIfAbsent(
                        method.name(),
                        new PbsEditorialCompletionCandidate(
                                method.name(),
                                PbsEditorialSymbolKind.METHOD,
                                baseSignature(method).label(),
                                previous.ownerName(),
                                documentationFromAttributes(method.attributes())));
            }
            return List.copyOf(completions.values());
        }

        private Optional<PbsEditorialResolvedSymbol> baseMemberHover(
                final String name, final ScopeState scopeState) {
            final var previous = scopeState.implementation().previousImplementation();
            if (previous == null) return Optional.empty();
            final var methods =
                    previous.methods().stream()
                            .filter(method -> method.name().equals(name))
                            .toList();
            if (methods.isEmpty()) return Optional.empty();
            final var signatures = methods.stream().map(this::baseSignature).toList();
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            name,
                            PbsEditorialSymbolKind.METHOD,
                            signatures.getFirst().label(),
                            previous.ownerName(),
                            signatures,
                            documentationFromAttributes(methods.getFirst().attributes())));
        }

        private List<PbsEditorialCompletionCandidate> memberCompletions(
                final TypeView receiverType) {
            return memberCompletions(receiverType, false);
        }

        private String memberOrigin(TypeView receiver, Span declaration) {
            if (declaration == null) return receiver.name();
            var symbol = resolveTopDeclSymbol(receiver.name());
            if (symbol != null
                    && symbol.decl() instanceof PbsAst.StructDecl s
                    && s.composition() != null)
                return s.composition().memberOrigins().getOrDefault(declaration, receiver.name());
            return receiver.name();
        }

        private boolean privateHelper(TypeView receiver, String name) {
            var symbol = topLevelSymbols.get(receiver.name());
            if (symbol == null) symbol = importedSymbols.get(receiver.name());
            if (symbol == null) symbol = supplementalSymbols.get(receiver.name());
            return symbol != null
                    && symbol.decl() instanceof PbsAst.StructDecl owner
                    && owner.methods().stream()
                            .anyMatch(m -> m.name().equals(name) && PbsMixins.privateMethod(m));
        }

        private boolean visibleMember(TypeView receiverType, String name, boolean ownFields) {
            if (receiverType == null || receiverType.kind() == Kind.UNKNOWN) return false;
            if (receiverType.kind() != Kind.STRUCT) return true;
            if (model.isSdkPrivateMember(receiverType, name)) return false;
            if (!ownFields && privateHelper(receiverType, name)) return false;
            var symbolic = symbolicStruct(receiverType);
            if (symbolic != null) {
                var field =
                        symbolic.fields().stream().filter(f -> f.name().equals(name)).findFirst();
                if (field.isPresent()) return ownFields || field.get().isPublic();
            }
            var owner = model.structInfo(receiverType);
            var field = owner == null ? null : owner.fields().get(name);
            return field == null || ownFields || field.isPublic();
        }

        private List<PbsEditorialCompletionCandidate> memberCompletions(
                final TypeView receiverType, boolean ownFields) {
            if (receiverType == null) {
                return List.of();
            }
            final Map<String, PbsEditorialCompletionCandidate> completions = new LinkedHashMap<>();
            var symbolic = symbolicStruct(receiverType);
            if (symbolic != null) {
                for (var field : symbolic.fields())
                    if (ownFields || field.isPublic())
                        completions.put(
                                field.name(),
                                new PbsEditorialCompletionCandidate(
                                        field.name(),
                                        PbsEditorialSymbolKind.FIELD,
                                        field.typeRef().surface(),
                                        symbolic.name()));
                for (var method : symbolic.methods())
                    if (PbsSdkCollections.attribute(method.attributes(), "SdkPrivate") == null
                            && (ownFields || !PbsMixins.privateMethod(method)))
                        completions.put(
                                method.name(),
                                new PbsEditorialCompletionCandidate(
                                        method.name(),
                                        PbsEditorialSymbolKind.METHOD,
                                        signatureFromFunction(
                                                        method.name(),
                                                        method.parameters(),
                                                        method.returnKind(),
                                                        method.returnType(),
                                                        method.resultErrorType())
                                                .label(),
                                        symbolic.name(),
                                        "",
                                        !method.parameters().isEmpty()));
                return List.copyOf(completions.values());
            }
            if (receiverType.kind() == Kind.ARRAY) {
                return List.of(
                        new PbsEditorialCompletionCandidate(
                                "length", PbsEditorialSymbolKind.FIELD, "long", "array"),
                        new PbsEditorialCompletionCandidate(
                                "clear",
                                PbsEditorialSymbolKind.METHOD,
                                "clear(index: int | long) -> unit",
                                "array",
                                "",
                                true));
            }
            if (receiverType.kind() == Kind.OPTIONAL) {
                return List.of(
                        new PbsEditorialCompletionCandidate(
                                "hasSome",
                                PbsEditorialSymbolKind.METHOD,
                                "hasSome() -> bool",
                                "optional",
                                "",
                                false),
                        new PbsEditorialCompletionCandidate(
                                "hasNone",
                                PbsEditorialSymbolKind.METHOD,
                                "hasNone() -> bool",
                                "optional",
                                "",
                                false));
            }
            if (receiverType.kind() == Kind.STRUCT) {
                final StructInfo structInfo = model.structInfo(receiverType);
                if (structInfo != null) {
                    for (final var field : structInfo.fields().entrySet()) {
                        if (model.isSdkPrivateMember(receiverType, field.getKey())
                                || !ownFields && !field.getValue().isPublic()) continue;
                        completions.put(
                                field.getKey(),
                                new PbsEditorialCompletionCandidate(
                                        field.getKey(),
                                        PbsEditorialSymbolKind.FIELD,
                                        formatType(field.getValue().type()),
                                        receiverType.name()));
                    }
                    for (final var method : structInfo.methods().entrySet()) {
                        if (model.isSdkPrivateMember(receiverType, method.getKey())
                                || !ownFields && privateHelper(receiverType, method.getKey()))
                            continue;
                        completions.put(
                                method.getKey(),
                                new PbsEditorialCompletionCandidate(
                                        method.getKey(),
                                        PbsEditorialSymbolKind.METHOD,
                                        formatCallableDetails(method.getValue()),
                                        receiverType.name(),
                                        documentationFromCallables(method.getValue()),
                                        method.getValue().stream()
                                                .anyMatch(callable ->
                                                        !callable.parameters().isEmpty())));
                    }
                }
            } else if (receiverType.kind() == Kind.SERVICE
                    || receiverType.kind() == Kind.CONTRACT) {
                var prefix = receiverType.name() + ".";
                model.serviceConstants.forEach((name, constant) -> {
                    if (name.startsWith(prefix)
                            && !model.isSdkPrivateMember(receiverType, constant.name()))
                        completions.put(
                                constant.name(),
                                new PbsEditorialCompletionCandidate(
                                        constant.name(),
                                        PbsEditorialSymbolKind.CONST,
                                        formatType(model.constTypes.get(name)),
                                        receiverType.name(),
                                        Model.documentationFromAttributes(constant.attributes())));
                });
                final Map<String, List<CallableSymbol>> methods =
                        receiverType.kind() == Kind.SERVICE
                                ? Optional.ofNullable(model.services.get(receiverType.name()))
                                        .map(ServiceInfo::methods)
                                        .orElse(Map.of())
                                : Optional.ofNullable(model.contractInfo(receiverType))
                                        .map(ContractInfo::methods)
                                        .orElse(Map.of());
                for (final var method : methods.entrySet()) {
                    if (model.isSdkPrivateMember(receiverType, method.getKey())) continue;
                    completions.put(
                            method.getKey(),
                            new PbsEditorialCompletionCandidate(
                                    method.getKey(),
                                    PbsEditorialSymbolKind.METHOD,
                                    formatCallableDetails(method.getValue()),
                                    receiverType.name(),
                                    documentationFromCallables(method.getValue()),
                                    method.getValue().stream()
                                            .anyMatch(
                                                    callable -> !callable.parameters().isEmpty())));
                }
            }
            return List.copyOf(completions.values());
        }

        private PbsAst.StructDecl symbolicStruct(TypeView receiver) {
            if (receiver == null || receiver.kind() != Kind.STRUCT) return null;
            return ast.topDecls().stream()
                    .filter(d ->
                            d instanceof PbsAst.StructDecl s
                                    && !s.typeParameters().isEmpty()
                                    && s.name().equals(receiver.name()))
                    .map(d -> (PbsAst.StructDecl) d)
                    .findFirst()
                    .orElse(null);
        }

        private Optional<PbsEditorialResolvedSymbol> resolveSymbolHover(
                final String symbolName, final int tokenIndex, final ScopeState scopeState) {
            final Scope.LocalSymbol localSymbol = scopeState.scope().entries().get(symbolName);
            if (localSymbol != null) {
                final var kind =
                        localSymbol.parameter()
                                ? PbsEditorialSymbolKind.PARAMETER
                                : PbsEditorialSymbolKind.LOCAL;
                final var origin =
                        localSymbol.parameter()
                                ? "local parameter"
                                : localSymbol.mutable()
                                        ? "local mutable binding"
                                        : "local const binding";
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                symbolName,
                                kind,
                                formatType(localSymbol.type()),
                                origin,
                                List.of(),
                                ""));
            }
            final Integer previousTokenIndex = previousSignificantTokenIndex(tokenIndex);
            if (previousTokenIndex != null
                    && token(previousTokenIndex).kind() == PbsTokenKind.NEW) {
                final TopDeclSymbol topDeclSymbol = resolveTopDeclSymbol(symbolName);
                if (topDeclSymbol != null) {
                    return Optional.of(
                            constructorSymbolFromTopDecl(
                                    topDeclSymbol, resolveConstructorSignatures(symbolName)));
                }
            }
            final TopDeclSymbol importedSymbol = importedSymbols.get(symbolName);
            if (importedSymbol != null) {
                return Optional.of(
                        symbolFromTopDecl(
                                importedSymbol, signaturesForTopDecl(importedSymbol.decl())));
            }
            final TopDeclSymbol supplementalSymbol = supplementalSymbols.get(symbolName);
            if (supplementalSymbol != null) {
                return Optional.of(
                        symbolFromTopDecl(
                                supplementalSymbol,
                                signaturesForTopDecl(supplementalSymbol.decl())));
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(symbolName);
            if (topLevelSymbol != null) {
                return Optional.of(
                        symbolFromTopDecl(
                                topLevelSymbol, signaturesForTopDecl(topLevelSymbol.decl())));
            }
            if (PbsPrimitiveTypes.contains(symbolName)) {
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                symbolName,
                                PbsEditorialSymbolKind.BUILTIN_TYPE,
                                "builtin scalar type",
                                "",
                                List.of(),
                                ""));
            }
            return Optional.empty();
        }

        private Optional<PbsEditorialResolvedSymbol> memberDeclarationHover(
                String name, int offset) {
            final var declaration = declarationAt(offset);
            if (declaration == null) return Optional.empty();
            for (final var owner : ast.topDecls()) {
                if (!owner.span().contains(offset)) continue;
                if (owner instanceof PbsAst.FunctionDecl function
                        && function.name().equals(name)
                        && function.span().getStart() == declaration.getStart()
                        && function.span().getEnd() == declaration.getEnd()) {
                    final var symbol = new TopDeclSymbol(name, function, "current module");
                    return Optional.of(symbolFromTopDecl(symbol, signaturesForTopDecl(function)));
                }
                final ReadOnlyList<PbsAst.FunctionSignature> signatures =
                        switch (owner) {
                            case PbsAst.HostDecl host -> host.signatures();
                            case PbsAst.ContractDecl contract -> contract.signatures();
                            case PbsAst.BuiltinTypeDecl builtin -> builtin.signatures();
                            default -> ReadOnlyList.empty();
                        };
                for (final var signature : signatures) {
                    if (!signature.name().equals(name) || !signature.span().contains(offset))
                        continue;
                    final var label =
                            signatureFromFunction(
                                    name,
                                    signature.parameters(),
                                    signature.returnKind(),
                                    signature.returnType(),
                                    signature.resultErrorType());
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    name,
                                    PbsEditorialSymbolKind.METHOD,
                                    label.label(),
                                    topDeclName(owner),
                                    List.of(label),
                                    documentationFromAttributes(signature.attributes()),
                                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                            signature.attributes()),
                                    signature.span()));
                }
                final ReadOnlyList<PbsAst.FunctionDecl> methods =
                        switch (owner) {
                            case PbsAst.StructDecl struct -> struct.methods();
                            case PbsAst.ServiceDecl service -> service.methods();
                            default -> ReadOnlyList.empty();
                        };
                for (final var method : methods) {
                    if (!method.name().equals(name) || !method.span().contains(offset)) continue;
                    final var label =
                            signatureFromFunction(
                                    name,
                                    method.parameters(),
                                    method.returnKind(),
                                    method.returnType(),
                                    method.resultErrorType());
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    name,
                                    PbsEditorialSymbolKind.METHOD,
                                    label.label(),
                                    topDeclName(owner),
                                    List.of(label),
                                    documentationFromAttributes(method.attributes()),
                                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                                            method.attributes()),
                                    method.span()));
                }
            }
            return Optional.empty();
        }

        private Optional<PbsEditorialResolvedSymbol> resolveMemberHover(
                final TypeView receiverType, final String memberName) {
            if (receiverType == null) {
                return Optional.empty();
            }
            if (receiverType.kind() == Kind.ROM) {
                var rom = model.romModels.declared(receiverType.name());
                if (rom == null) return Optional.empty();
                var fields =
                        rom.fields().stream().filter(f -> f.name().equals(memberName)).toList();
                if (fields.size() != 1) return Optional.empty();
                var field = fields.getFirst();
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                memberName,
                                PbsEditorialSymbolKind.FIELD,
                                field.typeRef().surface(),
                                rom.name(),
                                List.of(),
                                "",
                                "",
                                field.span()));
            }
            var symbolic = symbolicStruct(receiverType);
            if (symbolic != null) {
                var field =
                        symbolic.fields().stream()
                                .filter(f -> f.name().equals(memberName))
                                .findFirst();
                if (field.isPresent())
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.FIELD,
                                    field.get().typeRef().surface(),
                                    symbolic.name(),
                                    List.of(),
                                    "",
                                    "",
                                    field.get().span()));
                var methods =
                        signaturesForTopDecl(symbolic).stream()
                                .filter(s -> s.label().startsWith(memberName + "("))
                                .toList();
                if (!methods.isEmpty())
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.METHOD,
                                    methods.getFirst().label(),
                                    symbolic.name(),
                                    methods,
                                    "",
                                    "",
                                    symbolic.methods().stream()
                                            .filter(method -> method.name().equals(memberName))
                                            .map(PbsAst.FunctionDecl::span)
                                            .findFirst()
                                            .orElse(null)));
            }
            if (receiverType.kind() == Kind.ARRAY || receiverType.kind() == Kind.OPTIONAL) {
                return memberCompletions(receiverType).stream()
                        .filter(item -> item.label().equals(memberName))
                        .findFirst()
                        .map(item ->
                                new PbsEditorialResolvedSymbol(
                                        item.label(),
                                        item.kind(),
                                        item.detail(),
                                        item.origin(),
                                        List.of(),
                                        ""));
            }
            if (receiverType.kind() == Kind.TYPE_REF
                    && model.knownBuiltinTypeNames.contains(receiverType.name())) {
                final StructInfo builtin = model.structInfo(receiverType);
                final List<CallableSymbol> methods =
                        builtin == null ? null : builtin.methods().get(memberName);
                if (methods != null && !methods.isEmpty())
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.METHOD,
                                    formatCallableDetails(methods),
                                    receiverType.name(),
                                    signaturesFromCallables(methods),
                                    documentationFromCallables(methods),
                                    methods.getFirst().documentationCode(),
                                    methods.getFirst().span()));
            }
            if (receiverType.kind() == Kind.STRUCT) {
                final StructInfo structInfo = model.structInfo(receiverType);
                if (structInfo == null) {
                    return Optional.empty();
                }
                final StructFieldInfo field = structInfo.fields().get(memberName);
                if (field != null) {
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.FIELD,
                                    formatType(field.type()),
                                    memberOrigin(
                                            receiverType,
                                            structFieldSpan(receiverType.name(), memberName)),
                                    List.of(),
                                    "",
                                    "",
                                    structFieldSpan(receiverType.name(), memberName)));
                }
                final List<CallableSymbol> methods = structInfo.methods().get(memberName);
                if (methods != null && !methods.isEmpty()) {
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.METHOD,
                                    formatCallableDetails(methods),
                                    memberOrigin(receiverType, methods.getFirst().span()),
                                    signaturesFromCallables(methods),
                                    documentationFromCallables(methods),
                                    methods.getFirst().documentationCode(),
                                    methods.getFirst().span()));
                }
            }
            if (receiverType.kind() == Kind.SERVICE || receiverType.kind() == Kind.CONTRACT) {
                var key = receiverType.name() + "." + memberName;
                var constant = model.serviceConstants.get(key);
                if (constant != null)
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.CONST,
                                    formatType(model.constTypes.get(key)),
                                    receiverType.name(),
                                    List.of(),
                                    Model.documentationFromAttributes(constant.attributes()),
                                    "",
                                    constant.span()));
                final Map<String, List<CallableSymbol>> methods =
                        receiverType.kind() == Kind.SERVICE
                                ? Optional.ofNullable(model.services.get(receiverType.name()))
                                        .map(ServiceInfo::methods)
                                        .orElse(Map.of())
                                : Optional.ofNullable(model.contractInfo(receiverType))
                                        .map(ContractInfo::methods)
                                        .orElse(Map.of());
                final List<CallableSymbol> signatures = methods.get(memberName);
                if (signatures != null && !signatures.isEmpty()) {
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    memberName,
                                    PbsEditorialSymbolKind.METHOD,
                                    formatCallableDetails(signatures),
                                    receiverType.name(),
                                    signaturesFromCallables(signatures),
                                    documentationFromCallables(signatures),
                                    signatures.getFirst().documentationCode(),
                                    signatures.getFirst().span()));
                }
            }
            return Optional.empty();
        }

        private List<PbsEditorialDocumentSymbol> declarationSymbols;

        private Span declarationAt(final int offset) {
            final Integer index = identifierTokenIndexAt(offset);
            if (index == null) return null;
            final var token = token(index);
            final var name = new Span(ast.span().getFileId(), token.start(), token.end());
            for (var declaration : ast.topDecls()) {
                if (declaration instanceof PbsAst.EnumDecl enumeration) {
                    for (var entry : enumeration.cases()) {
                        if (entry.name().equals(token.lexeme())
                                && entry.span().getStart() == token.start()) return entry.span();
                    }
                }
            }
            if (declarationSymbols == null) declarationSymbols = PbsAstDocumentSymbols.list(ast);
            final Span symbol = symbolDeclarationAt(declarationSymbols, name, index);
            if (symbol != null) return symbol;
            final var typeParameter = typeParameterAt(token.lexeme(), offset);
            if (typeParameter != null
                    && locationKey(name).equals(locationKey(typeParameter.span()))) {
                return typeParameter.span();
            }
            final var frame = callableFrameAt(offset, true);
            if (frame == null || frame.body() == null) {
                return signatureParameterAt(name, token.lexeme());
            }
            final Span binding =
                    bindingSpan(
                            frame.body(),
                            token.lexeme(),
                            offset,
                            frame.parameters().stream()
                                    .filter(parameter -> token.lexeme().equals(parameter.name()))
                                    .map(PbsAst.Parameter::span)
                                    .findFirst()
                                    .orElse(null));
            return binding != null
                            && binding.getFileId().equals(name.getFileId())
                            && binding.getEnd() >= name.getEnd()
                            && (binding.getStart() == name.getStart()
                                    || loopNameFollows(index, binding))
                    ? binding
                    : null;
        }

        private Span signatureParameterAt(final Span name, final String spelling) {
            for (final var declaration : ast.topDecls()) {
                if (!declaration.span().contains(name.getStart())) continue;
                final ReadOnlyList<PbsAst.FunctionSignature> signatures =
                        switch (declaration) {
                            case PbsAst.HostDecl host -> host.signatures();
                            case PbsAst.ContractDecl contract -> contract.signatures();
                            case PbsAst.BuiltinTypeDecl builtin -> builtin.signatures();
                            default -> ReadOnlyList.empty();
                        };
                for (final var signature : signatures) {
                    for (final var parameter : signature.parameters()) {
                        final var span = parameter.span();
                        if (parameter.name().equals(spelling)
                                && span.getFileId().equals(name.getFileId())
                                && span.getStart() == name.getStart()
                                && span.getEnd() >= name.getEnd()) return span;
                    }
                }
            }
            return null;
        }

        private boolean loopNameFollows(final int index, final Span span) {
            final Integer preceding = previousSignificantTokenIndex(index);
            return preceding != null
                    && token(preceding).kind() == PbsTokenKind.FOR
                    && token(preceding).start() == span.getStart();
        }

        private Span symbolDeclarationAt(
                final List<PbsEditorialDocumentSymbol> symbols, final Span name, final int index) {
            for (final var symbol : symbols) {
                final Span span = symbol.span();
                if (!name.getFileId().equals(span.getFileId()) || !span.contains(name.getStart()))
                    continue;
                if (symbol.name().equals(token(index).lexeme())
                        && beginsDeclaration(symbol.kind(), span, index)) {
                    return span;
                }
                final Span child = symbolDeclarationAt(symbol.children(), name, index);
                if (child != null) return child;
            }
            return null;
        }

        private boolean beginsDeclaration(
                final PbsEditorialSymbolKind kind, final Span span, final int index) {
            final Integer preceding = previousSignificantTokenIndex(index);
            if (preceding == null) return false;
            final var previous = token(preceding);
            return switch (kind) {
                case FUNCTION, METHOD ->
                        previous.kind() == PbsTokenKind.FN && previous.start() == span.getStart();
                case CONSTRUCTOR ->
                        previous.kind() == PbsTokenKind.CTOR && previous.start() == span.getStart();
                case FIELD ->
                        token(index).start() == span.getStart()
                                || fieldPrefixStartsAt(preceding, span);
                case STRUCT, SERVICE, HOST, CONTRACT, ENUM, ERROR, GLOBAL, CONST, BUILTIN_TYPE -> {
                    if (kind == PbsEditorialSymbolKind.STRUCT
                            && previous.lexeme().equals("rom")
                            && previous.start() == span.getStart()) yield true;
                    Integer start = previousSignificantTokenIndex(preceding);
                    if (kind == PbsEditorialSymbolKind.BUILTIN_TYPE && start != null) {
                        start = previousSignificantTokenIndex(start);
                    }
                    yield start != null
                            && token(start).kind() == PbsTokenKind.DECLARE
                            && token(start).start() == span.getStart();
                }
                default -> false;
            };
        }

        private boolean fieldPrefixStartsAt(final int preceding, final Span span) {
            Integer index = preceding;
            if (token(index).kind() == PbsTokenKind.MUT)
                index = previousSignificantTokenIndex(index);
            if (index != null && token(index).kind() == PbsTokenKind.PUB) {
                if (token(index).start() == span.getStart()) return true;
                index = previousSignificantTokenIndex(index);
            }
            while (index != null
                    && token(index).kind() == PbsTokenKind.RIGHT_BRACKET
                    && token(index).start() >= span.getStart()) {
                do {
                    index = previousSignificantTokenIndex(index);
                } while (index != null
                        && token(index).kind() != PbsTokenKind.LEFT_BRACKET
                        && token(index).start() > span.getStart());
                if (index == null || token(index).kind() != PbsTokenKind.LEFT_BRACKET) return false;
                if (token(index).start() == span.getStart()) return true;
                index = previousSignificantTokenIndex(index);
            }
            return false;
        }

        private List<PbsEditorialLocation> definitionAt(final int offset) {
            return definitionAt(offset, false);
        }

        private List<PbsEditorialLocation> definitionAt(
                final int offset, boolean includeAmbiguousCandidates) {
            final Integer tokenIndex = identifierTokenIndexAt(offset);
            if (tokenIndex == null) {
                return List.of();
            }
            final var scopeState = scopeStateAt(offset);
            final var token = token(tokenIndex);
            if (model.sourceBindings != null) {
                var selectedCall = selectedCallAt(offset, scopeState, includeAmbiguousCandidates);
                if (selectedCall != null) return selectedCall;
            }
            var parameter = typeParameterAt(token.lexeme(), offset);
            if (parameter != null) return List.of(new PbsEditorialLocation(parameter.span()));
            final Integer previousTokenIndex = previousSignificantTokenIndex(tokenIndex);
            if (previousTokenIndex != null && token(previousTokenIndex).kind() == PbsTokenKind.FN) {
                long start = token(previousTokenIndex).start();
                for (var declaration : ast.topDecls()) {
                    if (declaration instanceof PbsAst.ImplementsDecl implementation
                            && implementation.span().contains(start)) {
                        for (var method : implementation.methods()) {
                            if (method.name().equals(token.lexeme())
                                    && method.span().getStart() == start) {
                                return locations(method.span());
                            }
                        }
                    }
                }
                for (var d : ast.topDecls())
                    if (d instanceof PbsAst.StructDecl owner && owner.span().contains(start)) {
                        for (var method : owner.methods())
                            if (method.name().equals(token.lexeme())
                                    && method.span().getFileId().equals(ast.span().getFileId())
                                    && method.span().getStart() == start)
                                return locations(method.span());
                    }
            }
            if (previousTokenIndex != null
                    && token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
                if (isBaseReceiver(previousTokenIndex, scopeState)) {
                    final var previous = scopeState.implementation().previousImplementation();
                    if (previous == null) return List.of();
                    return previous.methods().stream()
                            .filter(method -> method.name().equals(token.lexeme()))
                            .flatMap(method -> locations(method.span()).stream())
                            .toList();
                }
                final TypeView receiverType =
                        resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
                final Integer receiver = previousSignificantTokenIndex(previousTokenIndex);
                if (receiver != null
                        && token(receiver).kind() == PbsTokenKind.IDENTIFIER
                        && receiverExpressionBefore(previousTokenIndex)
                                instanceof PbsAst.IdentifierExpr) {
                    var targets =
                            resolveSymbolDefinition(
                                    token(receiver).lexeme(),
                                    receiver,
                                    scopeState,
                                    token(receiver).start());
                    var uniqueTargets = new LinkedHashMap<String, PbsEditorialLocation>();
                    for (var target : targets)
                        uniqueTargets.putIfAbsent(locationKey(target.span()), target);
                    if (uniqueTargets.size() == 1) {
                        var target = uniqueTargets.values().iterator().next();
                        var candidates = new ArrayList<PbsAst.TopDecl>();
                        ast.topDecls().forEach(candidates::add);
                        editorialSupplementalTopDecls.forEach(candidates::add);
                        var result = new LinkedHashMap<String, PbsEditorialLocation>();
                        for (var declaration : candidates) {
                            if (!(declaration instanceof PbsAst.EnumDecl enumeration)
                                    || !locationKey(enumeration.span())
                                            .equals(locationKey(target.span()))) continue;
                            for (var entry : enumeration.cases())
                                if (entry.name().equals(token.lexeme()))
                                    result.putIfAbsent(
                                            locationKey(entry.span()),
                                            new PbsEditorialLocation(entry.span()));
                        }
                        if (result.size() == 1) return List.copyOf(result.values());
                    }
                }
                if (!visibleMember(
                        receiverType,
                        token.lexeme(),
                        receiverExpressionBefore(previousTokenIndex) instanceof PbsAst.ThisExpr))
                    return List.of();
                return resolveMemberDefinition(receiverType, token.lexeme());
            }
            return resolveSymbolDefinition(token.lexeme(), tokenIndex, scopeState, offset);
        }

        private List<PbsEditorialLocation> selectedCallAt(
                int offset, ScopeState scopeState, boolean includeAmbiguousCandidates) {
            var calls = new ArrayList<PbsAst.Expression>();
            var tokenEnd = token(identifierTokenIndexAt(offset)).end();
            var expectedTypes = new ArrayList<TypeView>();
            var returned = new ArrayList<Span>();
            var containingStatements = new ArrayList<PbsAst.Statement>();
            new PbsAstRewriter() {
                @Override
                public PbsAst.Statement statement(PbsAst.Statement statement) {
                    if (statement.span().contains(offset)) containingStatements.add(statement);
                    if (statement instanceof PbsAst.ReturnStatement r && r.value() != null)
                        returned.add(r.value().span());
                    return super.statement(statement);
                }

                @Override
                public PbsAst.Expression expression(PbsAst.Expression e, PbsAst.TypeRef expected) {
                    check.run();
                    if (e instanceof PbsAst.CallExpr call
                                    && call.callee().span().getEnd() == tokenEnd
                            || e instanceof PbsAst.ApplyExpr apply
                                    && apply.callee().span().getEnd() == tokenEnd) {
                        calls.add(e);
                        expectedTypes.add(expected == null ? null : model.typeFrom(expected));
                    }
                    return super.expression(e, expected);
                }
            }.file(semanticAst);
            if (calls.isEmpty()) return null;
            var call = calls.getLast();
            var selected = new ArrayList<Span>();
            var expected = expectedTypes.getLast();
            if (expected == null
                    && returned.stream()
                            .anyMatch(span ->
                                    span.getStart() == call.span().getStart()
                                            && span.getEnd() == call.span().getEnd()))
                expected = scopeState.returnType();
            model.callableSelection =
                    (callee, declaration) -> {
                        if (callee.contains(offset) && callee.getEnd() == tokenEnd)
                            selected.add(declaration);
                    };
            if (includeAmbiguousCandidates)
                model.callableAmbiguity =
                        (callee, declarations) -> {
                            if (callee.contains(offset) && callee.getEnd() == tokenEnd)
                                selected.addAll(declarations);
                        };
            try {
                if (!containingStatements.isEmpty()) {
                    var assignmentAnalyzer =
                            new PbsFlowAssignmentAnalyzer(
                                    typeOps, expressionAnalyzer, this::analyzeNestedBlock);
                    var statementAnalyzer =
                            new PbsFlowStatementAnalyzer(
                                    typeOps,
                                    expressionAnalyzer,
                                    assignmentAnalyzer::analyzeAssignmentStatement,
                                    PbsFlowStatementAnalyzer.InlineHintCollector.noop());
                    var body =
                            new PbsFlowBodyContext(
                                    scopeState.scope().copy(),
                                    scopeState.returnType(),
                                    scopeState.resultErrorName(),
                                    scopeState.receiverType(),
                                    model,
                                    DiagnosticSink.empty());
                    statementAnalyzer.analyzeStatement(containingStatements.getLast(), body);
                } else {
                    analyzeExpressionType(
                            call,
                            scopeState.scope(),
                            expected,
                            scopeState.returnType(),
                            scopeState.resultErrorName(),
                            scopeState.receiverType());
                }
            } finally {
                model.callableSelection = null;
                model.callableAmbiguity = null;
            }
            var distinct = selected.stream().distinct().toList();
            return distinct.size() == 1 || includeAmbiguousCandidates && distinct.size() > 1
                    ? distinct.stream().flatMap(span -> locations(span).stream()).toList()
                    : List.of();
        }

        private PbsAst.TypeParameter typeParameterAt(String name, long offset) {
            for (var declaration : ast.topDecls())
                if (declaration.span().contains(offset)) {
                    for (var parameter : PbsGenericInstantiation.parameters(declaration))
                        if (parameter.name().equals(name)) {
                            if (parameter.span().contains(offset)) return parameter;
                            var found = new boolean[1];
                            PbsTypeTraversal.visit(
                                    declaration, t -> findTypeAt(t, name, offset, found));
                            if (found[0]) return parameter;
                        }
                }
            return null;
        }

        private void findTypeAt(PbsAst.TypeRef type, String name, long offset, boolean[] found) {
            if (type == null) return;
            if (type.kind() == PbsAst.TypeRefKind.SIMPLE
                    && type.name().equals(name)
                    && type.span().getStart() <= offset
                    && offset < type.span().getStart() + name.length()) found[0] = true;
            findTypeAt(type.inner(), name, offset, found);
            type.arguments().forEach(t -> findTypeAt(t, name, offset, found));
            type.fields().forEach(f -> findTypeAt(f.typeRef(), name, offset, found));
        }

        private Optional<PbsEditorialResolvedSymbol> genericHover(String name, long offset) {
            var parameter = typeParameterAt(name, offset);
            if (parameter != null)
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                name,
                                PbsEditorialSymbolKind.PARAMETER,
                                "type parameter " + name,
                                "generic declaration",
                                List.of(),
                                ""));
            boolean symbolicScope =
                    ast.topDecls().stream()
                            .anyMatch(d ->
                                    !PbsGenericInstantiation.parameters(d).isEmpty()
                                            && d.span().contains(offset));
            for (var resolution : genericResolutions.entrySet()) {
                if (symbolicScope) break;
                if (!resolution.getKey().contains(offset)
                        || resolution.getKey().getFileId() == null
                        || !resolution.getKey().getFileId().equals(ast.span().getFileId())
                        || offset >= resolution.getKey().getStart() + name.length()) continue;
                var declaration = concreteSymbols.get(resolution.getValue());
                if (declaration == null) continue;
                var origin = PbsContractTypes.applicationOrigin(declaration);
                return Optional.of(
                        new PbsEditorialResolvedSymbol(
                                origin.display(),
                                symbolKind(declaration),
                                symbolKind(declaration).name().toLowerCase(Locale.ROOT)
                                        + " "
                                        + origin.display(),
                                "generic application",
                                signaturesForTopDecl(declaration),
                                documentationFromTopDecl(declaration)));
            }
            var references = new ArrayList<PbsAst.TypeRef>();
            for (var declaration : ast.topDecls())
                PbsTypeTraversal.visit(declaration, references::add);
            var pending = new ArrayDeque<>(references);
            while (!pending.isEmpty()) {
                var reference = pending.removeFirst();
                if (reference.kind() == PbsAst.TypeRefKind.SIMPLE
                        && reference.name().equals(name)
                        && !reference.arguments().isEmpty()
                        && reference.span().getStart() <= offset
                        && offset < reference.span().getStart() + name.length()
                        && model.contractTypes.isContract(reference)) {
                    var instance = model.contractTypes.resolve(reference);
                    if (instance != null)
                        return Optional.of(
                                new PbsEditorialResolvedSymbol(
                                        instance.declaration().name(),
                                        PbsEditorialSymbolKind.CONTRACT,
                                        "contract " + instance.declaration().name(),
                                        "contract",
                                        signaturesForTopDecl(instance.declaration()),
                                        Model.documentationFromAttributes(
                                                instance.declaration().attributes())));
                }
                if (reference.inner() != null) pending.add(reference.inner());
                pending.addAll(reference.arguments().asList());
                reference.fields().forEach(f -> pending.add(f.typeRef()));
            }
            return Optional.empty();
        }

        private List<PbsEditorialLocation> usagesMatching(
                final Set<String> identityKeys, final boolean usagesOnly) {
            if (identityKeys == null || identityKeys.isEmpty()) {
                return List.of();
            }
            final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
            final LinkedHashMap<String, PbsEditorialLocation> usages = new LinkedHashMap<>();
            for (final PbsToken token : tokens) {
                if (token.kind() != PbsTokenKind.IDENTIFIER) {
                    continue;
                }
                if (!intersects(definitionAt(token.start()), identityKeys)
                        || usagesOnly && declarationAt(token.start()) != null) {
                    continue;
                }
                final Span usageSpan = new Span(fileId, token.start(), token.end());
                if (!hasPhysicalSpan(usageSpan)) {
                    continue;
                }
                usages.putIfAbsent(locationKey(usageSpan), new PbsEditorialLocation(usageSpan));
            }
            return List.copyOf(usages.values());
        }

        private boolean intersects(
                final List<PbsEditorialLocation> locations, final Set<String> identityKeys) {
            if (locations == null || locations.isEmpty()) {
                return false;
            }
            for (final PbsEditorialLocation location : locations) {
                if (location != null
                        && location.span() != null
                        && identityKeys.contains(locationKey(location.span()))) {
                    return true;
                }
            }
            return false;
        }

        private List<PbsEditorialLocation> resolveSymbolDefinition(
                final String symbolName,
                final int tokenIndex,
                final ScopeState scopeState,
                final int offset) {
            if (scopeState.parameterNames().contains(symbolName)) {
                return parameterLocations(symbolName, offset);
            }
            final Scope.LocalSymbol localSymbol = scopeState.scope().entries().get(symbolName);
            if (localSymbol != null) {
                return localLocations(symbolName, offset);
            }
            final Integer previousTokenIndex = previousSignificantTokenIndex(tokenIndex);
            if (model.sourceBindings != null) {
                var declarations =
                        model.sourceBindings.declarations().getOrDefault(symbolName, List.of());
                var locations = new ArrayList<PbsEditorialLocation>();
                for (var declaration : declarations) {
                    var symbol = new TopDeclSymbol(symbolName, declaration, "");
                    locations.addAll(
                            previousTokenIndex != null
                                            && token(previousTokenIndex).kind() == PbsTokenKind.NEW
                                    ? constructorLocations(symbol)
                                    : topDeclLocations(symbol));
                }
                return List.copyOf(locations);
            }
            if (previousTokenIndex != null
                    && token(previousTokenIndex).kind() == PbsTokenKind.NEW) {
                return constructorLocations(resolveTopDeclSymbol(symbolName));
            }
            final TopDeclSymbol importedSymbol = importedSymbols.get(symbolName);
            if (importedSymbol != null) {
                return topDeclLocations(importedSymbol);
            }
            final TopDeclSymbol supplementalSymbol = supplementalSymbols.get(symbolName);
            if (supplementalSymbol != null) {
                return topDeclLocations(supplementalSymbol);
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(symbolName);
            if (topLevelSymbol != null) {
                return topDeclLocations(topLevelSymbol);
            }
            return List.of();
        }

        private List<PbsEditorialLocation> resolveMemberDefinition(
                final TypeView receiverType, final String memberName) {
            if (receiverType == null) {
                return List.of();
            }
            if (receiverType.kind() == Kind.STRUCT) {
                final Span fieldSpan = structFieldSpan(receiverType.name(), memberName);
                if (fieldSpan != null) {
                    return locations(fieldSpan);
                }
                final StructInfo structInfo = model.structInfo(receiverType);
                if (structInfo == null) {
                    return List.of();
                }
                return callableLocations(structInfo.methods().get(memberName));
            }
            if (receiverType.kind() == Kind.SERVICE || receiverType.kind() == Kind.CONTRACT) {
                var constant = model.serviceConstants.get(receiverType.name() + "." + memberName);
                if (constant != null) return locations(constant.span());
                final Map<String, List<CallableSymbol>> methods =
                        receiverType.kind() == Kind.SERVICE
                                ? Optional.ofNullable(model.services.get(receiverType.name()))
                                        .map(ServiceInfo::methods)
                                        .orElse(Map.of())
                                : Optional.ofNullable(model.contractInfo(receiverType))
                                        .map(ContractInfo::methods)
                                        .orElse(Map.of());
                return callableLocations(methods.get(memberName));
            }
            return List.of();
        }

        private List<PbsEditorialLocation> parameterLocations(
                final String symbolName, final int offset) {
            final CallableFrame callableFrame = callableFrameAt(offset);
            if (callableFrame == null) {
                return List.of();
            }
            for (final var parameter : callableFrame.parameters()) {
                if (symbolName.equals(parameter.name())) {
                    return locations(
                            bindingSpan(
                                    callableFrame.body(), symbolName, offset, parameter.span()));
                }
            }
            return List.of();
        }

        private List<PbsEditorialLocation> localLocations(
                final String symbolName, final int offset) {
            final CallableFrame callableFrame = callableFrameAt(offset);
            if (callableFrame == null) {
                return List.of();
            }
            Span seed = null;
            for (var parameter : callableFrame.parameters())
                if (parameter.name().equals(symbolName)) seed = parameter.span();
            return locations(bindingSpan(callableFrame.body(), symbolName, offset, seed));
        }

        private Span bindingSpan(
                final PbsAst.Block block,
                final String symbolName,
                final int offset,
                final Span current) {
            Span found = current;
            for (final var statement : block.statements()) {
                if (statement.span().getStart() >= offset) {
                    break;
                }
                if (statement instanceof PbsAst.LetStatement letStatement
                        && symbolName.equals(letStatement.name())
                        && (letStatement.initializer() == null
                                || !letStatement.initializer().span().contains(offset))) {
                    found =
                            letStatement.nameSpan() == null
                                    ? letStatement.span()
                                    : letStatement.nameSpan();
                }
                if (statement.span().contains(offset)) {
                    var lambda = PbsLambdaTraversal.enclosing(statement, offset);
                    if (lambda != null) {
                        for (var parameter : lambda.parameters())
                            if (parameter.name().equals(symbolName)
                                    && (parameter.span().contains(offset)
                                            || lambda.body().span().contains(offset)))
                                return bindingSpan(
                                        lambda.body(), symbolName, offset, parameter.span());
                        if (lambda.body().span().contains(offset)) {
                            boolean captured =
                                    lambda.captures().stream()
                                            .anyMatch(c -> c.name().equals(symbolName));
                            return bindingSpan(
                                    lambda.body(), symbolName, offset, captured ? found : null);
                        }
                    }
                    if (statement instanceof PbsAst.IfStatement ifStatement) {
                        if (symbolName.equals(ifStatement.bindingName())
                                && ifStatement.bindingSpan() != null
                                && ifStatement.bindingSpan().contains(offset))
                            return ifStatement.bindingSpan();
                        if (ifStatement.thenBlock().span().contains(offset)) {
                            return bindingSpan(
                                    ifStatement.thenBlock(),
                                    symbolName,
                                    offset,
                                    symbolName.equals(ifStatement.bindingName())
                                            ? ifStatement.bindingSpan()
                                            : found);
                        }
                        if (ifStatement.elseBlock() != null
                                && ifStatement.elseBlock().span().contains(offset)) {
                            return bindingSpan(ifStatement.elseBlock(), symbolName, offset, found);
                        }
                        if (ifStatement.elseIf() != null
                                && ifStatement.elseIf().span().contains(offset)) {
                            final var nestedBlock =
                                    new PbsAst.Block(
                                            ReadOnlyList.wrap(List.of(ifStatement.elseIf())),
                                            null,
                                            ifStatement.elseIf().span());
                            return bindingSpan(nestedBlock, symbolName, offset, found);
                        }
                    } else if (statement instanceof PbsAst.ForStatement forStatement) {
                        Span loopFound = found;
                        if (symbolName.equals(forStatement.iteratorName())) {
                            loopFound = forStatement.span();
                            final Integer index = identifierTokenIndexAt(offset);
                            if (index != null && loopNameFollows(index, loopFound))
                                return loopFound;
                        }
                        if (forStatement.body().span().contains(offset)) {
                            return bindingSpan(forStatement.body(), symbolName, offset, loopFound);
                        }
                    } else if (statement instanceof PbsAst.WhileStatement whileStatement
                            && whileStatement.body().span().contains(offset)) {
                        return bindingSpan(whileStatement.body(), symbolName, offset, found);
                    }
                    return found;
                }
            }
            return found;
        }

        private List<PbsEditorialLocation> constructorLocations(final TopDeclSymbol topDeclSymbol) {
            if (topDeclSymbol == null) {
                return List.of();
            }
            if (topDeclSymbol.decl() instanceof PbsAst.StructDecl structDecl) {
                if (structDecl.ctors().isEmpty()) {
                    return locations(structDecl.span());
                }
                final ArrayList<Span> ctorSpans = new ArrayList<>();
                for (final var ctor : structDecl.ctors()) {
                    ctorSpans.add(ctor.span());
                }
                return locations(ctorSpans.toArray(Span[]::new));
            }
            return topDeclLocations(topDeclSymbol);
        }

        private List<PbsEditorialLocation> topDeclLocations(final TopDeclSymbol topDeclSymbol) {
            if (topDeclSymbol == null) {
                return List.of();
            }
            return locations(topDeclSymbol.decl().span());
        }

        private List<PbsEditorialLocation> callableLocations(final List<CallableSymbol> callables) {
            if (callables == null || callables.isEmpty()) {
                return List.of();
            }
            final ArrayList<Span> spans = new ArrayList<>();
            for (final var callable : callables) {
                spans.add(callable.span());
            }
            return locations(spans.toArray(Span[]::new));
        }

        private Span structFieldSpan(final String typeName, final String fieldName) {
            final TopDeclSymbol typeSymbol = resolveTopDeclSymbol(typeName);
            if (typeSymbol == null) {
                return null;
            }
            if (typeSymbol.decl() instanceof PbsAst.StructDecl structDecl) {
                for (final var field : structDecl.fields()) {
                    if (fieldName.equals(field.name())) {
                        return field.span();
                    }
                }
            }
            if (typeSymbol.decl() instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                for (final var field : builtinTypeDecl.fields()) {
                    if (fieldName.equals(field.name())) {
                        return field.span();
                    }
                }
            }
            return null;
        }

        private List<PbsEditorialLocation> locations(final Span... spans) {
            final ArrayList<PbsEditorialLocation> locations = new ArrayList<>();
            if (spans == null) {
                return List.of();
            }
            for (final Span span : spans) {
                if (hasPhysicalSpan(span)) {
                    locations.add(new PbsEditorialLocation(span));
                }
            }
            return List.copyOf(locations);
        }

        private boolean hasPhysicalSpan(final Span span) {
            return span != null
                    && !span.isNone()
                    && span.getFileId() != null
                    && !span.getFileId().isNone();
        }

        private List<PbsEditorialSignature> resolveCallableSignatures(
                final String callableName, final ScopeState scopeState) {
            var applied = concreteSymbols.get(callableName);
            if (applied != null) return signaturesForTopDecl(applied);
            final TopDeclSymbol importedSymbol = importedSymbols.get(callableName);
            if (importedSymbol != null) {
                return signaturesForTopDecl(importedSymbol.decl());
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(callableName);
            if (topLevelSymbol != null) {
                return signaturesForTopDecl(topLevelSymbol.decl());
            }
            final TopDeclSymbol supplementalSymbol = supplementalSymbols.get(callableName);
            if (supplementalSymbol != null) {
                return signaturesForTopDecl(supplementalSymbol.decl());
            }
            return signaturesFromCallables(
                    model.topLevelCallables.getOrDefault(callableName, List.of()));
        }

        private List<PbsEditorialSignature> resolveMemberSignatures(
                final TypeView receiverType, final String memberName) {
            if (!visibleMember(receiverType, memberName, false)) return List.of();
            return resolveMemberHover(receiverType, memberName)
                    .map(PbsEditorialResolvedSymbol::signatures)
                    .orElse(List.of());
        }

        private List<PbsEditorialSignature> resolveConstructorSignatures(final String typeName) {
            var declaration = constructorDeclaration(typeName);
            return declaration == null ? List.of() : constructorSignaturesForTopDecl(declaration);
        }

        private List<PbsEditorialSignature> resolveNamedConstructorSignatures(
                final String typeName, final String ctorName) {
            var declaration = constructorDeclaration(typeName);
            if (!(declaration instanceof PbsAst.StructDecl struct)
                    || !PbsStdlibConstruction.allowed(
                            declaration, ast, editorialSupplementalTopDecls)) return List.of();
            var display =
                    struct.applicationOrigin() == null
                            ? struct.name()
                            : struct.applicationOrigin().display();
            return struct.ctors().stream()
                    .filter(ctor -> ctor.name().equals(ctorName))
                    .map(ctor -> signatureFromCtor(display + "." + ctorName, ctor))
                    .toList();
        }

        private PbsAst.TopDecl constructorDeclaration(final String typeName) {
            var applied = concreteSymbols.get(typeName);
            if (applied != null) return applied;
            final TopDeclSymbol importedSymbol = importedSymbols.get(typeName);
            if (importedSymbol != null) {
                return importedSymbol.decl();
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(typeName);
            if (topLevelSymbol != null) {
                return topLevelSymbol.decl();
            }
            final TopDeclSymbol supplementalSymbol = supplementalSymbols.get(typeName);
            if (supplementalSymbol != null) {
                return supplementalSymbol.decl();
            }
            return null;
        }

        private PbsEditorialResolvedSymbol symbolFromTopDecl(
                final TopDeclSymbol topDeclSymbol, final List<PbsEditorialSignature> signatures) {
            final PbsEditorialSymbolKind kind = symbolKind(topDeclSymbol.decl());
            final String detail =
                    PbsMixins.isMixin(topDeclSymbol.decl())
                            ? "mixin " + topDeclSymbol.localName()
                            : signatures.isEmpty()
                                    ? kind.name().toLowerCase(Locale.ROOT).replace('_', ' ')
                                    : signatures.getFirst().label();
            return new PbsEditorialResolvedSymbol(
                    topDeclSymbol.localName(),
                    kind,
                    detail,
                    topDeclSymbol.origin(),
                    signatures,
                    documentationFromTopDecl(topDeclSymbol.decl()),
                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                            attributesOf(topDeclSymbol.decl())),
                    topDeclSymbol.decl().span());
        }

        private PbsEditorialResolvedSymbol constructorSymbolFromTopDecl(
                final TopDeclSymbol topDeclSymbol, final List<PbsEditorialSignature> signatures) {
            final String detail =
                    signatures.isEmpty() ? "constructor" : signatures.getFirst().label();
            return new PbsEditorialResolvedSymbol(
                    topDeclSymbol.localName(),
                    PbsEditorialSymbolKind.CONSTRUCTOR,
                    detail,
                    topDeclSymbol.origin(),
                    signatures,
                    documentationFromTopDecl(topDeclSymbol.decl()),
                    PbsDocumentationTextBlockNormalizer.codeFromAttributes(
                            attributesOf(topDeclSymbol.decl())),
                    topDeclSymbol.decl().span());
        }

        private String documentationFromCallables(final List<CallableSymbol> callables) {
            for (final var callable : callables) {
                if (!callable.documentation().isBlank()) {
                    return callable.documentation();
                }
            }
            return "";
        }

        private String documentationFromTopDecl(final PbsAst.TopDecl topDecl) {
            return documentationFromAttributes(attributesOf(topDecl));
        }

        private ReadOnlyList<PbsAst.Attribute> attributesOf(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                return functionDecl.attributes();
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                return structDecl.attributes();
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                return builtinTypeDecl.attributes();
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                return serviceDecl.attributes();
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                return hostDecl.attributes();
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                return contractDecl.attributes();
            }

            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                return enumDecl.attributes();
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                return errorDecl.attributes();
            }
            if (topDecl instanceof PbsAst.ConstDecl constDecl) {
                return constDecl.attributes();
            }
            return ReadOnlyList.empty();
        }

        private String documentationFromAttributes(
                final ReadOnlyList<PbsAst.Attribute> attributes) {
            return PbsDocumentationTextBlockNormalizer.fromAttributes(attributes);
        }

        private PbsEditorialCompletionCandidate completionFromTopDecl(
                final TopDeclSymbol topDeclSymbol) {
            final List<PbsEditorialSignature> signatures =
                    signaturesForTopDecl(topDeclSymbol.decl());
            final String detail =
                    signatures.isEmpty()
                            ? symbolKind(topDeclSymbol.decl())
                                    .name()
                                    .toLowerCase(Locale.ROOT)
                                    .replace('_', ' ')
                            : signatures.getFirst().label();
            return new PbsEditorialCompletionCandidate(
                    topDeclSymbol.localName(),
                    symbolKind(topDeclSymbol.decl()),
                    detail,
                    topDeclSymbol.origin(),
                    documentationFromTopDecl(topDeclSymbol.decl()),
                    signatures.isEmpty()
                            ? null
                            : signatures.stream()
                                    .anyMatch(signature -> !signature.parameterLabels().isEmpty()));
        }

        private List<PbsEditorialSignature> signaturesForTopDecl(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                var name =
                        functionDecl.applicationOrigin() == null
                                ? functionDecl.name()
                                : functionDecl.applicationOrigin().display();
                return List.of(
                        signatureFromFunction(
                                name,
                                functionDecl.parameters(),
                                functionDecl.returnKind(),
                                functionDecl.returnType(),
                                functionDecl.resultErrorType()));
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl)
                return structDecl.methods().stream()
                        .filter(method ->
                                PbsSdkCollections.attribute(method.attributes(), "SdkPrivate")
                                        == null)
                        .map(method ->
                                signatureFromFunction(
                                        method.name(),
                                        method.parameters(),
                                        method.returnKind(),
                                        method.returnType(),
                                        method.resultErrorType()))
                        .toList();

            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                return serviceDecl.methods().stream()
                        .map(method ->
                                signatureFromFunction(
                                        method.name(),
                                        method.parameters(),
                                        method.returnKind(),
                                        method.returnType(),
                                        method.resultErrorType()))
                        .toList();
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                return hostDecl.signatures().stream()
                        .map(signature ->
                                signatureFromFunction(
                                        signature.name(),
                                        signature.parameters(),
                                        signature.returnKind(),
                                        signature.returnType(),
                                        signature.resultErrorType()))
                        .toList();
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                return contractDecl.signatures().stream()
                        .map(signature ->
                                signatureFromFunction(
                                        signature.name(),
                                        signature.parameters(),
                                        signature.returnKind(),
                                        signature.returnType(),
                                        signature.resultErrorType()))
                        .toList();
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                return builtinTypeDecl.signatures().stream()
                        .map(signature ->
                                signatureFromFunction(
                                        signature.name(),
                                        signature.parameters(),
                                        signature.returnKind(),
                                        signature.returnType(),
                                        signature.resultErrorType()))
                        .toList();
            }
            return List.of();
        }

        private List<PbsEditorialSignature> constructorSignaturesForTopDecl(
                final PbsAst.TopDecl topDecl) {
            if (PbsMixins.isMixin(topDecl)) return List.of();
            if (!PbsStdlibConstruction.allowed(topDecl, ast, editorialSupplementalTopDecls))
                return List.of();
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                var display =
                        structDecl.applicationOrigin() == null
                                ? structDecl.name()
                                : structDecl.applicationOrigin().display();
                if (!structDecl.ctors().isEmpty()
                        && structDecl.attributes().stream()
                                .anyMatch(PbsAst.Attribute::trustedSdkOrigin)) {
                    return structDecl.ctors().stream()
                            .map(ctor -> signatureFromCtor(display, ctor))
                            .toList();
                }
                var fields =
                        structDecl.fields().stream()
                                .map(field ->
                                        field.name()
                                                + ": "
                                                + formatTypeRef(
                                                        aliasExpandedTypeRef(field.typeRef())))
                                .toList();
                var signatures = new ArrayList<PbsEditorialSignature>();
                if (!fields.isEmpty()
                        && PbsFieldDefaults.canConstructWithoutArguments(structDecl)) {
                    signatures.add(
                            new PbsEditorialSignature(display, display + "()", List.of(), "unit"));
                }
                signatures.add(
                        new PbsEditorialSignature(
                                display,
                                display + "(" + String.join(", ", fields) + ")",
                                fields,
                                "unit"));
                return List.copyOf(signatures);
            }
            return List.of();
        }

        private List<PbsEditorialSignature> signaturesFromCallables(
                final List<CallableSymbol> callables) {
            if (callables == null || callables.isEmpty()) {
                return List.of();
            }
            final ArrayList<PbsEditorialSignature> signatures = new ArrayList<>(callables.size());
            for (final var callable : callables) {
                final ArrayList<String> parameterLabels =
                        new ArrayList<>(callable.parameters().size());
                for (final var parameter : callable.parameters()) {
                    if (parameter.name() == null || parameter.name().isBlank()) {
                        parameterLabels.add(formatType(parameter.type()));
                    } else {
                        parameterLabels.add(parameter.name() + ": " + formatType(parameter.type()));
                    }
                }
                final String label =
                        callable.name()
                                + "("
                                + String.join(", ", parameterLabels)
                                + ") -> "
                                + formatType(callable.outputType());
                signatures.add(
                        new PbsEditorialSignature(
                                callable.name(),
                                label,
                                parameterLabels,
                                formatType(callable.outputType())));
            }
            return List.copyOf(signatures);
        }

        private PbsEditorialSignature signatureFromFunction(
                final String callableName,
                final ReadOnlyList<PbsAst.Parameter> parameters,
                final PbsAst.ReturnKind returnKind,
                final PbsAst.TypeRef returnType,
                final PbsAst.TypeRef resultErrorType) {
            final ArrayList<String> parameterLabels = new ArrayList<>(parameters.size());
            for (final var parameter : parameters) {
                parameterLabels.add(
                        parameter.name()
                                + ": "
                                + formatTypeRef(aliasExpandedTypeRef(parameter.typeRef())));
            }
            final String returnLabel =
                    formatReturnType(
                            returnKind,
                            aliasExpandedTypeRef(returnType),
                            aliasExpandedTypeRef(resultErrorType));
            return new PbsEditorialSignature(
                    callableName,
                    callableName + "(" + String.join(", ", parameterLabels) + ") -> " + returnLabel,
                    parameterLabels,
                    returnLabel);
        }

        private PbsEditorialSignature signatureFromCtor(
                final String ownerTypeName, final PbsAst.CtorDecl ctorDecl) {
            final ArrayList<String> parameterLabels = new ArrayList<>(ctorDecl.parameters().size());
            for (final var parameter : ctorDecl.parameters()) {
                parameterLabels.add(
                        parameter.name()
                                + ": "
                                + formatTypeRef(aliasExpandedTypeRef(parameter.typeRef())));
            }
            return new PbsEditorialSignature(
                    ownerTypeName,
                    ownerTypeName + "(" + String.join(", ", parameterLabels) + ")",
                    parameterLabels,
                    "unit");
        }

        private String formatCallableDetails(final List<CallableSymbol> callables) {
            if (callables == null || callables.isEmpty()) {
                return "";
            }
            return signaturesFromCallables(callables).getFirst().label();
        }

        private String formatType(final TypeView type) {
            final String formatted = typeFormatter.format(type);
            return formatted == null ? "unknown" : formatted;
        }

        private String formatTypeRef(final PbsAst.TypeRef typeRef) {
            return typeFormatter.format(typeRef);
        }

        private String formatReturnType(
                final PbsAst.ReturnKind returnKind,
                final PbsAst.TypeRef returnType,
                final PbsAst.TypeRef resultErrorType) {
            return typeFormatter.formatReturn(returnKind, returnType, resultErrorType);
        }

        private TypeView resolveReceiverTypeBeforeDot(
                final int dotTokenIndex, final ScopeState scopeState) {
            final PbsAst.Expression receiver = receiverExpressionBefore(dotTokenIndex);
            if (receiver != null) {
                return analyzeExpressionType(
                        receiver,
                        scopeState.scope(),
                        null,
                        scopeState.returnType(),
                        scopeState.resultErrorName(),
                        scopeState.receiverType());
            }
            final List<String> segments = resolveChainSegmentsEndingAt(dotTokenIndex - 1);
            if (segments.isEmpty()) {
                return TypeView.unknown();
            }
            TypeView current = resolveBaseChainType(segments.getFirst(), scopeState);
            for (int index = 1; index < segments.size(); index += 1) {
                current = resolveChainMemberType(current, segments.get(index));
            }
            return current;
        }

        private PbsAst.Expression receiverExpressionBefore(final int dotTokenIndex) {
            var receivers = new ArrayList<PbsAst.Expression>();
            var before = previousSignificantTokenIndex(dotTokenIndex);
            if (before != null) {
                var endingAt = token(before).end();
                var visitor =
                        new PbsAstRewriter() {
                            @Override
                            public PbsAst.Expression expression(
                                    PbsAst.Expression e, PbsAst.TypeRef expected) {
                                check.run();
                                if (e instanceof PbsAst.MemberExpr m
                                        && m.receiver().span().getEnd() == endingAt)
                                    receivers.add(m.receiver());
                                return super.expression(e, expected);
                            }
                        };
                visitor.file(semanticAst);
                if (!receivers.isEmpty()) return receivers.getFirst();
            }
            // Locate only the fragment boundary here; grammar and overload selection
            // remain in the existing PBS parser and flow expression analyzer.
            int start = dotTokenIndex;
            int depth = 0;
            for (int index = dotTokenIndex - 1; index >= 0; index--) {
                final var kind = token(index).kind();
                if (kind == PbsTokenKind.COMMENT) {
                    start = index;
                    continue;
                }
                if (kind == PbsTokenKind.RIGHT_PAREN) {
                    depth++;
                } else if (kind == PbsTokenKind.LEFT_PAREN) {
                    if (depth == 0) break;
                    depth--;
                } else if (depth == 0
                        && kind != PbsTokenKind.IDENTIFIER
                        && kind != PbsTokenKind.DOT
                        && kind != PbsTokenKind.THIS
                        && kind != PbsTokenKind.NEW) {
                    break;
                }
                start = index;
            }
            if (start == dotTokenIndex || depth != 0) return null;
            final var fragment = new ArrayList<PbsToken>();
            for (int index = start; index < dotTokenIndex; index++) fragment.add(token(index));
            final int end = token(dotTokenIndex).start();
            fragment.add(new PbsToken(PbsTokenKind.EOF, "", end, end));
            return PbsParser.parseExpression(
                    ReadOnlyList.wrap(fragment), ast.span().getFileId(), DiagnosticSink.empty());
        }

        private TypeView resolveBaseChainType(final String baseName, final ScopeState scopeState) {
            if ("this".equals(baseName)) {
                return scopeState.receiverType() == null
                        ? TypeView.unknown()
                        : scopeState.receiverType();
            }
            final TypeView localType = scopeState.scope().resolve(baseName);
            if (localType != null) {
                return localType;
            }
            final TopDeclSymbol importedSymbol = importedSymbols.get(baseName);
            if (importedSymbol != null) {
                return typeForTopDecl(importedSymbol.decl());
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(baseName);
            if (topLevelSymbol != null) {
                return typeForTopDecl(topLevelSymbol.decl());
            }
            final TopDeclSymbol supplementalSymbol = supplementalSymbols.get(baseName);
            if (supplementalSymbol != null) {
                return typeForTopDecl(supplementalSymbol.decl());
            }
            if ("assets".equals(baseName)) {
                return TypeView.assetNamespace("assets");
            }
            return TypeView.unknown();
        }

        private TypeView resolveChainMemberType(
                final TypeView receiverType, final String memberName) {
            if (receiverType.kind() == Kind.STRUCT) {
                final StructInfo structInfo = model.structInfo(receiverType);
                if (structInfo == null) {
                    return TypeView.unknown();
                }
                final StructFieldInfo field = structInfo.fields().get(memberName);
                return field == null ? TypeView.unknown() : field.type();
            }
            if (receiverType.kind() == Kind.ASSET_NAMESPACE) {
                final String candidate = receiverType.name() + "." + memberName;
                if (model.integerAssetMembers.contains(candidate)) return TypeView.intType();
                if (model.resolveAssetId(candidate) != null) {
                    return TypeView.addressable(candidate);
                }
                if (model.isAssetNamespace(candidate)) {
                    return TypeView.assetNamespace(candidate);
                }
            }
            return TypeView.unknown();
        }

        private TypeView typeForTopDecl(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                return TypeView.struct(structDecl.name());
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                return TypeView.struct(builtinTypeDecl.name());
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                return TypeView.service(serviceDecl.name());
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                return TypeView.service(hostDecl.name());
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                return TypeView.contract(contractDecl.name());
            }
            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                return TypeView.enumType(enumDecl.name());
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                return TypeView.error(errorDecl.name());
            }

            return TypeView.unknown();
        }

        private CallSite callSiteAt(final int offset) {
            int depth = 0;
            int activeParameter = 0;
            for (int index = significantTokenCount() - 1; index >= 0; index -= 1) {
                final PbsToken token = significantToken(index);
                if (token.start() >= offset) {
                    continue;
                }
                if (token.kind() == PbsTokenKind.RIGHT_PAREN) {
                    depth += 1;
                    continue;
                }
                if (token.kind() == PbsTokenKind.LEFT_PAREN) {
                    if (depth == 0) {
                        final Integer calleeIndex =
                                previousSignificantTokenIndex(tokenIndex(token));
                        if (calleeIndex == null) {
                            return null;
                        }
                        final PbsToken calleeToken = token(calleeIndex);
                        if (calleeToken.kind() == PbsTokenKind.GREATER
                                || calleeToken.kind() == PbsTokenKind.GREATER_EQUAL) {
                            for (var resolution : genericResolutions.entrySet())
                                if (resolution.getKey().getEnd() == calleeToken.end()) {
                                    var declaration = concreteSymbols.get(resolution.getValue());
                                    if (declaration != null)
                                        return new CallSite(
                                                declaration instanceof PbsAst.StructDecl
                                                        ? CallSiteKind.CONSTRUCTOR
                                                        : CallSiteKind.FUNCTION,
                                                resolution.getValue(),
                                                activeParameter,
                                                -1);
                                }
                        }
                        if (calleeToken.kind() != PbsTokenKind.IDENTIFIER) {
                            return null;
                        }
                        final Integer maybeDotIndex = previousSignificantTokenIndex(calleeIndex);
                        if (maybeDotIndex != null
                                && token(maybeDotIndex).kind() == PbsTokenKind.DOT) {
                            var ownerIndex = previousSignificantTokenIndex(maybeDotIndex);
                            if (ownerIndex != null)
                                for (var resolution : genericResolutions.entrySet())
                                    if (resolution.getKey().getEnd() == token(ownerIndex).end()
                                            && concreteSymbols.get(resolution.getValue())
                                                    instanceof PbsAst.StructDecl)
                                        return new CallSite(
                                                CallSiteKind.NAMED_CONSTRUCTOR,
                                                resolution.getValue(),
                                                activeParameter,
                                                maybeDotIndex,
                                                calleeToken.lexeme());
                            if (ownerIndex != null) {
                                var beforeOwner = previousSignificantTokenIndex(ownerIndex);
                                if (beforeOwner != null
                                        && token(beforeOwner).kind() == PbsTokenKind.NEW)
                                    return new CallSite(
                                            CallSiteKind.NAMED_CONSTRUCTOR,
                                            token(ownerIndex).lexeme(),
                                            activeParameter,
                                            maybeDotIndex,
                                            calleeToken.lexeme());
                            }
                            return new CallSite(
                                    CallSiteKind.MEMBER,
                                    calleeToken.lexeme(),
                                    activeParameter,
                                    maybeDotIndex);
                        }
                        if (maybeDotIndex != null
                                && token(maybeDotIndex).kind() == PbsTokenKind.NEW) {
                            // Contextual construction records the application on the whole
                            // NewExpr span rather than on an explicit angular type suffix.
                            for (var resolution : genericResolutions.entrySet())
                                if (resolution.getKey().getStart() == token(maybeDotIndex).start()
                                        && resolution.getKey().getEnd() >= calleeToken.end()
                                        && concreteSymbols.get(resolution.getValue())
                                                instanceof PbsAst.StructDecl)
                                    return new CallSite(
                                            CallSiteKind.CONSTRUCTOR,
                                            resolution.getValue(),
                                            activeParameter,
                                            -1);
                            return new CallSite(
                                    CallSiteKind.CONSTRUCTOR,
                                    calleeToken.lexeme(),
                                    activeParameter,
                                    -1);
                        }
                        return new CallSite(
                                CallSiteKind.FUNCTION, calleeToken.lexeme(), activeParameter, -1);
                    }
                    depth -= 1;
                    continue;
                }
                if (depth == 0 && token.kind() == PbsTokenKind.COMMA) {
                    activeParameter += 1;
                }
            }
            return null;
        }

        private Integer identifierTokenIndexAt(final int offset) {
            for (int index = 0; index < tokens.size(); index += 1) {
                final PbsToken token = tokens.get(index);
                if (token.kind() == PbsTokenKind.IDENTIFIER
                        && token.start() <= offset
                        && token.end() > offset) {
                    return index;
                }
            }
            return null;
        }

        private PbsToken completionWord(int offset) {
            for (var token : tokens) {
                if (token.start() > offset) break;
                if (token.end() >= offset
                        && (token.kind() == PbsTokenKind.IDENTIFIER
                                || PbsLexer.isKeyword(token.lexeme()))) {
                    return token;
                }
            }
            return null;
        }

        private boolean inCompletionLiteralOrComment(int offset) {
            for (var token : tokens) {
                if (token.start() > offset) break;
                if (token.start() < offset
                        && (token.kind() == PbsTokenKind.COMMENT && token.end() >= offset
                                || (token.kind() == PbsTokenKind.STRING_LITERAL
                                                || token.kind() == PbsTokenKind.DOC_TEXT_BLOCK
                                                || token.kind() == PbsTokenKind.INT_LITERAL
                                                || token.kind() == PbsTokenKind.FLOAT_LITERAL
                                                || token.kind() == PbsTokenKind.BOUNDED_LITERAL)
                                        && token.end() > offset)) {
                    return true;
                }
            }
            return unterminatedLiterals.stream()
                    .anyMatch(span -> span.getStart() < offset && offset <= span.getEnd());
        }

        private Integer previousSignificantTokenIndexAt(final int offset) {
            for (int index = tokens.size() - 1; index >= 0; index -= 1) {
                final PbsToken token = tokens.get(index);
                if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                    continue;
                }
                if (token.end() <= offset) {
                    return index;
                }
            }
            return null;
        }

        private Integer previousSignificantTokenIndex(final int index) {
            for (int cursor = index - 1; cursor >= 0; cursor -= 1) {
                final PbsToken token = tokens.get(cursor);
                if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                    continue;
                }
                return cursor;
            }
            return null;
        }

        private List<String> resolveChainSegmentsEndingAt(final int endTokenIndex) {
            final ArrayList<String> reversedSegments = new ArrayList<>();
            int cursor = endTokenIndex;
            boolean expectIdentifier = true;
            while (cursor >= 0) {
                final PbsToken token = tokens.get(cursor);
                if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                    cursor -= 1;
                    continue;
                }
                if (expectIdentifier) {
                    if (token.kind() == PbsTokenKind.IDENTIFIER) {
                        reversedSegments.add(token.lexeme());
                        expectIdentifier = false;
                        cursor -= 1;
                        continue;
                    }
                    if (token.kind() == PbsTokenKind.THIS) {
                        reversedSegments.add("this");
                    }
                    break;
                }
                if (token.kind() != PbsTokenKind.DOT) {
                    break;
                }
                expectIdentifier = true;
                cursor -= 1;
            }
            Collections.reverse(reversedSegments);
            return List.copyOf(reversedSegments);
        }

        private int tokenIndex(final PbsToken needle) {
            for (int index = 0; index < tokens.size(); index += 1) {
                if (tokens.get(index) == needle) {
                    return index;
                }
            }
            return -1;
        }

        private int significantTokenCount() {
            int count = 0;
            for (final var token : tokens) {
                if (token.kind() != PbsTokenKind.COMMENT && token.kind() != PbsTokenKind.EOF) {
                    count += 1;
                }
            }
            return count;
        }

        private PbsToken significantToken(final int significantIndex) {
            int cursor = 0;
            for (final var token : tokens) {
                if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                    continue;
                }
                if (cursor == significantIndex) {
                    return token;
                }
                cursor += 1;
            }
            throw new IndexOutOfBoundsException(
                    "No significant token at index " + significantIndex);
        }

        private List<PbsEditorialLocation> renameIdentityAt(int tokenIndex) {
            final var token = token(tokenIndex);
            final var declaration = declarationAt(token.start());
            if (declaration != null) {
                final var topLevel = resolveTopDeclSymbol(token.lexeme());
                if (topLevel != null
                        && topLevel.decl() instanceof PbsAst.FunctionDecl
                        && ast.topDecls().stream()
                                .anyMatch(candidate ->
                                        candidate instanceof PbsAst.FunctionDecl
                                                && locationKey(declaration)
                                                        .equals(locationKey(candidate.span())))) {
                    return topDeclLocations(topLevel);
                }
                return locations(declaration);
            }
            final var previous = previousSignificantTokenIndex(tokenIndex);
            if (previous != null && token(previous).kind() == PbsTokenKind.NEW) {
                final var type = resolveTopDeclSymbol(token.lexeme());
                if (type != null && type.decl() instanceof PbsAst.StructDecl)
                    return topDeclLocations(type);
            }
            return definitionAt(token.start());
        }

        private RenameCursor renameCursorAt(final int offset) {
            final Integer tokenIndex = identifierTokenIndexAt(offset);
            if (tokenIndex == null) {
                return RenameCursor.refused("not an identifier");
            }
            final PbsToken token = token(tokenIndex);
            final String lexeme = token.lexeme();
            if (isImportAliasLexeme(lexeme)) {
                return RenameCursor.refused("import alias");
            }
            List<PbsEditorialLocation> identity = renameIdentityAt(tokenIndex);
            if (identity.isEmpty()) {
                identity = localLocations(lexeme, offset);
            }
            if (identity.isEmpty()) {
                identity = parameterLocations(lexeme, offset);
            }
            if (isErrorCaseLabel(lexeme, offset, identity)) {
                return RenameCursor.refused("error case label");
            }
            if (identity.isEmpty()) {
                return RenameCursor.refused("not renameable");
            }
            if (isImplementationMethodIdentity(locationKeys(identity))) {
                return RenameCursor.refused(
                        "renaming this method requires renaming the contract across its implementations");
            }
            final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
            final Span placeholderSpan = new Span(fileId, token.start(), token.end());
            if (!hasPhysicalSpan(placeholderSpan)) {
                return RenameCursor.refused("not renameable");
            }
            return new RenameCursor(
                    lexeme, new PbsEditorialLocation(placeholderSpan), identity, null);
        }

        private List<PbsEditorialLocation> renameSitesMatching(
                final Set<String> identityKeys, final String originalName) {
            if (identityKeys == null
                    || identityKeys.isEmpty()
                    || originalName == null
                    || originalName.isBlank()) {
                return List.of();
            }
            final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
            final LinkedHashMap<String, PbsEditorialLocation> sites = new LinkedHashMap<>();
            for (int index = 0; index < tokens.size(); index++) {
                final var token = token(index);
                if (token.kind() != PbsTokenKind.IDENTIFIER
                        || !originalName.equals(token.lexeme())) {
                    continue;
                }
                if (isImportAliasLexeme(token.lexeme()) && declarationAt(token.start()) == null
                        || !intersects(renameIdentityAt(index), identityKeys)) {
                    continue;
                }
                final Span usageSpan = new Span(fileId, token.start(), token.end());
                if (!hasPhysicalSpan(usageSpan)) {
                    continue;
                }
                sites.putIfAbsent(locationKey(usageSpan), new PbsEditorialLocation(usageSpan));
            }
            return List.copyOf(sites.values());
        }

        private boolean isImportAliasLexeme(final String lexeme) {
            if (lexeme == null || lexeme.isBlank()) {
                return false;
            }
            for (final var importDecl : ast.imports()) {
                for (final var item : importDecl.items()) {
                    if (item.alias() == null || item.alias().isBlank()) {
                        continue;
                    }
                    if (lexeme.equals(item.alias()) && !item.alias().equals(item.name())) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean isErrorCaseLabel(
                final String lexeme, final int offset, final List<PbsEditorialLocation> identity) {
            if (lexeme == null || lexeme.isBlank()) {
                return false;
            }
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.ErrorDecl errorDecl)) {
                    continue;
                }
                if (lexeme.equals(errorDecl.name())
                        || !errorDecl.cases().asList().contains(lexeme)) {
                    continue;
                }
                if (errorDecl.span() != null && errorDecl.span().contains(offset)) {
                    return true;
                }
                final String errorKey = locationKey(errorDecl.span());
                for (final PbsEditorialLocation location : identity) {
                    if (location != null
                            && location.span() != null
                            && errorKey.equals(locationKey(location.span()))) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean collides(final String newName, final RenameCursor renameCursor) {
            if (newName == null || newName.equals(renameCursor.originalName())) {
                return false;
            }
            final int offset = (int) renameCursor.placeholder().span().getStart();
            if (isLocalOrParameterIdentity(renameCursor)) {
                return localBindingNames(offset).contains(newName)
                        || topLevelBindingNames().contains(newName);
            }
            if (isStructFieldIdentity(renameCursor)) {
                return structFieldNames(renameCursor).contains(newName);
            }
            if (isMethodIdentity(renameCursor)) {
                return methodNames(renameCursor).contains(newName);
            }
            if (isEnumCaseIdentity(renameCursor)) {
                return enumCaseNames(renameCursor).contains(newName);
            }
            final var scope = scopeStateAt(offset);
            return topLevelBindingNames().contains(newName)
                    || scope.parameterNames().contains(newName)
                    || scope.scope().entries().containsKey(newName)
                    || ast.topDecls().stream()
                            .filter(declaration -> declaration.span().contains(offset))
                            .flatMap(declaration ->
                                    PbsGenericInstantiation.parameters(declaration).stream())
                            .anyMatch(parameter -> parameter.name().equals(newName));
        }

        private boolean isLocalOrParameterIdentity(final RenameCursor renameCursor) {
            final Set<String> keys = locationKeys(renameCursor.identity());
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.FunctionDecl functionDecl)
                        || functionDecl.body() == null) {
                    continue;
                }
                for (final var parameter : functionDecl.parameters()) {
                    if (keys.contains(locationKey(parameter.span()))) {
                        return true;
                    }
                }
                if (containsLetNameSpan(functionDecl.body(), keys)) {
                    return true;
                }
            }
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.StructDecl structDecl)) {
                    continue;
                }
                for (final var method : structDecl.methods()) {
                    if (method.body() == null) {
                        continue;
                    }
                    for (final var parameter : method.parameters()) {
                        if (keys.contains(locationKey(parameter.span()))) {
                            return true;
                        }
                    }
                    if (containsLetNameSpan(method.body(), keys)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean containsLetNameSpan(final PbsAst.Block block, final Set<String> keys) {
            if (block == null) {
                return false;
            }
            for (final var statement : block.statements()) {
                if (statement instanceof PbsAst.LetStatement letStatement
                        && letStatement.nameSpan() != null
                        && keys.contains(locationKey(letStatement.nameSpan()))) {
                    return true;
                }
                if (statement instanceof PbsAst.IfStatement ifStatement) {
                    if (ifStatement.bindingSpan() != null
                            && keys.contains(locationKey(ifStatement.bindingSpan()))) return true;
                    if (containsLetNameSpan(ifStatement.thenBlock(), keys)
                            || containsLetNameSpan(ifStatement.elseBlock(), keys)) {
                        return true;
                    }
                } else if (statement instanceof PbsAst.ForStatement forStatement) {
                    if (containsLetNameSpan(forStatement.body(), keys)) {
                        return true;
                    }
                } else if (statement instanceof PbsAst.WhileStatement whileStatement
                        && containsLetNameSpan(whileStatement.body(), keys)) {
                    return true;
                }
            }
            return false;
        }

        private Set<String> localBindingNames(final int offset) {
            final LinkedHashSet<String> names = new LinkedHashSet<>();
            final CallableFrame frame = callableFrameAt(offset);
            if (frame == null) {
                return Set.of();
            }
            names.addAll(frame.parameterNames());
            collectLetNames(frame.body(), names);
            return names;
        }

        private void collectLetNames(final PbsAst.Block block, final Set<String> names) {
            if (block == null) {
                return;
            }
            for (final var statement : block.statements()) {
                if (statement instanceof PbsAst.LetStatement letStatement) {
                    names.add(letStatement.name());
                } else if (statement instanceof PbsAst.IfStatement ifStatement) {
                    if (ifStatement.bindingName() != null) names.add(ifStatement.bindingName());
                    collectLetNames(ifStatement.thenBlock(), names);
                    collectLetNames(ifStatement.elseBlock(), names);
                } else if (statement instanceof PbsAst.ForStatement forStatement) {
                    names.add(forStatement.iteratorName());
                    collectLetNames(forStatement.body(), names);
                } else if (statement instanceof PbsAst.WhileStatement whileStatement) {
                    collectLetNames(whileStatement.body(), names);
                }
            }
        }

        private boolean isStructFieldIdentity(final RenameCursor renameCursor) {
            return !structFieldNames(renameCursor).isEmpty()
                    && structFieldIdentityMatch(renameCursor);
        }

        private boolean structFieldIdentityMatch(final RenameCursor renameCursor) {
            final Set<String> keys = locationKeys(renameCursor.identity());
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.StructDecl structDecl)) {
                    continue;
                }
                for (final var field : structDecl.fields()) {
                    if (keys.contains(locationKey(field.span()))) {
                        return true;
                    }
                }
            }
            return false;
        }

        private Set<String> structFieldNames(final RenameCursor renameCursor) {
            final Set<String> keys = locationKeys(renameCursor.identity());
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.StructDecl structDecl)) {
                    continue;
                }
                for (final var field : structDecl.fields()) {
                    if (keys.contains(locationKey(field.span()))) {
                        final LinkedHashSet<String> names = new LinkedHashSet<>();
                        for (final var sibling : structDecl.fields()) {
                            names.add(sibling.name());
                        }
                        return names;
                    }
                }
            }
            return Set.of();
        }

        private boolean isMethodIdentity(final RenameCursor renameCursor) {
            return !methodNames(renameCursor).isEmpty();
        }

        private Set<String> methodNames(final RenameCursor renameCursor) {
            final Set<String> keys = locationKeys(renameCursor.identity());
            for (final var topDecl : ast.topDecls()) {
                if (topDecl instanceof PbsAst.StructDecl structDecl
                        && hasMethodIdentity(structDecl.methods(), keys)) {
                    final Set<String> names = new LinkedHashSet<>();
                    structDecl.methods().forEach(method -> names.add(method.name()));
                    return names;
                }
            }
            return Set.of();
        }

        private boolean isImplementationMethodIdentity(final Set<String> keys) {
            for (var declaration : ast.topDecls()) {
                if (declaration instanceof PbsAst.ImplementsDecl implementation) {
                    if (hasMethodIdentity(implementation.methods(), keys)) return true;
                    var previous = implementation.previousImplementation();
                    if (previous != null && hasMethodIdentity(previous.methods(), keys))
                        return true;
                }
            }
            return false;
        }

        private boolean hasMethodIdentity(
                final ReadOnlyList<PbsAst.FunctionDecl> methods, final Set<String> keys) {
            return methods.stream().anyMatch(method -> keys.contains(locationKey(method.span())));
        }

        private boolean isEnumCaseIdentity(final RenameCursor renameCursor) {
            return !enumCaseNames(renameCursor).isEmpty();
        }

        private Set<String> enumCaseNames(final RenameCursor renameCursor) {
            final Set<String> keys = locationKeys(renameCursor.identity());
            for (final var topDecl : ast.topDecls()) {
                if (!(topDecl instanceof PbsAst.EnumDecl enumDecl)) {
                    continue;
                }
                for (final var enumCase : enumDecl.cases()) {
                    if (keys.contains(locationKey(enumCase.span()))) {
                        final LinkedHashSet<String> names = new LinkedHashSet<>();
                        for (final var sibling : enumDecl.cases()) {
                            names.add(sibling.name());
                        }
                        return names;
                    }
                }
            }
            return Set.of();
        }

        private Set<String> topLevelBindingNames() {
            final LinkedHashSet<String> names = new LinkedHashSet<>();
            names.addAll(topLevelSymbols.keySet());
            names.addAll(supplementalSymbols.keySet());
            names.addAll(importedSymbols.keySet());
            return names;
        }

        private PbsToken token(final int index) {
            return tokens.get(index);
        }

        private PbsAst.TypeRef aliasExpandedTypeRef(final PbsAst.TypeRef typeRef) {
            if (typeRef == null) {
                return null;
            }
            return switch (typeRef.kind()) {
                case SIMPLE -> {
                    var base = aliasedTypeRefs.getOrDefault(typeRef.name(), typeRef);
                    var origin = model.contractTypes.declaration(typeRef);
                    if (origin != null && topDeclName(origin) != null) {
                        base = PbsAst.TypeRef.simple(topDeclName(origin), origin.span());
                    }
                    yield typeRef.arguments().isEmpty()
                            ? base
                            : PbsAst.TypeRef.applied(
                                    base.name(),
                                    ReadOnlyList.wrap(
                                            typeRef.arguments().stream()
                                                    .map(this::aliasExpandedTypeRef)
                                                    .toList()),
                                    base.span());
                }
                case FN ->
                        PbsAst.TypeRef.function(
                                ReadOnlyList.wrap(
                                        typeRef.fields().stream()
                                                .map(f ->
                                                        new PbsAst.NamedTypeField(
                                                                null,
                                                                aliasExpandedTypeRef(f.typeRef()),
                                                                f.span()))
                                                .toList()),
                                aliasExpandedTypeRef(typeRef.inner()),
                                typeRef.span());
                case ARRAY ->
                        PbsAst.TypeRef.array(aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
                case ROM_ARRAY ->
                        PbsAst.TypeRef.romArray(
                                aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
                case ROM_TABLE -> PbsAst.TypeRef.romTable(typeRef.span());
                case ROM_MAP ->
                        PbsAst.TypeRef.romMap(
                                aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
                case OPTIONAL ->
                        PbsAst.TypeRef.optional(
                                aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
                case GROUP ->
                        PbsAst.TypeRef.group(aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
                case NAMED_TUPLE -> {
                    final ArrayList<PbsAst.NamedTypeField> fields =
                            new ArrayList<>(typeRef.fields().size());
                    for (final var field : typeRef.fields()) {
                        fields.add(
                                new PbsAst.NamedTypeField(
                                        field.label(),
                                        aliasExpandedTypeRef(field.typeRef()),
                                        field.span()));
                    }
                    yield new PbsAst.TypeRef(
                            PbsAst.TypeRefKind.NAMED_TUPLE,
                            typeRef.name(),
                            ReadOnlyList.wrap(fields),
                            null,
                            typeRef.span());
                }
                case UNIT, SELF, ERROR -> typeRef;
            };
        }

        private PbsAst.TopDecl findSupplementalTopDecl(
                final String name, final List<PbsAst.TopDecl> supplementals) {
            PbsAst.TopDecl found = null;
            for (final var topDecl : supplementals) {
                if (name.equals(topDeclName(topDecl))) {
                    if (found != null && found != topDecl) return null;
                    found = topDecl;
                }
            }
            return found;
        }

        private String topDeclName(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.RomDecl romDecl) {
                return romDecl.name();
            }
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                return functionDecl.name();
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                return structDecl.name();
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                return builtinTypeDecl.name();
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                return serviceDecl.name();
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                return hostDecl.name();
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                return contractDecl.name();
            }

            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                return enumDecl.name();
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                return errorDecl.name();
            }
            if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                return globalDecl.name();
            }
            if (topDecl instanceof PbsAst.ConstDecl constDecl) {
                return constDecl.name();
            }
            return null;
        }

        private String formatModuleRef(final PbsAst.ModuleRef moduleRef) {
            if (moduleRef == null) {
                return "";
            }
            if (moduleRef.pathSegments().isEmpty()) {
                return "@%s:<root>".formatted(PbsSourceNames.project(moduleRef.project()));
            }
            return "@%s:%s"
                    .formatted(
                            PbsSourceNames.project(moduleRef.project()),
                            String.join("/", moduleRef.pathSegments().asList()));
        }

        private PbsAst.TopDecl cloneTopDeclWithName(
                final PbsAst.TopDecl topDecl, final String newName) {
            if (topDecl instanceof PbsAst.RomDecl rom) {
                return new PbsAst.RomDecl(
                        newName,
                        rom.fields(),
                        rom.attributes(),
                        rom.fieldAttributes(),
                        rom.fieldDefaults(),
                        rom.span());
            }
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                return new PbsAst.FunctionDecl(
                        newName,
                        functionDecl.typeParameters(),
                        functionDecl.parameters(),
                        functionDecl.returnKind(),
                        functionDecl.returnType(),
                        functionDecl.resultErrorType(),
                        functionDecl.attributes(),
                        functionDecl.lifecycleMarker(),
                        functionDecl.body(),
                        functionDecl.applicationOrigin(),
                        functionDecl.span());
            }
            if (topDecl instanceof PbsAst.StructDecl structDecl) {
                return new PbsAst.StructDecl(
                        newName,
                        structDecl.typeParameters(),
                        structDecl.fields(),
                        structDecl.methods(),
                        structDecl.ctors(),
                        structDecl.hasBody(),
                        structDecl.attributes(),
                        structDecl.applicationOrigin(),
                        structDecl.span());
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                return new PbsAst.BuiltinTypeDecl(
                        newName,
                        builtinTypeDecl.fields(),
                        builtinTypeDecl.signatures(),
                        builtinTypeDecl.attributes(),
                        builtinTypeDecl.span());
            }
            if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                return new PbsAst.ServiceDecl(
                        newName,
                        serviceDecl.methods(),
                        serviceDecl.constants(),
                        serviceDecl.attributes(),
                        serviceDecl.span());
            }
            if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                return new PbsAst.HostDecl(
                        newName, hostDecl.signatures(), hostDecl.attributes(), hostDecl.span());
            }
            if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                return new PbsAst.ContractDecl(
                        newName,
                        contractDecl.typeParameters(),
                        contractDecl.signatures(),
                        contractDecl.attributes(),
                        contractDecl.span());
            }

            if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                return new PbsAst.EnumDecl(
                        newName, enumDecl.cases(), enumDecl.attributes(), enumDecl.span());
            }
            if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                return new PbsAst.ErrorDecl(
                        newName, errorDecl.cases(), errorDecl.attributes(), errorDecl.span());
            }
            if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                return new PbsAst.GlobalDecl(
                        newName,
                        globalDecl.explicitType(),
                        globalDecl.initializer(),
                        globalDecl.span());
            }
            if (topDecl instanceof PbsAst.ConstDecl constDecl) {
                return new PbsAst.ConstDecl(
                        newName,
                        constDecl.explicitType(),
                        constDecl.initializer(),
                        constDecl.attributes(),
                        constDecl.span());
            }
            return topDecl;
        }

        private TopDeclSymbol resolveTopDeclSymbol(final String symbolName) {
            var concrete = concreteSymbols.get(symbolName);
            if (concrete != null)
                return new TopDeclSymbol(symbolName, concrete, "generic application");
            final TopDeclSymbol importedSymbol = importedSymbols.get(symbolName);
            if (importedSymbol != null) {
                return importedSymbol;
            }
            final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(symbolName);
            if (topLevelSymbol != null) {
                return topLevelSymbol;
            }
            return supplementalSymbols.get(symbolName);
        }

        private PbsEditorialSymbolKind symbolKind(final PbsAst.TopDecl topDecl) {
            if (topDecl instanceof PbsAst.RomDecl) {
                return PbsEditorialSymbolKind.STRUCT;
            }
            if (topDecl instanceof PbsAst.FunctionDecl) {
                return PbsEditorialSymbolKind.FUNCTION;
            }
            if (topDecl instanceof PbsAst.StructDecl) {
                return PbsEditorialSymbolKind.STRUCT;
            }
            if (topDecl instanceof PbsAst.BuiltinTypeDecl) {
                return PbsEditorialSymbolKind.BUILTIN_TYPE;
            }
            if (topDecl instanceof PbsAst.ServiceDecl) {
                return PbsEditorialSymbolKind.SERVICE;
            }
            if (topDecl instanceof PbsAst.HostDecl) {
                return PbsEditorialSymbolKind.HOST;
            }
            if (topDecl instanceof PbsAst.ContractDecl) {
                return PbsEditorialSymbolKind.CONTRACT;
            }

            if (topDecl instanceof PbsAst.EnumDecl) {
                return PbsEditorialSymbolKind.ENUM;
            }
            if (topDecl instanceof PbsAst.ErrorDecl) {
                return PbsEditorialSymbolKind.ERROR;
            }
            if (topDecl instanceof PbsAst.GlobalDecl) {
                return PbsEditorialSymbolKind.GLOBAL;
            }
            if (topDecl instanceof PbsAst.ConstDecl) {
                return PbsEditorialSymbolKind.CONST;
            }
            throw new IllegalArgumentException(
                    "Unsupported top declaration: " + topDecl.getClass().getSimpleName());
        }

        private String errorName(final PbsAst.TypeRef typeRef) {
            return typeRef == null ? null : typeRef.name();
        }
    }

    private record TopDeclSymbol(String localName, PbsAst.TopDecl decl, String origin) {}

    private record RenameCursor(
            String originalName,
            PbsEditorialLocation placeholder,
            List<PbsEditorialLocation> identity,
            String refusal) {

        private static RenameCursor refused(final String reason) {
            return new RenameCursor("", null, List.of(), reason);
        }
    }

    private record CallableFrame(
            ReadOnlyList<PbsAst.Parameter> parameters,
            PbsAst.Block body,
            TypeView receiverType,
            TypeView returnType,
            String resultErrorName,
            PbsAst.ImplementsDecl implementation) {
        private CallableFrame(
                ReadOnlyList<PbsAst.Parameter> parameters,
                PbsAst.Block body,
                TypeView receiverType,
                TypeView returnType,
                String resultErrorName) {
            this(parameters, body, receiverType, returnType, resultErrorName, null);
        }

        private Set<String> parameterNames() {
            final Set<String> names = new LinkedHashSet<>();
            for (final var parameter : parameters) {
                names.add(parameter.name());
            }
            return Set.copyOf(names);
        }
    }

    private record ScopeState(
            Scope scope,
            TypeView receiverType,
            TypeView returnType,
            String resultErrorName,
            Set<String> parameterNames,
            PbsAst.ImplementsDecl implementation) {}

    private enum CallSiteKind {
        FUNCTION,
        MEMBER,
        CONSTRUCTOR,
        NAMED_CONSTRUCTOR
    }

    private record CallSite(
            CallSiteKind kind,
            String name,
            int activeParameter,
            int memberDotTokenIndex,
            String constructorName) {
        private CallSite(
                CallSiteKind kind, String name, int activeParameter, int memberDotTokenIndex) {
            this(kind, name, activeParameter, memberDotTokenIndex, null);
        }
    }
}
