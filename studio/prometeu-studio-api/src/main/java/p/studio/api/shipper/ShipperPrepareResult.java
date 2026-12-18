package p.studio.api.shipper;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.diagnostic.DiagnosticValues;
import p.studio.api.diagnostic.StudioDiagnostic;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.values.ValueMaps;

public record ShipperPrepareResult(
        ShipperPreparationStatus status,
        List<ShipperLogEntry> logs,
        Path manifestPath,
        List<Path> emittedArtifacts,
        List<String> diagnostics,
        List<StudioDiagnostic> issues,
        Map<String, Object> summary,
        Map<String, Object> context,
        ExecutionSources executionSources) {
    public ShipperPrepareResult(
            ShipperPreparationStatus status,
            List<ShipperLogEntry> logs,
            Path manifestPath,
            List<Path> emittedArtifacts,
            List<String> diagnostics,
            List<StudioDiagnostic> issues,
            Map<String, Object> summary,
            Map<String, Object> context) {
        this(
                status,
                logs,
                manifestPath,
                emittedArtifacts,
                diagnostics,
                issues,
                summary,
                context,
                ExecutionSources.EMPTY);
    }

    public ShipperPrepareResult(
            ShipperPreparationStatus status,
            List<ShipperLogEntry> logs,
            Path manifestPath,
            List<Path> emittedArtifacts,
            List<String> diagnostics) {
        this(
                status,
                logs,
                manifestPath,
                emittedArtifacts,
                diagnostics,
                List.of(),
                DiagnosticValues.legacySummary("build"),
                Map.of());
    }

    public ShipperPrepareResult {
        Objects.requireNonNull(status, "status");
        logs = List.copyOf(Objects.requireNonNull(logs, "logs"));
        manifestPath = manifestPath == null ? null : manifestPath.toAbsolutePath().normalize();
        emittedArtifacts =
                List.copyOf(Objects.requireNonNull(emittedArtifacts, "emittedArtifacts"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        issues = List.copyOf(issues);
        summary = ValueMaps.object(summary);
        context = ValueMaps.object(context);
        Objects.requireNonNull(executionSources);
    }

    public Map<String, Object> diagnosticView() {
        return ValueMaps.fields(
                "issues",
                issues.stream().map(StudioDiagnostic::toMap).toList(),
                "summary",
                summary,
                "context",
                context);
    }

    public ShipperPrepareResult withContext(Map<String, Object> additions) {
        var merged = new LinkedHashMap<>(context);
        merged.putAll(additions);
        return new ShipperPrepareResult(
                status,
                logs,
                manifestPath,
                emittedArtifacts,
                diagnostics,
                issues,
                summary,
                merged,
                executionSources);
    }

    public ShipperPrepareResult withExecutionSources(ExecutionSources sources) {
        return new ShipperPrepareResult(
                status,
                logs,
                manifestPath,
                emittedArtifacts,
                diagnostics,
                issues,
                summary,
                context,
                sources);
    }

    public ShipperPrepareResult asCancelled() {
        var cancelled = new LinkedHashMap<>(summary);
        cancelled.put("validationStatus", "cancelled");
        return new ShipperPrepareResult(
                ShipperPreparationStatus.CANCELLED,
                logs,
                null,
                List.of(),
                diagnostics,
                issues,
                cancelled,
                context);
    }

    public boolean success() {
        return status == ShipperPreparationStatus.SUCCESS;
    }

    public static ShipperPrepareResult failed(
            List<ShipperLogEntry> logs, List<String> diagnostics) {
        return new ShipperPrepareResult(
                ShipperPreparationStatus.FAILED, logs, null, List.of(), diagnostics);
    }
}
