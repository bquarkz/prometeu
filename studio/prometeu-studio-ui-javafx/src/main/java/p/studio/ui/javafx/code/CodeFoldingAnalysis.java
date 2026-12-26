package p.studio.ui.javafx.code;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.util.Duration;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.FoldingRegion;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.StructureDocument;
import p.studio.language.api.StructureResult;
import p.studio.language.api.StructureStatus;

/** Schedules folding analysis for the active view and guards publication and actions. */
final class CodeFoldingAnalysis implements AutoCloseable {
    record Input(
            CodeFolding folding,
            ProjectSourceReader.Request source,
            ProjectDocuments.Document revision,
            String language,
            StructureDocument document,
            boolean manual) {
        boolean consultSource() {
            return revision != null && revision.bound()
                    || source instanceof ProjectSourceReader.InstalledSource;
        }
    }

    private record SourceIdentity(
            Object scope, ProjectSourceReader.Request request, String language, Object binding) {}

    private record RenderedRevision(
            Input input, Object scope, long generation, long authorityEpoch) {}

    private record Response(HighlightSnapshot snapshot, StructureResult<FoldingRegion> result) {}

    private final Supplier<Input> source;
    private final PauseTransition debounce = new PauseTransition(Duration.millis(120));
    private CodeHighlightContext context;
    private LanguageCatalog catalog;
    private Executor executor;
    private Input active;
    private AtomicBoolean cancelled = new AtomicBoolean(true);
    private boolean closed;
    private Object scope = new Object();
    private Boolean manual;
    private long authorityEpoch;

    CodeFoldingAnalysis(Supplier<Input> source) {
        this.source = source;
        debounce.setOnFinished(ignored -> start());
    }

    void context(ProjectHighlightContext next) {
        reset(false);
        scope = new Object();
        closeContext();
        if (next != null) {
            context =
                    new CodeHighlightContext(
                            next,
                            () ->
                                    Platform.runLater(() -> {
                                        if (closed) return;
                                        reset(true);
                                        refresh();
                                    }));
        }
        refresh();
    }

    void catalog(LanguageCatalog next) {
        if (catalog == next) return;
        reset(false);
        scope = new Object();
        catalog = next;
        refresh();
    }

    void executor(Executor next) {
        if (executor == next) return;
        reset(true);
        executor = next;
        refresh();
    }

    void refresh() {
        var next = closed ? null : source.get();
        if (Objects.equals(active, next)) return;
        reset(true);
        if (next != null) {
            next.folding()
                    .source(
                            new SourceIdentity(
                                    scope,
                                    next.source(),
                                    next.language(),
                                    next.revision() == null ? null : next.revision().binding()));
        }
        if (next != null && !Objects.equals(manual, next.manual())) {
            manual = next.manual();
            authorityEpoch++;
        }
        active = next;
        if (active != null
                && executor != null
                && catalog != null
                && (!active.consultSource() || context != null)
                && catalog.find(active.language())
                        .flatMap(language -> language.folding())
                        .isPresent()) {
            debounce.playFromStart();
        }
    }

    private CodeFolding activeFolding() {
        return active == null ? null : active.folding();
    }

    void edited(CodeFolding folding) {
        if (activeFolding() == folding) reset(true);
        else folding.invalidate(true);
        folding.edited();
    }

    private void reset(boolean preserve) {
        debounce.stop();
        cancelled.set(true);
        var previous = active;
        active = null;
        if (previous != null) previous.folding().invalidate(preserve);
    }

    private void start() {
        var input = active;
        if (input == null || !input.equals(source.get())) return;
        var bridge = context;
        var language =
                catalog.find(input.language()).flatMap(provider -> provider.folding()).orElse(null);
        if (language == null) return;
        var token = new AtomicBoolean();
        cancelled = token;
        long generation = bridge == null ? 0 : bridge.generation();
        var revision = new RenderedRevision(input, scope, generation, authorityEpoch);
        try {
            CompletableFuture.supplyAsync(
                            () -> {
                                if (!input.consultSource())
                                    return new Response(
                                            null, language.analyze(input.document(), token::get));
                                var captured =
                                        input.revision() == null
                                                ? bridge.captureInstalled(
                                                        input.source(), token::get)
                                                : bridge.capture(input.revision(), token::get);
                                if (captured.isEmpty() || token.get()) return null;
                                var snapshot = captured.orElseThrow();
                                var document = snapshot.document();
                                // Installed text has the same line-ending normalization as the
                                // editor view.
                                String text =
                                        input.revision() == null
                                                ? document.text()
                                                        .replace("\r\n", "\n")
                                                        .replace('\r', '\n')
                                                : document.text();
                                if (!text.equals(input.document().text())) return null;
                                var result =
                                        language.analyze(
                                                new StructureDocument(
                                                        document.path(),
                                                        text,
                                                        document.origin(),
                                                        document.role()
                                                                == HighlightSourceRole
                                                                        .MODULE_SURFACE),
                                                token::get);
                                if (token.get() || !bridge.isCurrentOnDisk(snapshot, token::get))
                                    return null;
                                return new Response(snapshot, result);
                            },
                            executor)
                    .whenComplete((response, failure) ->
                            Platform.runLater(() -> {
                                if (failure != null || response == null) return;
                                if (response.result().status() != StructureStatus.COMPLETE
                                        && response.result().status() != StructureStatus.PARTIAL)
                                    return;
                                if (current(
                                        input, token, bridge, generation, response.snapshot())) {
                                    input.folding()
                                            .publish(
                                                    response.result().items(),
                                                    revision,
                                                    () ->
                                                            current(
                                                                    input,
                                                                    token,
                                                                    bridge,
                                                                    generation,
                                                                    response.snapshot()));
                                }
                            }));
        } catch (RejectedExecutionException ignored) {
            // The workspace executor may have shut down while the debounce was pending.
        }
    }

    private boolean current(
            Input input,
            AtomicBoolean token,
            CodeHighlightContext bridge,
            long generation,
            HighlightSnapshot snapshot) {
        return !closed
                && !token.get()
                && cancelled == token
                && active == input
                && context == bridge
                && input.equals(source.get())
                && (bridge == null || bridge.isGenerationCurrent(generation))
                && (snapshot == null || bridge.isCurrent(snapshot));
    }

    private void closeContext() {
        if (context == null) return;
        try {
            context.close();
        } catch (Exception ignored) {
            // The bridge invalidates all captures before removing the observation.
        }
        context = null;
    }

    @Override
    public void close() {
        closed = true;
        reset(false);
        closeContext();
    }
}
