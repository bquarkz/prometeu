package p.packer;

import p.packer.messages.*;
import java.util.List;

public interface PackerWorkspaceService {
    /** Shared readers/writers and recoverable publication use one reentrant project lane. */
    default <T> T withProject(PackerProjectContext project, java.util.concurrent.Callable<T> work) {
        try{return work.call();}catch(RuntimeException failure){throw failure;}catch(Exception failure){throw new IllegalStateException(failure);}
    }
    default void publishWorkspaceFiles(PublishWorkspaceFilesRequest request) {
        throw new UnsupportedOperationException("Recoverable publication is not configured");
    }
    default p.packer.dtos.PackerPackPlanDTO planPackWorkspace(PackerProjectContext project) {
        throw new UnsupportedOperationException("Final pack plan is not configured");
    }
    default p.packer.dtos.PackerGlyphBankLayoutDTO getGlyphBankLayout(GetGlyphBankLayoutRequest request) {
        throw new UnsupportedOperationException("Glyph bank layout resolver is not configured");
    }
    /** Read a layout from the current snapshot, refreshed by the caller inside withProject. */
    default p.packer.dtos.PackerGlyphBankLayoutDTO getGlyphBankLayoutFromSnapshot(GetGlyphBankLayoutRequest request) {return getGlyphBankLayout(request);}

    default <T> T withGlyphBankLayout(GetGlyphBankLayoutRequest request, java.util.function.Function<p.packer.dtos.PackerGlyphBankLayoutDTO,T> work) {
        throw new UnsupportedOperationException("Project-exclusive layout access is not configured");
    }

    InitWorkspaceResult initWorkspace(InitWorkspaceRequest request);

    ListAssetsResult listAssets(ListAssetsRequest request);

    record SoundDestination(String uuid, String relativeRoot, boolean included, boolean preload, boolean music) {}
    record SoundLayer(String id, String publicName, int index, String sourceId, String path, String codec, long loopStart, long loopEnd) {}
    default java.util.List<SoundDestination> soundBankHeaders(PackerProjectContext project) { throw new UnsupportedOperationException(); }
    record SoundContents(java.util.List<SoundLayer> layers, Long decodedBytes) {}
    default void reorderSoundSamples(PackerProjectContext project, String uuid, List<String> expectedOrder, List<String> order) { throw new UnsupportedOperationException(); }
    default void setSoundSampleIncluded(PackerProjectContext project, String uuid, String sampleId, boolean included) { throw new UnsupportedOperationException(); }
    default SoundContents soundContents(PackerProjectContext project, String uuid) { throw new UnsupportedOperationException(); }
    default java.util.List<SoundLayer> soundLayers(PackerProjectContext project, String uuid) {
        return soundContents(project, uuid).layers();
    }
    record SoundBankChoices(java.util.List<SoundDestination> destinations, java.util.List<SoundDestination> uses) {}
    default SoundBankChoices soundBankChoices(PackerProjectContext project, String sourceId) {
        throw new UnsupportedOperationException();
    }
    default java.util.List<SoundDestination> soundDestinations(PackerProjectContext project, String sourceId) {
        return soundBankChoices(project, sourceId).destinations();
    }
    default void appendSoundSample(PackerProjectContext project, String bankUuid, String sourceId) {
        throw new UnsupportedOperationException();
    }
    record RomEntry(int id, String uuid, String root, String model) {}

    default java.util.List<RomEntry> romEntries(PackerProjectContext project) {
        throw new UnsupportedOperationException();
    }

    default RomEntry createRom(PackerProjectContext project, String folder, String model, java.util.Map<String,Object> values) {
        throw new UnsupportedOperationException();
    }

    default void createSoundBank(PackerProjectContext project, String relativeRoot, String sourceId) {
        throw new UnsupportedOperationException();
    }

    record GlyphBankIndex(java.util.List<java.nio.file.Path> roots,
            java.util.function.Function<java.util.List<java.nio.file.Path>, java.util.List<p.packer.dtos.PackerGlyphBankCompositionDTO>> reader) {}
    default GlyphBankIndex openGlyphBankIndex(PackerProjectContext project) {
        throw new UnsupportedOperationException("Glyph bank index is not configured");
    }

    default java.util.List<p.packer.dtos.PackerGlyphBankCompositionDTO> listGlyphBankCompositions(PackerProjectContext project) {
        throw new UnsupportedOperationException("Glyph bank composition catalog is not configured");
    }

    /** Prepare the same guarded edits for inclusion in a larger project publication. */
    default java.util.List<PublishWorkspaceFilesRequest.Edit> prepareGlyphBankSettings(UpdateGlyphBankSettingsRequest request) {
        throw new UnsupportedOperationException("Targeted glyph bank settings are not configured");
    }

    /** Allocate stable glyph IDs for appended copies as part of the caller's project transaction. */
    default PublishWorkspaceFilesRequest.Edit prepareGlyphCopyManifest(ApplyBankCompositionRequest request,
                                                                       java.util.Map<String, String> fingerprints) {
        throw new UnsupportedOperationException("Targeted glyph copies are not configured");
    }

    /** Prepare a palette-only manifest edit for a journaled Studio transaction. */
    default PublishWorkspaceFilesRequest.Edit prepareGlyphPaletteManifest(ApplyPaletteOverhaulingRequest request) {
        throw new UnsupportedOperationException("Targeted glyph palette edits are not configured");
    }

    default PublishWorkspaceFilesRequest.Edit prepareGlyphGroupManifest(ApplyPaletteOverhaulingRequest request) {
        throw new UnsupportedOperationException("Targeted glyph groups are not configured");
    }

    default void updateGlyphBankSettings(UpdateGlyphBankSettingsRequest request) {
        throw new UnsupportedOperationException("Targeted glyph bank settings are not configured");
    }

    /** Resolve a current glyph bank from its canonical reference without materializing the project catalog. */
    default java.nio.file.Path resolveGlyphBankRoot(PackerProjectContext project, AssetReference reference) {
        throw new UnsupportedOperationException("Targeted glyph bank resolution is not configured");
    }

    GetAssetDetailsResult getAssetDetails(GetAssetDetailsRequest request);
    /** Read the current project snapshot; callers must first refresh it within withProject. */
    default GetAssetDetailsResult getAssetDetailsFromSnapshot(GetAssetDetailsRequest request) { return getAssetDetails(request); }

    GetAssetActionsResult getAssetActions(GetAssetActionsRequest request);

    PackWorkspaceSummaryResult getPackWorkspaceSummary(PackWorkspaceSummaryRequest request);

    ValidatePackWorkspaceResult validatePackWorkspace(ValidatePackWorkspaceRequest request);

    PackWorkspaceResult packWorkspace(PackWorkspaceRequest request);

    CreateAssetResult createAsset(CreateAssetRequest request);

    RegisterAssetResult registerAsset(RegisterAssetRequest request);

    MoveAssetResult moveAsset(MoveAssetRequest request);

    DeleteAssetResult deleteAsset(DeleteAssetRequest request);

    UpdateAssetBuildParticipationResult updateAssetBuildParticipation(UpdateAssetBuildParticipationRequest request);

    UpdateAssetContractResponse updateAssetContract(UpdateAssetContractRequest request);

    ApplyBankCompositionResponse applyBankComposition(ApplyBankCompositionRequest request);

    ApplyPaletteOverhaulingResponse applyPaletteOverhauling(ApplyPaletteOverhaulingRequest request);
}
