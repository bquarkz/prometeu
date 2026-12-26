package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKey;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKeys;

import java.util.*;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsEditorialSupportService {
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
        return buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext)
                .completionAt(offset, feSurfaceContext);
    }

    /** Completion for a captured project, restricted to compiler-resolved source bindings. */
    public Completion completionWithBindings(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            int offset,
            Runnable check,
            PbsSourceBindings sourceBindings,
            boolean allowEmptyGeneralPrefix) {
        return new PbsEditorialDocumentContext(
                        sourceText, ast, supplemental, FESurfaceContext.empty(), check)
                .completionWithBindingsAt(offset, sourceBindings, allowEmptyGeneralPrefix);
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
        return buildContext(sourceText, ast, supplementalTopDecls, feSurfaceContext).hover(offset);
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
                new PbsEditorialDocumentContext(
                        sourceText, ast, supplementalTopDecls, surface, check);
        if (sourceBindings != null) context.applySourceBindings(sourceBindings);
        return offset -> context.hoverAt(offset, sourceBindings != null);
    }

    public List<PbsEditorialDocumentSymbol> documentSymbols(final PbsAst.File ast) {
        return PbsAstDocumentSymbols.list(ast);
    }

    public List<PbsEditorialDocumentSymbol> documentSymbols(PbsAst.File ast, Runnable check) {
        return PbsAstDocumentSymbols.list(ast, check);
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
        final var context =
                new PbsEditorialDocumentContext(sourceText, ast, supplemental, surface, check);
        context.applySourceBindings(sourceBindings);
        return context.definitionAt(offset);
    }

    /** Identifies declaration names without treating references inside declarations as names. */
    public IntFunction<Span> referenceDeclarations(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            Runnable check) {
        final var context =
                new PbsEditorialDocumentContext(sourceText, ast, supplemental, surface, check);
        return offset -> {
            check.run();
            return context.declarationAt(offset);
        };
    }

    /** Identifies only semantically selected callees, without reference lookup fallback. */
    public IntFunction<List<PbsEditorialLocation>> confirmedCalls(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        final var context =
                new PbsEditorialDocumentContext(
                        sourceText, ast, supplemental, FESurfaceContext.empty(), check);
        context.applySourceBindings(sourceBindings);
        return context::confirmedCallAt;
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
        final var context =
                new PbsEditorialDocumentContext(sourceText, ast, supplemental, surface, check);
        context.applySourceBindings(sourceBindings);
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
                PbsEditorialRenamePlanner.plan(cursorDocument, offset, projectDocuments, null);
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
        return PbsEditorialRenamePlanner.plan(cursorDocument, offset, projectDocuments, newName);
    }

    public record BankReference(Span span, boolean prefixed) {}

    public List<BankReference> assetReferences(EditorialDocument document, int assetId) {
        var context =
                buildContext(
                        document.sourceText(),
                        document.ast(),
                        document.supplementalTopDecls(),
                        document.feSurfaceContext());
        return context.assetReferences(assetId);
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
        return signatureHelp(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset, () -> {}, null);
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext,
            int offset,
            Runnable check,
            PbsSourceBindings sourceBindings) {
        return signatureHelp(
                sourceText,
                ast,
                supplementalTopDecls,
                feSurfaceContext,
                offset,
                check,
                sourceBindings,
                new boolean[1],
                new int[] {-1, -1});
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            FESurfaceContext feSurfaceContext,
            int offset,
            Runnable check,
            PbsSourceBindings sourceBindings,
            boolean[] incomplete,
            int[] callRange) {
        final var context =
                new PbsEditorialDocumentContext(
                        sourceText, ast, supplementalTopDecls, feSurfaceContext, check);
        return context.signatureHelpAt(offset, sourceBindings, incomplete, callRange);
    }

    public IntFunction<Optional<PbsEditorialSignatureHelp>> constructorCandidates(
            String sourceText,
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            Runnable check,
            PbsSourceBindings sourceBindings,
            boolean[] incomplete,
            int[] range) {
        final var context =
                new PbsEditorialDocumentContext(
                        sourceText, ast, supplemental, FESurfaceContext.empty(), check);
        context.applySourceBindings(sourceBindings);
        return offset -> context.signatureHelpAt(offset, sourceBindings, incomplete, range, true);
    }

    private PbsEditorialDocumentContext buildContext(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext) {
        return new PbsEditorialDocumentContext(
                sourceText, ast, supplementalTopDecls, feSurfaceContext);
    }
}
