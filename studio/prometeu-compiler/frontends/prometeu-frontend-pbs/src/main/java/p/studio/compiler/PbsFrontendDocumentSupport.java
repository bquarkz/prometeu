package p.studio.compiler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.EditorialDocument;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendDocumentSupport {
    static List<EditorialDocument> projectDocuments(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final EditorialDocument cursorDocument,
            final FileTableReader fileTable) {
        if (!(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.astByFile() == null
                || surface.astByFile().isEmpty()) {
            return List.of(cursorDocument);
        }
        final ArrayList<EditorialDocument> documents = new ArrayList<>();
        for (final var entry : surface.astByFile().entrySet()) {
            if (!isRegularSource(entry.getKey(), fileTable)) {
                continue;
            }
            final PbsAst.File fileAst = entry.getValue();
            if (fileAst == null) {
                continue;
            }
            final ReadOnlyList<PbsAst.TopDecl> fileSupplementals =
                    fileAst == cursorDocument.ast()
                            ? cursorDocument.supplementalTopDecls()
                            : surface.supplementalTopDeclsByFile()
                                    .getOrDefault(entry.getKey(), ReadOnlyList.empty());
            documents.add(
                    new EditorialDocument(
                            textForFile(entry.getKey(), fileTable, request),
                            fileAst,
                            fileSupplementals,
                            cursorDocument.feSurfaceContext()));
        }
        if (documents.isEmpty()) {
            return List.of(cursorDocument);
        }
        return List.copyOf(documents);
    }

    static Path pathForRegularSource(final FileId fileId, final FileTableReader fileTable) {
        if (!isRegularSource(fileId, fileTable)) {
            return null;
        }
        return fileTable.get(fileId).getCanonPath().toAbsolutePath().normalize();
    }

    static boolean isRegularSource(final FileId fileId, final FileTableReader fileTable) {
        if (fileId == null || fileId.isNone() || fileTable == null) {
            return false;
        }
        final var sourceHandle = fileTable.get(fileId);
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return false;
        }
        return Files.isRegularFile(sourceHandle.getCanonPath().toAbsolutePath().normalize());
    }

    static String textForFile(
            final FileId fileId,
            final FileTableReader fileTable,
            final FrontendDocumentRequest request) {
        final var sourceHandle = fileTable.get(fileId);
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return "";
        }
        final Path path = sourceHandle.getCanonPath().toAbsolutePath().normalize();
        if (request != null
                && request.documentPath() != null
                && path.equals(request.documentPath().toAbsolutePath().normalize())) {
            return request.documentText() == null ? "" : request.documentText();
        }
        return sourceHandle.observedText().orElse("");
    }

    static String frontendLocationKey(final FrontendDefinitionLocation location) {
        return location.path() + ":" + location.startOffset() + ":" + location.endOffset();
    }

    static Optional<FrontendDefinitionLocation> toFrontendLocation(
            final PbsEditorialLocation location, final FileTableReader fileTable) {
        if (location == null || fileTable == null) {
            return Optional.empty();
        }
        final Span span = location.span();
        if (span == null
                || span.isNone()
                || span.getFileId() == null
                || span.getFileId().isNone()) {
            return Optional.empty();
        }
        final var sourceHandle = fileTable.get(span.getFileId());
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return Optional.empty();
        }
        final Path path = sourceHandle.getCanonPath().toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return Optional.of(
                new FrontendDefinitionLocation(
                        path, toOffset(span.getStart()), toOffset(span.getEnd())));
    }

    static int toOffset(final long value) {
        if (value <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, value);
    }

    static PbsSemanticKind barrelKind(PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelFunctionItem ignored -> PbsSemanticKind.FUNCTION;
            case PbsAst.BarrelRomItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelStructItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> PbsSemanticKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> PbsSemanticKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> PbsSemanticKind.ERROR;
            case PbsAst.BarrelEnumItem ignored -> PbsSemanticKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> PbsSemanticKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> PbsSemanticKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> PbsSemanticKind.CONST;
        };
    }
}
