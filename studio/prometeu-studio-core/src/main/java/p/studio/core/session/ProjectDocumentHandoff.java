package p.studio.core.session;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import p.studio.api.automation.DocumentHandoff;
import p.studio.document.api.SaveResult;

/**
 * Transitional handoff. Remove when the document session owns automation handoff directly; the UI
 * must supply asynchronous approval of the named LF conversions.
 */
final class ProjectDocumentHandoff implements DocumentHandoff {
    private final Set<ProjectDocumentBinding> bindings;
    private final p.studio.document.impl.DefaultDocumentSession documents;
    private final Function<List<String>, CompletionStage<Boolean>> confirmConversion;

    ProjectDocumentHandoff(
            Set<ProjectDocumentBinding> bindings,
            p.studio.document.impl.DefaultDocumentSession documents,
            Function<List<String>, CompletionStage<Boolean>> confirmConversion) {
        this.bindings = bindings;
        this.documents = documents;
        this.confirmConversion = confirmConversion;
    }

    @Override
    public CompletionStage<Boolean> hasUnsavedChanges() {
        return CompletableFuture.completedFuture(
                bindings.stream()
                        .map(binding -> binding.textDocument().snapshot())
                        .anyMatch(state ->
                                !state.closed()
                                        && (state.dirty()
                                                || state.conflict()
                                                || state.uncertain()
                                                || state.recoveryError() != null)));
    }

    @Override
    public CompletionStage<Void> saveAll() {
        return saveAll(() -> false);
    }

    @Override
    public CompletionStage<Void> saveAll(BooleanSupplier cancelled) {
        var conversions =
                bindings.stream()
                        .map(binding -> binding.textDocument().snapshot())
                        .filter(state ->
                                !state.closed() && state.dirty() && state.conversionRequired())
                        .map(state -> state.key().path().toString())
                        .sorted()
                        .toList();
        CompletionStage<Boolean> approved =
                conversions.isEmpty()
                        ? CompletableFuture.completedFuture(true)
                        : confirmConversion.apply(conversions);
        return approved.thenCompose(allow -> {
            if (!allow || cancelled.getAsBoolean())
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Document handoff cancelled"));
            return CompletableFuture.runAsync(() -> saveApproved(conversions, cancelled));
        });
    }

    private void saveApproved(List<String> conversions, BooleanSupplier cancelled) {
        for (var binding : bindings) {
            var document = binding.textDocument();
            var state = document.snapshot();
            if (state.closed()) continue;
            if (state.conflict() || state.uncertain() || state.recoveryError() != null)
                throw new IllegalStateException("Document handoff requires attention");
            if (!state.dirty()) continue;
            if (cancelled.getAsBoolean())
                throw new IllegalStateException("Document handoff cancelled");
            boolean conversionApproved =
                    state.conversionRequired()
                            && conversions.contains(state.key().path().toString());
            try {
                var result = document.save(state.revision(), conversionApproved);
                if (result != SaveResult.SAVED && result != SaveResult.CLEAN)
                    throw new IllegalStateException(
                            "Document handoff requires attention: " + result);
                var after = document.snapshot();
                if (after.dirty()
                        || after.uncertain()
                        || after.conflict()
                        || after.recoveryError() != null)
                    throw new IllegalStateException(
                            "Document handoff could not confirm the saved state");
            } catch (java.io.IOException failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }
    }

    @Override
    public CompletionStage<Void> refreshFromDisk() {
        return documents
                .reconcileAll()
                .thenRun(() -> {
                    for (var binding : bindings) {
                        var state = binding.textDocument().snapshot();
                        if (!state.closed()
                                && (state.conflict()
                                        || state.uncertain()
                                        || state.recoveryError() != null))
                            throw new IllegalStateException(
                                    "Document reconciliation requires attention");
                    }
                });
    }
}
