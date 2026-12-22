package p.studio.language.internal;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.*;
import p.studio.language.api.*;

final class FrontendRenameLanguage implements RenameLanguage {
    private final FrontendRenameProvider provider;
    private final java.util.Optional<FrontendDiagnosticProvider> diagnostics;
    private final p.studio.language.spi.FrontendDiagnosticRunner runner;

    FrontendRenameLanguage(
            FrontendRenameProvider provider,
            java.util.Optional<FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner) {
        this.provider = java.util.Objects.requireNonNull(provider);
        this.diagnostics = java.util.Objects.requireNonNull(diagnostics);
        this.runner = java.util.Objects.requireNonNull(runner);
    }

    private RenameAnalysis checkDiagnostics(RenameSnapshot snapshot, BooleanSupplier cancelled) {
        if (snapshot.projectInputs().isEmpty()
                || diagnostics.isEmpty()
                || !snapshot.declaration().contextComplete())
            return new RenameAnalysis(
                    RenameStatus.INCOMPLETE,
                    List.of("Project analysis inputs are unavailable."),
                    List.of());
        var sources = snapshot.declaration().sources();
        var documents = new java.util.LinkedHashMap<java.nio.file.Path, HighlightSource>();
        for (var source : sources.sources()) documents.put(source.path(), source);
        documents.put(sources.document().path(), sources.document());
        for (var source : documents.values()) {
            if (!source.origin().equals("PROJECT")) continue;
            if (cancelled.getAsBoolean())
                return new RenameAnalysis(RenameStatus.CANCELLED, List.of(), List.of());
            var diagnosticSnapshot =
                    new DiagnosticSnapshot(
                            source,
                            List.copyOf(documents.values()),
                            sources.contextIdentity(),
                            true,
                            snapshot.projectInputs());
            var input =
                    new FrontendDiagnosticSnapshot(
                            FrontendHighlightLanguage.source(source),
                            documents.values().stream()
                                    .map(FrontendHighlightLanguage::source)
                                    .toList(),
                            sources.contextIdentity(),
                            true);
            var result =
                    runner.analyze(diagnostics.orElseThrow(), input, diagnosticSnapshot, cancelled);
            if (result.status() == FrontendDiagnosticStatus.CANCELLED || cancelled.getAsBoolean())
                return new RenameAnalysis(RenameStatus.CANCELLED, List.of(), List.of());
            if (result.status() != FrontendDiagnosticStatus.COMPLETE)
                return new RenameAnalysis(
                        RenameStatus.INCOMPLETE,
                        List.of(
                                "Project diagnostics are incomplete for "
                                        + source.path()
                                        + ": "
                                        + result.limitations()),
                        List.of());
            if (result.diagnostics().stream().anyMatch(d -> d.severity().equalsIgnoreCase("error")))
                return new RenameAnalysis(
                        RenameStatus.CONFLICT, List.of("Project contains errors."), List.of());
        }
        return null;
    }

    private RenameSnapshot applyToSnapshot(
            RenameSnapshot snapshot, java.util.List<FrontendCapturedRenameEdit> edits) {
        var original = snapshot.declaration().sources();
        var documents = new java.util.LinkedHashMap<java.nio.file.Path, HighlightSource>();
        for (var source : original.sources()) documents.put(source.path(), source);
        documents.put(original.document().path(), original.document());
        var grouped =
                new java.util.HashMap<
                        java.nio.file.Path, java.util.List<FrontendCapturedRenameEdit>>();
        for (var edit : edits)
            grouped.computeIfAbsent(edit.sourceKey(), key -> new java.util.ArrayList<>()).add(edit);
        for (var entry : grouped.entrySet()) {
            var source = documents.get(entry.getKey());
            if (source == null || source.readOnly())
                throw new IllegalArgumentException("Source is missing or read-only");
            var text = new StringBuilder(source.text());
            var sorted =
                    entry.getValue().stream()
                            .sorted(
                                    java.util.Comparator.comparingInt(
                                                    FrontendCapturedRenameEdit::startUtf16)
                                            .reversed())
                            .toList();
            int previous = text.length();
            for (var edit : sorted) {
                if (edit.endUtf16() > previous
                        || edit.endUtf16() > text.length()
                        || !text.substring(edit.startUtf16(), edit.endUtf16())
                                .equals(edit.expectedText()))
                    throw new IllegalArgumentException("Invalid or overlapping rename edits");
                text.replace(edit.startUtf16(), edit.endUtf16(), edit.replacementText());
                previous = edit.startUtf16();
            }
            documents.put(
                    entry.getKey(),
                    new HighlightSource(
                            source.path(),
                            text.toString(),
                            source.origin(),
                            source.name(),
                            source.languageId(),
                            source.readOnly(),
                            source.moduleProject(),
                            source.modulePath(),
                            source.role()));
        }
        var changed =
                new HighlightSnapshot(
                        documents.get(original.document().path()),
                        List.copyOf(documents.values()),
                        original.contextIdentity());
        return new RenameSnapshot(
                new DeclarationSnapshot(
                        changed,
                        Math.min(
                                snapshot.declaration().offsetUtf16(),
                                changed.document().text().length()),
                        snapshot.declaration().contextComplete()),
                snapshot.projectInputs());
    }

    private static FrontendDeclarationSnapshot convert(DeclarationSnapshot snapshot) {
        var sources = snapshot.sources();
        return new FrontendDeclarationSnapshot(
                new FrontendHighlightSnapshot(
                        FrontendHighlightLanguage.source(sources.document()),
                        sources.sources().stream().map(FrontendHighlightLanguage::source).toList(),
                        sources.contextIdentity()),
                snapshot.offsetUtf16(),
                snapshot.contextComplete());
    }

    private static DeclarationTarget target(FrontendDeclarationTarget t) {
        return new DeclarationTarget(
                t.sourceKey(),
                t.startUtf16(),
                t.endUtf16(),
                t.label(),
                DeclarationTargetKind.valueOf(t.kind().name()));
    }

    @Override
    public RenameIdentification identify(RenameSnapshot snapshot, BooleanSupplier cancelled) {
        try {
            if (cancelled.getAsBoolean())
                return new RenameIdentification(RenameStatus.CANCELLED, List.of());
            var result = provider.identify(convert(snapshot.declaration()), cancelled);
            if (cancelled.getAsBoolean())
                return new RenameIdentification(RenameStatus.CANCELLED, List.of());
            return new RenameIdentification(
                    RenameStatus.valueOf(result.status().name()),
                    result.candidates().stream().map(FrontendRenameLanguage::target).toList(),
                    result.occurrenceStart(),
                    result.occurrenceEnd());
        } catch (CancellationException ex) {
            return new RenameIdentification(RenameStatus.CANCELLED, List.of());
        } catch (RuntimeException ex) {
            return new RenameIdentification(RenameStatus.FAILED, List.of());
        }
    }

    @Override
    public RenameAnalysis analyze(
            RenameSnapshot snapshot,
            DeclarationTarget selected,
            String newName,
            BooleanSupplier cancelled) {
        try {
            if (cancelled.getAsBoolean())
                return new RenameAnalysis(RenameStatus.CANCELLED, List.of(), List.of());
            var preflight = checkDiagnostics(snapshot, cancelled);
            if (preflight != null) return preflight;
            var t =
                    new FrontendDeclarationTarget(
                            selected.sourceKey(),
                            selected.startUtf16(),
                            selected.endUtf16(),
                            selected.label(),
                            FrontendDeclarationTargetKind.valueOf(selected.kind().name()));
            var result = provider.analyze(convert(snapshot.declaration()), t, newName, cancelled);
            if (cancelled.getAsBoolean())
                return new RenameAnalysis(RenameStatus.CANCELLED, List.of(), List.of());
            if (result.status() == FrontendRenameStatus.COMPLETE) {
                var after = checkDiagnostics(applyToSnapshot(snapshot, result.edits()), cancelled);
                if (after != null) return after;
            }
            return new RenameAnalysis(
                    RenameStatus.valueOf(result.status().name()),
                    result.conflicts(),
                    result.edits().stream()
                            .map(e ->
                                    new RenameEdit(
                                            e.sourceKey(),
                                            e.startUtf16(),
                                            e.endUtf16(),
                                            e.expectedText(),
                                            e.replacementText()))
                            .toList());
        } catch (CancellationException ex) {
            return new RenameAnalysis(RenameStatus.CANCELLED, List.of(), List.of());
        } catch (RuntimeException ex) {
            return new RenameAnalysis(RenameStatus.FAILED, List.of(), List.of());
        }
    }
}
