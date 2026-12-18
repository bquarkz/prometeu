package p.studio.core.assets;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import p.studio.api.assets.*;
import p.studio.api.project.ProjectReference;

/** Application persistence/PNG boundary; all mutations are admitted by the shared Core service. */
public interface AssetBatchWorkspace {
    List<AssetSummary> catalog(ProjectReference project);

    List<AssetBatches.ArtifactInfo> artifacts(ProjectReference project, AssetReference bank);

    List<AssetBatches.ArtifactInfo> previewArtifacts(
            ProjectReference project, String batch, AssetReference bank);

    AssetDetailsSnapshot inspect(ProjectReference project, AssetReference bank);

    default BankIndex<GlyphBanks.Composition> openGlyphBankIndex(ProjectReference project) {
        return BankIndex.of(glyphBankCompositions(project), row -> row.summary().root());
    }

    default List<GlyphBanks.Composition> glyphBankCompositions(ProjectReference project) {
        return inspectGlyphBanks(project).stream().map(GlyphBanks.Composition::from).toList();
    }

    default List<AssetDetailsSnapshot> inspectGlyphBanks(ProjectReference project) {
        return catalog(project).stream()
                .filter(a -> a.family() == AssetFamily.GLYPH_BANK)
                .map(a -> inspect(project, a.reference()))
                .toList();
    }

    default void moveStudioGlyph(
            ProjectReference project,
            AssetReference bank,
            String entryId,
            int expectedSlot,
            int destination) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    /** Commit a recipe-only edit while the project lane protects the active crop links. */
    default boolean saveImageRecipe(
            ProjectReference project,
            ImageLibrary.Source expected,
            ImageLibrary.Source draft,
            Runnable confirmImage) {
        return false;
    }

    default boolean publishGlyphComposition(ProjectReference project, AssetBatches.Mutation edit) {
        return false;
    }

    default boolean appendAtlasCopies(ProjectReference project, AssetBatches.EditGlyphAtlas edit) {
        return false;
    }

    default Map<String, GlyphBanks.Point> studioGlyphPixels(
            ProjectReference project, AssetReference bank) {
        throw new UnsupportedOperationException("Pixel atlas layout is unavailable");
    }

    default void saveStudioGlyphLayout(
            ProjectReference project,
            AssetReference bank,
            Map<String, Integer> expected,
            Map<String, Integer> positions) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    default GlyphBanks.Details glyphDetails(ProjectReference project, AssetReference bank) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default boolean renameGlyphBank(
            ProjectReference project, Path expectedRoot, AssetBatches.MoveGlyphBank move) {
        return renameGlyphBank(project, expectedRoot, move, null);
    }

    default boolean renameGlyphBank(
            ProjectReference project,
            Path expectedRoot,
            AssetBatches.MoveGlyphBank move,
            AssetBatches.EditGlyphProperties properties) {
        return false;
    }

    default boolean saveGlyphProperties(
            ProjectReference project, AssetBatches.EditGlyphProperties edit) {
        return false;
    }

    default void saveGlyphDetails(
            ProjectReference project,
            AssetReference bank,
            GlyphBanks.Details expected,
            GlyphBanks.Details details) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default boolean glyphBankLocked(ProjectReference project, AssetReference bank) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    default void setGlyphBankLocked(ProjectReference project, AssetReference bank, boolean locked) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    List<AssetBatches.ReferenceUse> references(ProjectReference project, AssetReference bank);

    AssetBatches.Revision revision(ProjectReference project);

    List<AssetBatches.Ownership> dependencies(ProjectReference project, AssetReference asset);

    AssetBudgets.Snapshot budget(ProjectReference project);

    AssetBatches.AuthorizedPng authorize(ProjectReference project, Path source);

    AssetBatches.Preview preview(
            ProjectReference project, String task, String request, AssetBatches.Request changes);

    AssetBatches.Preview preview(ProjectReference project, String task, String batch);

    AssetBatches.Result commit(
            ProjectReference project,
            String task,
            String request,
            String batch,
            AssetBatches.Revision revision);

    AssetBatches.Result result(ProjectReference project, String task, String batch);
}
