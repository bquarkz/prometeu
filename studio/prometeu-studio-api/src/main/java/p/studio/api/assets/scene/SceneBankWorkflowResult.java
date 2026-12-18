package p.studio.api.assets.scene;

import java.util.List;
import java.util.Objects;
import p.studio.api.assets.AssetDiagnostic;
import p.studio.api.assets.workspace.AssetWorkspaceSceneBankValidation;

public record SceneBankWorkflowResult(
        boolean success,
        String message,
        AssetWorkspaceSceneBankValidation validation,
        List<AssetDiagnostic> diagnostics) {

    public SceneBankWorkflowResult {
        message = Objects.requireNonNullElse(message, "");
        validation =
                Objects.requireNonNullElse(
                        validation, AssetWorkspaceSceneBankValidation.NOT_APPLICABLE);
        diagnostics = List.copyOf(Objects.requireNonNullElse(diagnostics, List.of()));
    }
}
