package p.studio.compiler;

import static p.studio.compiler.PbsFrontendDocumentSupport.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialRename;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.EditorialDocument;
import p.studio.compiler.services.FrontendAssetRelocation;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendRenameEdit;
import p.studio.compiler.services.FrontendRenameResult;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendEditService {
    private final PbsEditorialSupportService editorialSupportService;

    PbsFrontendEditService(PbsEditorialSupportService editorialSupportService) {
        this.editorialSupportService = editorialSupportService;
    }

    public Optional<FrontendDefinitionLocation> prepareRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        final PbsEditorialRename planned = editorialRename(request, editorialContext, offset, null);
        if (planned == null || !planned.allowed()) {
            return Optional.empty();
        }
        if (!(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return Optional.empty();
        }
        if (physicalIdentity(planned, fileTable).isEmpty()) {
            return Optional.empty();
        }
        return toFrontendLocation(planned.placeholder(), fileTable);
    }

    public FrontendRenameResult rename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        if (newName == null) {
            return FrontendRenameResult.refused("invalid identifier");
        }
        final PbsEditorialRename planned =
                editorialRename(request, editorialContext, offset, newName);
        if (planned == null) {
            return FrontendRenameResult.refused("not renameable");
        }
        if (!planned.allowed()) {
            return FrontendRenameResult.refused(planned.refusal());
        }
        if (!(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return FrontendRenameResult.refused("not renameable");
        }
        if (physicalIdentity(planned, fileTable).isEmpty()) {
            return FrontendRenameResult.refused("not renameable");
        }
        final LinkedHashMap<String, FrontendRenameEdit> edits = new LinkedHashMap<>();
        final var sites = new ArrayList<>(planned.sites());
        if (editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface) {
            final var unsafe = collectRenameExports(surface, planned, newName, sites);
            if (unsafe.isPresent()) return FrontendRenameResult.refused(unsafe.orElseThrow());
        }
        for (final PbsEditorialLocation site : sites) {
            final var mapped = toFrontendLocation(site, fileTable);
            if (mapped.isEmpty())
                return FrontendRenameResult.refused("rename requires a non-editable source");
            final var location = mapped.orElseThrow();
            edits.putIfAbsent(
                    frontendLocationKey(location),
                    new FrontendRenameEdit(
                            location.path(),
                            location.startOffset(),
                            location.endOffset(),
                            newName));
        }
        if (edits.isEmpty()) {
            return FrontendRenameResult.refused("not renameable");
        }
        return FrontendRenameResult.applied(List.copyOf(edits.values()));
    }

    private static Optional<String> collectRenameExports(
            PbsSemanticReadSurface surface,
            PbsEditorialRename planned,
            String newName,
            List<PbsEditorialLocation> sites) {
        final var identities =
                planned.identity().stream()
                        .map(location -> new RenameSourceSpan(location.span()))
                        .collect(Collectors.toSet());
        final var editedSpans =
                planned.sites().stream()
                        .map(PbsEditorialLocation::span)
                        .collect(Collectors.groupingBy(Span::getFileId));
        for (final var barrel : surface.barrelsByFile().values()) {
            for (final var binding : barrel.declarations().entrySet()) {
                final var declaration = binding.getValue();
                final var declarationSpan = new RenameSourceSpan(declaration);
                final var source = surface.astByFile().get(declarationSpan.file());
                final var edits = editedSpans.getOrDefault(declarationSpan.file(), List.of());
                if (source != null
                        && !edits.isEmpty()
                        && source.topDecls().stream()
                                .filter(candidate ->
                                        declarationSpan.equals(
                                                new RenameSourceSpan(candidate.span())))
                                .anyMatch(candidate -> touchesExportSignature(candidate, edits))) {
                    return Optional.of("Rename requires editing a type in an exported signature");
                }
                if (!identities.contains(declarationSpan)
                        || !planned.originalName().equals(binding.getKey().name())) continue;
                if (!newName.equals(planned.originalName())
                        && barrel.ast().items().stream()
                                .anyMatch(item -> item.name().equals(newName))) {
                    return Optional.of("Name collision in an export");
                }
                final var name = barrel.ast().nameSpans().get(binding.getKey());
                if (name == null) return Optional.of("An export name is unavailable");
                sites.add(new PbsEditorialLocation(name));
            }
        }
        return Optional.empty();
    }

    private static boolean touchesExportSignature(PbsAst.TopDecl declaration, List<Span> edited) {
        if (PbsGenericInstantiation.parameters(declaration).stream()
                .anyMatch(parameter ->
                        edited.stream()
                                .anyMatch(site -> parameter.span().contains(site.getStart())))) {
            return true;
        }
        if (!(declaration instanceof PbsAst.FunctionDecl function)) return false;
        return function.parameters().stream()
                        .anyMatch(parameter -> touchesType(parameter.typeRef(), edited))
                || touchesType(function.returnType(), edited)
                || touchesType(function.resultErrorType(), edited);
    }

    private static boolean touchesType(PbsAst.TypeRef type, List<Span> edited) {
        return type != null
                && edited.stream().anyMatch(site -> type.span().contains(site.getStart()));
    }

    private PbsEditorialRename editorialRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final EditorialDocument cursorDocument =
                new EditorialDocument(
                        request.documentText(), ast, typedSupplementalTopDecls, feSurfaceContext);
        return editorialSupportService.rename(
                cursorDocument,
                offset,
                newName,
                projectDocuments(request, editorialContext, cursorDocument, fileTable));
    }

    public FrontendAssetRelocation relocateAsset(
            FrontendDocumentRequest request,
            FrontendEditorialContext context,
            int assetId,
            String newAddress) {
        if (newAddress == null || !newAddress.startsWith("assets.") || newAddress.contains("/"))
            return FrontendAssetRelocation.refused("Invalid PBS asset address");
        var issues = DiagnosticSink.empty();
        var tokens = PbsLexer.lex("@@" + newAddress, FileId.none(), issues);
        if (issues.hasErrors()
                || tokens.size() != 2
                || !tokens.getFirst().lexeme().equals("@@" + newAddress))
            return FrontendAssetRelocation.refused("Invalid PBS asset address");
        boolean needsPrefix =
                !Arrays.stream(newAddress.split("\\.")).allMatch(PbsLexer::isIdentifierLexeme);
        if (!(context.syntaxTree() instanceof PbsAst.File ast)
                || !(context.supplementalDeclarations() instanceof ReadOnlyList<?> declarations)
                || !(context.semanticContext() instanceof FESurfaceContext surface)
                || !(context.sourceFiles() instanceof FileTableReader files))
            return FrontendAssetRelocation.unsupported();
        @SuppressWarnings("unchecked")
        var supplemental = (ReadOnlyList<PbsAst.TopDecl>) declarations;
        var cursor = new EditorialDocument(request.documentText(), ast, supplemental, surface);
        var edits = new LinkedHashMap<String, FrontendRenameEdit>();
        for (var document : projectDocuments(request, context, cursor, files))
            for (var use : editorialSupportService.assetReferences(document, assetId)) {
                var span = use.span();
                String replacement = use.prefixed() || needsPrefix ? "@@" + newAddress : newAddress;
                var mapped = toFrontendLocation(new PbsEditorialLocation(span), files);
                if (mapped.isEmpty())
                    return FrontendAssetRelocation.refused("Asset use is outside editable sources");
                var location = mapped.orElseThrow();
                if (location.path().startsWith(request.projectRoot()))
                    edits.put(
                            location.path() + ":" + location.startOffset(),
                            new FrontendRenameEdit(
                                    location.path(),
                                    location.startOffset(),
                                    location.endOffset(),
                                    replacement));
            }
        return FrontendAssetRelocation.applied(List.copyOf(edits.values()));
    }

    private List<FrontendDefinitionLocation> physicalIdentity(
            final PbsEditorialRename planned, final FileTableReader fileTable) {
        final ArrayList<FrontendDefinitionLocation> locations = new ArrayList<>();
        for (final PbsEditorialLocation location : planned.identity()) {
            toFrontendLocation(location, fileTable).ifPresent(locations::add);
        }
        return List.copyOf(locations);
    }
}
