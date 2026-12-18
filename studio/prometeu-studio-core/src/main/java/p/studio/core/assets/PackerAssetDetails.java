package p.studio.core.assets;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerBankCompositionDetailsDTO;
import p.packer.dtos.PackerBankCompositionFileDTO;
import p.packer.dtos.PackerCodecConfigurationFieldDTO;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.messages.GetAssetActionsRequest;
import p.packer.messages.GetAssetDetailsRequest;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetReference;
import p.studio.api.project.ProjectReference;

public final class PackerAssetDetails implements AssetDetails {
    private final PackerWorkspaceService packer;
    private final boolean initializeIdentity;

    public PackerAssetDetails(PackerWorkspaceService packer) {
        this(packer, true);
    }

    public PackerAssetDetails(PackerWorkspaceService packer, boolean initializeIdentity) {
        this.packer = Objects.requireNonNull(packer, "packer");
        this.initializeIdentity = initializeIdentity;
    }

    @Override
    public AssetDetailsSnapshot get(ProjectReference project, AssetReference assetReference) {
        return packer.withProject(
                new PackerProjectContext(project.name(), project.rootPath()),
                () -> getInLane(project, assetReference, false));
    }

    /** Caller holds the project lane and has refreshed the Packer snapshot. */
    public AssetDetailsSnapshot getFromCurrentSnapshot(
            ProjectReference project, AssetReference assetReference) {
        return getInLane(project, assetReference, true);
    }

    private AssetDetailsSnapshot getInLane(
            ProjectReference project, AssetReference assetReference, boolean snapshot) {
        final var context = new PackerProjectContext(project.name(), project.rootPath());
        final var reference = p.packer.messages.AssetReference.of(assetReference.value());
        final var request =
                new GetAssetDetailsRequest(
                        context, reference, snapshot ? false : initializeIdentity);
        final var detailsResult =
                snapshot
                        ? packer.getAssetDetailsFromSnapshot(request)
                        : packer.getAssetDetails(request);
        final var actionsResult =
                packer.getAssetActions(new GetAssetActionsRequest(context, reference));
        final var details = detailsResult.details();
        final var codecFields =
                details.codecConfigurationFieldsByCodec().entrySet().stream()
                        .collect(
                                Collectors.toMap(
                                        entry -> entry.getKey().name(),
                                        entry ->
                                                entry.getValue().stream()
                                                        .map(PackerAssetDetails::field)
                                                        .toList(),
                                        (left, right) -> left,
                                        LinkedHashMap::new));
        final List<AssetDiagnostic> diagnostics =
                java.util.stream.Stream.concat(
                                details.diagnostics().stream(),
                                detailsResult.diagnostics().stream())
                        .distinct()
                        .map(PackerAssetDetails::diagnostic)
                        .toList();
        return new AssetDetailsSnapshot(
                summary(details.summary()),
                actionsResult.actions().stream()
                        .map(action ->
                                new AssetActionAvailability(
                                        action.action().name(),
                                        action.enabled(),
                                        action.visible(),
                                        action.reason()))
                        .toList(),
                details.outputFormat().name(),
                details.outputCodec().name(),
                details.availableOutputCodecs().stream().map(Enum::name).toList(),
                codecFields,
                details.metadataFields().stream().map(PackerAssetDetails::field).toList(),
                details.outputPipeline(),
                bank(details.bankComposition()),
                details.pipelinePalettes(),
                diagnostics);
    }

    public static AssetSummary summary(p.packer.dtos.PackerAssetSummaryDTO summary) {
        // Family names describe Studio authoring and deliberately match the Packer enum.
        // The separate native bank tag (TILEMAP for this Scene projection) is not a UI family.
        return new AssetSummary(
                AssetReference.of(summary.assetReference().value()),
                summary.identity().assetName(),
                AssetRegistrationState.valueOf(summary.state().name()),
                AssetBuildParticipation.valueOf(summary.buildParticipation().name()),
                summary.identity().assetId(),
                AssetFamily.valueOf(summary.assetFamily().name()),
                summary.identity().assetRoot(),
                summary.preloadEnabled(),
                summary.hasDiagnostics(),
                summary.identity().assetUuid());
    }

    private static AssetConfigurationField field(PackerCodecConfigurationFieldDTO field) {
        return new AssetConfigurationField(
                field.key(),
                field.label(),
                field.fieldType().name(),
                field.value(),
                field.required(),
                field.options());
    }

    private static AssetDiagnostic diagnostic(PackerDiagnosticDTO diagnostic) {
        return new AssetDiagnostic(
                diagnostic.severity().name(),
                diagnostic.category().name(),
                diagnostic.message(),
                diagnostic.evidencePath(),
                diagnostic.blocking(),
                "packer",
                diagnostic.code(),
                diagnostic.context());
    }

    private static AssetBankComposition bank(PackerBankCompositionDetailsDTO bank) {
        return new AssetBankComposition(
                bank.availableFiles().stream().map(PackerAssetDetails::bankFile).toList(),
                bank.selectedFiles().stream().map(PackerAssetDetails::bankFile).toList(),
                bank.measuredBankSizeBytes());
    }

    private static AssetBankFile bankFile(PackerBankCompositionFileDTO file) {
        return new AssetBankFile(
                file.path(),
                file.displayName(),
                file.size(),
                file.lastModified(),
                file.fingerprint(),
                file.metadata());
    }
}
