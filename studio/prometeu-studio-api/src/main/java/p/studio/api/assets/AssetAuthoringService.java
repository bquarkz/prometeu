package p.studio.api.assets;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * One authority-aware service for human and task callers. A null task is local human entry only;
 * transports must supply the authenticated task for every agent call. Batch/request IDs are
 * correlation, never authority. Queries recheck current access. Implementations recover pending
 * journals before admitting any shared reader/writer.
 */
public interface AssetAuthoringService {
    List<AssetSummary> catalog(Path projectRoot, String taskId);

    List<AssetBatches.ArtifactInfo> artifacts(Path projectRoot, String taskId, AssetReference bank);

    List<AssetBatches.ArtifactInfo> previewArtifacts(
            Path projectRoot, String taskId, String batchId, AssetReference bank);

    AssetDetailsSnapshot inspect(Path projectRoot, String taskId, AssetReference bank);

    default BankIndex<GlyphBanks.Composition> openGlyphBankIndex(Path root, String task) {
        return BankIndex.of(glyphBankCompositions(root, task), row -> row.summary().root());
    }

    default List<GlyphBanks.Composition> glyphBankCompositions(Path root, String task) {
        return inspectGlyphBanks(root, task).stream().map(GlyphBanks.Composition::from).toList();
    }

    default List<AssetDetailsSnapshot> inspectGlyphBanks(Path root, String task) {
        return catalog(root, task).stream()
                .filter(a -> a.family() == AssetFamily.GLYPH_BANK)
                .map(a -> inspect(root, task, a.reference()))
                .toList();
    }

    default void moveStudioGlyph(
            Path root, AssetReference bank, String entryId, int expectedSlot, int destination) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    /** Commit a recipe-only edit while the project lane protects the active crop links. */
    default boolean saveImageRecipe(
            Path root,
            ImageLibrary.Source expected,
            ImageLibrary.Source draft,
            Runnable confirmImage) {
        return false;
    }

    default boolean publishGlyphComposition(Path root, AssetBatches.Mutation edit) {
        return false;
    }

    default boolean appendAtlasCopies(Path root, AssetBatches.EditGlyphAtlas edit) {
        return false;
    }

    default Map<String, GlyphBanks.Point> studioGlyphPixels(Path root, AssetReference bank) {
        throw new UnsupportedOperationException("Pixel atlas layout is unavailable");
    }

    default void saveStudioGlyphLayout(
            Path root,
            AssetReference bank,
            Map<String, Integer> expected,
            Map<String, Integer> positions) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    default GlyphBanks.Details glyphDetails(Path root, AssetReference bank) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default boolean renameGlyphBank(Path root, Path expectedRoot, AssetBatches.MoveGlyphBank move) {
        return renameGlyphBank(root, expectedRoot, move, null);
    }

    default boolean renameGlyphBank(
            Path root,
            Path expectedRoot,
            AssetBatches.MoveGlyphBank move,
            AssetBatches.EditGlyphProperties properties) {
        return false;
    }

    default boolean saveGlyphProperties(Path root, AssetBatches.EditGlyphProperties edit) {
        return false;
    }

    default void saveGlyphDetails(
            Path root,
            AssetReference bank,
            GlyphBanks.Details expected,
            GlyphBanks.Details details) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default boolean glyphBankLocked(Path root, AssetReference bank) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    default void setGlyphBankLocked(Path root, AssetReference bank, boolean locked) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    List<AssetBatches.ReferenceUse> references(
            Path projectRoot, String taskId, AssetReference bank);

    AssetBatches.Revision revision(Path projectRoot, String taskId);

    List<AssetBatches.Ownership> dependencies(
            Path projectRoot, String taskId, AssetReference asset);

    AssetBudgets.Snapshot budget(Path projectRoot, String taskId);

    /** Human-only, canonical project-bound source authorization. No MCP grant issuance. */
    AssetBatches.AuthorizedPng authorizePng(Path projectRoot, Path source);

    /** Stages validated proposed bytes; leaves all published project inputs unchanged. */
    AssetBatches.Preview preview(
            Path projectRoot, String taskId, String requestId, AssetBatches.Request request);

    /** Retained preview inspection still checks current authority. */
    AssetBatches.Preview preview(Path projectRoot, String taskId, String batchId);

    /** Explicit commit revalidates revision/source bytes and deduplicates the full parameters. */
    AssetBatches.Result commit(
            Path projectRoot,
            String taskId,
            String requestId,
            String batchId,
            AssetBatches.Revision expectedRevision);

    /** Returns applied/recovered truth after response loss or late cancellation. */
    AssetBatches.Result result(Path projectRoot, String taskId, String batchId);
}
