package p.studio.compiler;

import static p.studio.compiler.PbsFrontendDocumentSupport.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsCallHierarchy;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.EditorialDocument;
import p.studio.compiler.services.FrontendCallHierarchyItem;
import p.studio.compiler.services.FrontendCallSite;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentLink;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendNavigationService {
    private final PbsEditorialSupportService editorialSupportService;
    private final PbsFrontendSourceService sourceService;

    PbsFrontendNavigationService(
            PbsEditorialSupportService editorialSupportService,
            PbsFrontendSourceService sourceService) {
        this.editorialSupportService = editorialSupportService;
        this.sourceService = sourceService;
    }

    public List<PbsEditorialLocation> definition(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return editorialSupportService.definition(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    public List<FrontendDefinitionLocation> definition(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return List.of();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final ArrayList<FrontendDefinitionLocation> locations = new ArrayList<>();
        for (final PbsEditorialLocation location :
                definition(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset)) {
            final var handle = fileTable.get(location.span().getFileId());
            if (handle != null) {
                sourceService
                        .sourceDocument(request, editorialContext, handle.getCanonPath())
                        .ifPresent(source ->
                                locations.add(
                                        new FrontendDefinitionLocation(
                                                source.path(),
                                                toOffset(location.span().getStart()),
                                                toOffset(location.span().getEnd()),
                                                source)));
            }
        }
        return List.copyOf(locations);
    }

    public List<FrontendDefinitionLocation> references(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return List.of();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final List<PbsEditorialLocation> editorialIdentity =
                definition(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset);
        final ArrayList<PbsEditorialLocation> physicalIdentity = new ArrayList<>();
        for (final PbsEditorialLocation location : editorialIdentity) {
            if (toFrontendLocation(location, fileTable).isPresent()) {
                physicalIdentity.add(location);
            }
        }
        if (physicalIdentity.isEmpty()) {
            return List.of();
        }

        final EditorialDocument cursorDocument =
                new EditorialDocument(
                        request.documentText(), ast, typedSupplementalTopDecls, feSurfaceContext);
        final List<PbsEditorialLocation> usages =
                editorialSupportService.references(
                        cursorDocument,
                        offset,
                        projectDocuments(request, editorialContext, cursorDocument, fileTable));
        final LinkedHashMap<String, FrontendDefinitionLocation> mapped = new LinkedHashMap<>();
        for (final PbsEditorialLocation usage : usages) {
            toFrontendLocation(usage, fileTable)
                    .ifPresent(location ->
                            mapped.putIfAbsent(frontendLocationKey(location), location));
        }
        return List.copyOf(mapped.values());
    }

    public Optional<List<FrontendDefinitionLocation>> usagesAtDeclaration(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> declarations)
                || !(editorialContext.semanticContext() instanceof FESurfaceContext surfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return Optional.empty();
        }
        @SuppressWarnings("unchecked")
        final var supplemental = (ReadOnlyList<PbsAst.TopDecl>) declarations;
        final var cursor =
                new EditorialDocument(request.documentText(), ast, supplemental, surfaceContext);
        // The declaration itself may be backed by an installed source. Include
        // its exact text along with the project files from the same semantic view.
        return editorialSupportService
                .usagesAtDeclaration(
                        cursor,
                        offset,
                        () -> {
                            final var documents =
                                    new ArrayList<>(
                                            projectDocuments(
                                                    request, editorialContext, cursor, fileTable));
                            if (documents.stream().noneMatch(document -> document.ast() == ast))
                                documents.add(cursor);
                            return documents;
                        })
                .map(usages -> {
                    final var sources = new HashMap<Path, Optional<FrontendSourceDocument>>();
                    final var mapped = new LinkedHashMap<String, FrontendDefinitionLocation>();
                    for (final var usage : usages) {
                        final var span = usage.span();
                        final var handle = fileTable.get(span.getFileId());
                        if (handle == null || handle.getCanonPath() == null) {
                            throw new IllegalStateException("Usage source is unavailable");
                        }
                        final var path = handle.getCanonPath().toAbsolutePath().normalize();
                        final var source =
                                sources.computeIfAbsent(
                                        path,
                                        key ->
                                                sourceService.sourceDocument(
                                                        request, editorialContext, key));
                        final var location =
                                new FrontendDefinitionLocation(
                                        path,
                                        toOffset(span.getStart()),
                                        toOffset(span.getEnd()),
                                        source.orElse(null));
                        mapped.putIfAbsent(frontendLocationKey(location), location);
                    }
                    return List.copyOf(mapped.values());
                });
    }

    public boolean documentLinksSupported() {
        return true;
    }

    public List<FrontendDocumentLink> documentLinks(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.physicalModuleFileByReference() == null
                || ast.imports() == null) {
            return List.of();
        }
        final ArrayList<FrontendDocumentLink> links = new ArrayList<>();
        for (final PbsAst.ImportDecl importDecl : ast.imports()) {
            if (importDecl == null || importDecl.moduleRef() == null) {
                continue;
            }
            final PbsAst.ModuleRef moduleRef = importDecl.moduleRef();
            final Span span = moduleRef.span();
            if (span == null
                    || span.isNone()
                    || moduleRef.project() == null
                    || moduleRef.project().isBlank()) {
                continue;
            }
            final Path target =
                    surface.physicalModuleFileByReference()
                            .get(
                                    new ModuleReference(
                                            moduleRef.project(), moduleRef.pathSegments()));
            if (target == null) {
                continue;
            }
            links.add(
                    new FrontendDocumentLink(
                            target, toOffset(span.getStart()), toOffset(span.getEnd())));
        }
        return List.copyOf(links);
    }

    public boolean callHierarchySupported() {
        return true;
    }

    public List<FrontendCallHierarchyItem> prepareCallHierarchy(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        final PbsAst.File ast = callHierarchyAst(editorialContext);
        if (ast == null) {
            return List.of();
        }
        return PbsCallHierarchy.prepare(ast, offset).stream().map(this::toCallItem).toList();
    }

    public List<FrontendCallSite> incomingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return callSites(callHierarchyAst(editorialContext), target, true);
    }

    public List<FrontendCallSite> outgoingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return callSites(callHierarchyAst(editorialContext), target, false);
    }

    private List<FrontendCallSite> callSites(
            final PbsAst.File ast, final FrontendCallHierarchyItem target, final boolean incoming) {
        if (ast == null || target == null) {
            return List.of();
        }
        final PbsCallHierarchy.Callable callable =
                new PbsCallHierarchy.Callable(
                        target.name(), target.method(), target.startOffset(), target.endOffset());
        final var calls =
                incoming
                        ? PbsCallHierarchy.incomingCalls(ast, callable)
                        : PbsCallHierarchy.outgoingCalls(ast, callable);
        return calls.stream()
                .map(call ->
                        new FrontendCallSite(
                                toCallItem(incoming ? call.caller() : call.callee()),
                                call.startOffset(),
                                call.endOffset()))
                .toList();
    }

    private static PbsAst.File callHierarchyAst(final FrontendEditorialContext editorialContext) {
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)) {
            return null;
        }
        return ast;
    }

    private FrontendCallHierarchyItem toCallItem(final PbsCallHierarchy.Callable callable) {
        return new FrontendCallHierarchyItem(
                callable.name(), callable.method(), callable.startOffset(), callable.endOffset());
    }
}
