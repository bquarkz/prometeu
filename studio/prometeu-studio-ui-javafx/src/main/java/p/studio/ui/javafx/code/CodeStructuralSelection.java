package p.studio.ui.javafx.code;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import p.studio.api.project.ProjectSourceReader.InstalledSource;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.StructuralSelectionLanguage;
import p.studio.language.api.StructuralSelectionRange;
import p.studio.language.api.StructureDocument;
import p.studio.language.api.StructureResult;
import p.studio.language.api.StructureStatus;
import p.studio.ui.javafx.code.CodeSelectionRanges.Selection;

final class CodeStructuralSelection implements AutoCloseable {
    record Input(CodeDocumentSymbols.Input source, StudioEditorArea area) {
        Selection selection() {
            return new Selection(area.getAnchor(), area.getCaretPosition());
        }

        boolean consultSource() {
            return source.revision() != null && source.revision().bound()
                    || source.source() instanceof InstalledSource;
        }
    }

    private record Response(
            HighlightSnapshot snapshot, StructureResult<StructuralSelectionRange> result) {}

    private static final class Trail {
        final Input input;
        final CodeHighlightContext bridge;
        final long generation;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final ArrayDeque<Selection> previous = new ArrayDeque<>();
        HighlightSnapshot snapshot;
        Selection current;
        List<StructuralSelectionRange> chain;
        int next;
        int pendingExpansions = 1;

        Trail(Input input, CodeHighlightContext bridge) {
            this.input = input;
            this.bridge = bridge;
            generation = bridge == null ? 0 : bridge.generation();
            current = input.selection();
        }
    }

    private final Supplier<Input> source;
    private final ReadOnlyBooleanWrapper canShrink = new ReadOnlyBooleanWrapper();
    private CodeHighlightContext context;
    private LanguageCatalog catalog;
    private Executor executor;
    private Trail trail;
    private boolean applying;

    CodeStructuralSelection(Supplier<Input> source) {
        this.source = source;
    }

    ReadOnlyBooleanProperty canShrinkProperty() {
        return canShrink.getReadOnlyProperty();
    }

    void context(ProjectHighlightContext next) {
        invalidate();
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
                // The bridge invalidates all captures before removing the observation.
            }
        }
        context =
                next == null
                        ? null
                        : new CodeHighlightContext(next, () -> Platform.runLater(this::changed));
    }

    void catalog(LanguageCatalog next) {
        if (next != catalog) invalidate();
        catalog = next;
    }

    void executor(Executor next) {
        if (next != executor) invalidate();
        executor = next;
    }

    void changed() {
        if (!applying && trail != null && !current(trail)) invalidate();
    }

    void invalidate() {
        if (trail != null) trail.cancelled.set(true);
        trail = null;
        canShrink.set(false);
    }

    void expand() {
        changed();
        if (trail != null) {
            if (trail.chain != null) advance(trail);
            else if (trail.pendingExpansions < Integer.MAX_VALUE) trail.pendingExpansions++;
            return;
        }
        var input = source.get();
        if (input == null || input.source().document().text().isEmpty()) return;
        var request = new Trail(input, context);
        trail = request;
        var language =
                catalog == null
                        ? null
                        : catalog.find(input.source().language())
                                .flatMap(LanguageProvider::structuralSelection)
                                .orElse(null);
        if (language == null || executor == null || input.consultSource() && context == null) {
            complete(request, null);
            return;
        }
        try {
            CompletableFuture.supplyAsync(() -> analyze(request, language), executor)
                    .whenComplete((response, failure) ->
                            Platform.runLater(() -> complete(request, response)));
        } catch (RejectedExecutionException ignored) {
            complete(request, null);
        }
    }

    void shrink() {
        changed();
        var active = trail;
        if (active == null) return;
        if (active.chain == null) {
            invalidate();
            return;
        }
        if (active.previous.isEmpty()) return;
        active.next--;
        apply(active, active.previous.removeLast());
    }

    private Response analyze(Trail request, StructuralSelectionLanguage language) {
        if (request.cancelled.get()) return null;
        var input = request.input;
        var document = input.source().document();
        HighlightSnapshot snapshot = null;
        if (input.consultSource()) {
            var revision = input.source().revision();
            var captured =
                    revision == null
                            ? request.bridge.captureInstalled(
                                    input.source().source(), request.cancelled::get)
                            : request.bridge.capture(revision, request.cancelled::get);
            if (captured.isEmpty()) return null;
            snapshot = captured.orElseThrow();
            var capturedSource = snapshot.document();
            String text =
                    revision == null
                            ? capturedSource.text().replace("\r\n", "\n").replace('\r', '\n')
                            : capturedSource.text();
            if (!text.equals(document.text())) return null;
            document =
                    new StructureDocument(
                            capturedSource.path(),
                            text,
                            capturedSource.origin(),
                            capturedSource.role() == HighlightSourceRole.MODULE_SURFACE);
        }
        var selection = request.current;
        StructureResult<StructuralSelectionRange> result;
        try {
            result =
                    language.analyze(
                            document,
                            selection.anchor(),
                            selection.caret(),
                            request.cancelled::get);
        } catch (RuntimeException failure) {
            if (request.cancelled.get()) return null;
            result = new StructureResult<>(StructureStatus.FAILED, List.of());
        }
        if (snapshot != null && !request.bridge.isCurrentOnDisk(snapshot, request.cancelled::get))
            return new Response(snapshot, null);
        return new Response(snapshot, result);
    }

    private void complete(Trail request, Response response) {
        if (trail != request) return;
        request.snapshot = response == null ? null : response.snapshot();
        if (!current(request) || response != null && response.result() == null) {
            invalidate();
            return;
        }
        var result = response == null ? null : response.result();
        boolean structured =
                result != null
                        && (result.status() == StructureStatus.COMPLETE
                                || result.status() == StructureStatus.PARTIAL);
        request.chain =
                CodeSelectionRanges.chain(
                        request.input.source().document().text(),
                        request.current,
                        structured ? result.items() : List.of(),
                        structured);
        int expansions = Math.min(request.pendingExpansions, request.chain.size());
        for (int i = 0; i < expansions && current(request); i++) advance(request);
    }

    private void advance(Trail active) {
        if (active.next >= active.chain.size()) return;
        active.previous.addLast(active.current);
        apply(active, active.current.expand(active.chain.get(active.next++)));
    }

    private void apply(Trail active, Selection selection) {
        var area = active.input.area();
        Runnable select =
                () -> {
                    applying = true;
                    try {
                        area.revealFold(selection.anchor(), selection.caret());
                        area.selectRange(selection.anchor(), selection.caret());
                        area.requestFollowCaret();
                    } finally {
                        applying = false;
                    }
                };
        if (active.bridge == null) select.run();
        else if (!active.bridge.runIfGenerationCurrent(active.generation, select)) {
            invalidate();
            return;
        }
        active.current = selection;
        if (!current(active)) invalidate();
        else canShrink.set(!active.previous.isEmpty());
    }

    private boolean current(Trail request) {
        return !request.cancelled.get()
                && request.bridge == context
                && Objects.equals(request.input, source.get())
                && request.current.equals(request.input.selection())
                && (context == null || context.isGenerationCurrent(request.generation))
                && (request.snapshot == null || context.isCurrent(request.snapshot));
    }

    @Override
    public void close() {
        context(null);
    }
}
