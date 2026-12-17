package p.packer.testing;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerEmittedArtifactDTO;
import p.packer.dtos.PackerPackExecutionSummaryDTO;
import p.packer.messages.*;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Tests rejection by editorial preflight without invoking native packaging. */
public final class PackerPreflightTestSupport {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> ARTIFACTS = List.of("assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json");
    private PackerPreflightTestSupport() {}

    public static PackWorkspaceResult pack(PackerWorkspaceService workspace, PackWorkspaceRequest request) throws Exception {
        var validation = workspace.validatePackWorkspace(new ValidatePackWorkspaceRequest(request.project(), request.soundDecodedByteLimit()));
        if (validation.status() != PackerOperationStatus.SUCCESS || !validation.canPack()) {
            var diagnostics = validation.assets().stream().flatMap(asset -> asset.diagnostics().stream()).toList();
            return new PackWorkspaceResult(validation.status() == PackerOperationStatus.SUCCESS ? PackerOperationStatus.PARTIAL : validation.status(), validation.summary(),
                    new PackerPackExecutionSummaryDTO("assets.pa", 0, 0, List.of()), diagnostics);
        }
        throw new AssertionError("Expected preflight to reject the request");
    }
}
