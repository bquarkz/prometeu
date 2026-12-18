package p.studio.core.assets;

import java.util.Objects;
import p.packer.PackerWorkspaceService;
import p.packer.messages.*;
import p.studio.api.assets.*;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.operation.OperationHandle;
import p.studio.api.project.ProjectReference;

public final class PackerAssetPacking implements AssetPacking {
    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public PackerAssetPacking(
            PackerWorkspaceService packer,
            OperationExecutor operations,
            p.studio.api.automation.ProjectAccess access) {
        this(packer, operations);
        this.access = java.util.Objects.requireNonNull(access);
    }

    private AssetBuildPreflight preflight;

    public PackerAssetPacking withAssetPreflight(AssetBuildPreflight value) {
        preflight = java.util.Objects.requireNonNull(value);
        return this;
    }

    private PackExecution execution;
    private java.util.function.Function<
                    ProjectReference, p.studio.api.project.ProjectLocalStudioSetup>
            projectSetup = project -> null;

    public PackerAssetPacking withPackExecution(
            PackExecution execution,
            java.util.function.Function<
                            ProjectReference, p.studio.api.project.ProjectLocalStudioSetup>
                    projectSetup) {
        this.execution = Objects.requireNonNull(execution);
        this.projectSetup = Objects.requireNonNull(projectSetup);
        return this;
    }

    private final PackerWorkspaceService packer;
    private final OperationExecutor operations;

    public PackerAssetPacking(PackerWorkspaceService packer, OperationExecutor operations) {
        this.packer = Objects.requireNonNull(packer, "packer");
        this.operations = Objects.requireNonNull(operations, "operations");
    }

    @Override
    public OperationHandle<AssetSyncResult> deepSync(ProjectReference project) {
        return access.submitManual(
                project.rootPath(),
                operations,
                "Synchronize project assets",
                () -> deepSyncNow(project));
    }

    private AssetSyncResult deepSyncNow(ProjectReference project) {
        final var result = packer.listAssets(new ListAssetsRequest(context(project), true));
        return new AssetSyncResult(status(result.status()), result.summary());
    }

    @Override
    public OperationHandle<AssetPackSummary> summarize(ProjectReference project) {
        return operations.submit("Summarize project assets", () -> summarizeNow(project));
    }

    private AssetPackSummary summarizeNow(ProjectReference project) {
        final var result =
                packer.getPackWorkspaceSummary(new PackWorkspaceSummaryRequest(context(project)));
        return new AssetPackSummary(
                status(result.status()),
                result.summary(),
                result.packSummary().totalIncludedAssetCount(),
                result.packSummary().assets().stream()
                        .map(asset ->
                                new AssetPackSummaryItem(
                                        asset.assetId(),
                                        asset.assetName(),
                                        AssetFamily.valueOf(asset.assetFamily().name()),
                                        asset.artifactCount(),
                                        asset.outputMetadata(),
                                        asset.outputPipeline()))
                        .toList());
    }

    @Override
    public OperationHandle<AssetPackValidation> validate(ProjectReference project) {
        return operations.submit("Validate project asset pack", () -> validateNow(project));
    }

    private AssetPackValidation validateNow(ProjectReference project) {
        final var result =
                packer.validatePackWorkspace(
                        new ValidatePackWorkspaceRequest(
                                context(project), SoundBanks.MAX_DECODED_BYTES));
        return new AssetPackValidation(
                status(result.status()),
                result.summary(),
                result.assets().stream()
                        .map(asset ->
                                new AssetPackValidationItem(
                                        asset.assetId(),
                                        asset.assetName(),
                                        asset.assetPath(),
                                        asset.lastModified(),
                                        asset.diagnostics().stream()
                                                .map(diagnostic ->
                                                        new AssetPackDiagnostic(
                                                                diagnostic.severity().name(),
                                                                diagnostic.message(),
                                                                diagnostic.blocking(),
                                                                "packer",
                                                                diagnostic.code(),
                                                                diagnostic.evidencePath(),
                                                                diagnostic.context()))
                                                .toList()))
                        .toList());
    }

    @Override
    public OperationHandle<AssetPackExecution> pack(ProjectReference project) {
        return access.submitManual(
                project.rootPath(), operations, "Pack project assets", () -> packNow(project));
    }

    private AssetPackExecution packNow(ProjectReference project) {
        var budget = preflight == null ? null : preflight.inspect(project);
        if (budget != null && !budget.buildAllowed())
            return new AssetPackExecution(
                    AssetOperationStatus.FAILED,
                    "Asset capacity validation rejected publication",
                    "assets.pa",
                    0,
                    0,
                    java.util.List.of(),
                    budget.diagnostics().stream().map(PackerAssetPacking::diagnostic).toList());
        PackCapacityContract contract = null; // Runtime packer enforces its own product contract.
        final var result =
                Objects.requireNonNull(execution, "Native pack execution is not configured")
                        .pack(
                                new PackWorkspaceRequest(
                                        context(project),
                                        null,
                                        contract,
                                        SoundBanks.MAX_DECODED_BYTES),
                                projectSetup.apply(project));
        return new AssetPackExecution(
                status(result.status()),
                result.summary(),
                result.result().canonicalArtifactName(),
                result.result().packedAssetCount(),
                result.result().elapsedMillis(),
                result.result().emittedArtifacts().stream()
                        .map(artifact ->
                                new AssetEmittedArtifact(
                                        artifact.label(),
                                        artifact.path(),
                                        artifact.canonical(),
                                        artifact.sizeBytes()))
                        .toList(),
                result.diagnostics().stream()
                        .map(d ->
                                new AssetPackDiagnostic(
                                        d.severity().name(),
                                        d.message(),
                                        d.blocking(),
                                        "packer",
                                        d.code(),
                                        d.evidencePath(),
                                        d.context()))
                        .toList());
    }

    private static AssetPackDiagnostic diagnostic(AssetBatches.Diagnostic d) {
        var facts = new java.util.LinkedHashMap<>(d.context());
        if (d.used() != null) facts.put("used", d.used());
        if (d.required() != null) facts.put("required", d.required());
        if (d.limit() != null) facts.put("limit", d.limit());
        return new AssetPackDiagnostic(
                d.severity(),
                d.message(),
                d.blocking(),
                d.producer(),
                d.code(),
                d.path() == null ? null : java.nio.file.Path.of(d.path()),
                facts);
    }

    private static PackerProjectContext context(ProjectReference project) {
        return new PackerProjectContext(project.name(), project.rootPath());
    }

    private static AssetOperationStatus status(PackerOperationStatus status) {
        return AssetOperationStatus.valueOf(status.name());
    }
}
