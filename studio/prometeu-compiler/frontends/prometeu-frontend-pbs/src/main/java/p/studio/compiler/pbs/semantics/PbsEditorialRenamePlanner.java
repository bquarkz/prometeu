package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKey;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKeys;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.semantics.PbsEditorialDocumentRename.RenameCursor;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.EditorialDocument;
import p.studio.compiler.source.identifiers.FileId;

/** Plans a rename across the documents supplied by the editor. */
final class PbsEditorialRenamePlanner {
    private PbsEditorialRenamePlanner() {}

    static PbsEditorialRename plan(
            final EditorialDocument cursorDocument,
            final int offset,
            final List<EditorialDocument> projectDocuments,
            final String newName) {
        if (cursorDocument == null || cursorDocument.ast() == null) {
            return PbsEditorialRename.refused("not renameable");
        }
        final var cursor = contextFor(cursorDocument).renameSupport();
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
            final var documentContext = contextFor(document);
            final var documentRename = documentContext.renameSupport();
            for (final PbsEditorialLocation site :
                    documentRename.renameSitesMatching(identityKeys, renameCursor.originalName())) {
                if (newName != null
                        && documentRename.collides(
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

    private static PbsEditorialDocumentContext contextFor(EditorialDocument document) {
        return new PbsEditorialDocumentContext(
                document.sourceText(),
                document.ast(),
                document.supplementalTopDecls(),
                document.feSurfaceContext());
    }
}
