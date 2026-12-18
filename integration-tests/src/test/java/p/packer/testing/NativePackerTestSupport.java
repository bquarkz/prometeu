package p.packer.testing;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerEmittedArtifactDTO;
import p.packer.dtos.PackerPackExecutionSummaryDTO;
import p.packer.messages.*;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;

/** Tests the native packaging boundary while retaining the editorial preflight. */
public final class NativePackerTestSupport {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> ARTIFACTS =
            List.of("assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json");

    private NativePackerTestSupport() {}

    public static PackWorkspaceResult pack(
            PackerWorkspaceService workspace, PackWorkspaceRequest request) throws Exception {
        var validation =
                workspace.validatePackWorkspace(
                        new ValidatePackWorkspaceRequest(
                                request.project(), request.soundDecodedByteLimit()));
        if (validation.status() != PackerOperationStatus.SUCCESS || !validation.canPack()) {
            var diagnostics =
                    validation.assets().stream()
                            .flatMap(asset -> asset.diagnostics().stream())
                            .toList();
            return new PackWorkspaceResult(
                    validation.status() == PackerOperationStatus.SUCCESS
                            ? PackerOperationStatus.PARTIAL
                            : validation.status(),
                    validation.summary(),
                    new PackerPackExecutionSummaryDTO("assets.pa", 0, 0, List.of()),
                    diagnostics);
        }
        String installation = System.getProperty("studio.test.runtimeInstall", "");
        if (installation.isBlank())
            throw new IllegalStateException(
                    "Supply -PstudioRuntimeInstall with the qualified native runtime installation");
        Path executable =
                Path.of(installation)
                        .resolve(
                                System.getProperty("os.name").startsWith("Windows")
                                        ? "prometeu.exe"
                                        : "prometeu");
        Path output =
                request.outputDirectory() == null
                        ? request.project().rootPath().resolve("build")
                        : request.outputDirectory();
        var command =
                new ArrayList<>(
                        List.of(
                                executable.toString(),
                                "pack",
                                "--project",
                                request.project().rootPath().toString(),
                                "--output",
                                output.toString()));
        if (request.capacity() != null) {
            var capacity = request.capacity();
            command.addAll(
                    List.of(
                            "--capacity-profile",
                            capacity.profileId(),
                            "--capacity-executable-sha256",
                            capacity.executableSha256()));
            new TreeMap<>(capacity.limits())
                    .forEach((type, limit) ->
                            command.addAll(List.of("--capacity-limit", type + "=" + limit)));
        }
        if (request.soundDecodedByteLimit() != null)
            command.addAll(
                    List.of(
                            "--sound-decoded-byte-limit",
                            request.soundDecodedByteLimit().toString()));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String response =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        var report = JSON.readTree(response);
        if (report == null || !report.isObject())
            throw new IllegalStateException("Invalid native pack report: " + response);
        var status = PackerOperationStatus.valueOf(report.path("status").asText());
        if ((exit == 0) != (status == PackerOperationStatus.SUCCESS))
            throw new IllegalStateException("Native pack exit/report mismatch: " + response);
        var diagnostics = new ArrayList<PackerDiagnosticDTO>();
        for (var item : report.path("diagnostics")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> facts =
                    item.path("context").isObject()
                            ? JSON.convertValue(item.path("context"), Map.class)
                            : Map.of();
            String evidence = item.path("evidencePath").asText("");
            diagnostics.add(
                    new PackerDiagnosticDTO(
                            PackerDiagnosticSeverity.valueOf(item.path("severity").asText("ERROR")),
                            PackerDiagnosticCategory.valueOf(item.path("category").asText("BUILD")),
                            item.path("message").asText(),
                            evidence.isBlank() ? null : Path.of(evidence),
                            item.path("blocking").asBoolean(true),
                            item.path("code").isTextual() ? item.path("code").asText() : null,
                            facts));
        }
        var artifacts = new ArrayList<PackerEmittedArtifactDTO>();
        if (status == PackerOperationStatus.SUCCESS)
            for (String name : ARTIFACTS) {
                Path path = output.resolve(name);
                artifacts.add(
                        new PackerEmittedArtifactDTO(
                                name, path, name.equals("assets.pa"), Files.size(path)));
            }
        return new PackWorkspaceResult(
                status,
                report.path("summary").asText(),
                new PackerPackExecutionSummaryDTO(
                        "assets.pa", report.path("packedAssetCount").asInt(), 0, artifacts),
                diagnostics);
    }
}
