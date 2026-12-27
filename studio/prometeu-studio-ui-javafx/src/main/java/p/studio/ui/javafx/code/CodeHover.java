package p.studio.ui.javafx.code;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HoverLanguage;
import p.studio.language.api.LanguageCatalog;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.PresentationSettings;

/** Coordinates a single hover request against a coherent project view. */
final class CodeHover implements AutoCloseable {
    private final AppearanceContext appearance;

    CodeHover(AppearanceContext appearance) {
        this.appearance = appearance;
        appearance.settingsProperty().addListener(languageListener);
    }

    private final ChangeListener<PresentationSettings> languageListener =
            (property, before, after) -> {
                if (before.language() != after.language()) invalidateDocumentation();
            };
    private Executor executor;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private CodeHighlightContext context;
    private CodeHoverTarget active;
    private EditorHoverPopup popup;
    private AppearanceContext popupAppearance;
    private java.util.function.Consumer<String> documentation = value -> {};
    private final CodeSourceObservation documentationObservation =
            new CodeSourceObservation(Platform::runLater);
    private final CodeSourceObservation popupObservation =
            new CodeSourceObservation(Platform::runLater);
    private Runnable documentationInvalidated = () -> {};

    void documentation(java.util.function.Consumer<String> callback) {
        documentation = callback;
    }

    void onDocumentationInvalidated(Runnable callback) {
        documentationInvalidated = callback;
    }

    private AtomicBoolean cancelled = new AtomicBoolean();
    private long generation;
    private long contextEpoch;

    void configure(Executor executor) {
        this.executor = executor;
    }

    void catalog(LanguageCatalog catalog) {
        invalidateDocumentation();
        this.catalog = catalog;
    }

    void context(ProjectHighlightContext value) {
        invalidateDocumentation();
        long epoch = ++contextEpoch;
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
        context =
                new CodeHighlightContext(
                        value,
                        () ->
                                Platform.runLater(() -> {
                                    if (contextEpoch == epoch) invalidateDocumentation();
                                }));
    }

    void activate(CodeHoverTarget target) {
        if (active == target) return;
        if (popup != null) popup.close();
        if (popupAppearance != null) popupAppearance.close();
        popupAppearance = null;
        active = target;
        popup =
                target == null
                        ? null
                        : new EditorHoverPopup(target.area(), this::request, this::cancel);
        if (popup != null) {
            popup.accessibleText(appearance.text("code.hover.title"));
            popup.renderer(p.studio.ui.javafx.components.MarkdownView::create);
            popupAppearance = appearance.child();
            popupAppearance.attach(popup.content());
        }
    }

    void dismiss() {
        if (popup != null) popup.cancel();
        else cancel();
    }

    private void invalidateDocumentation() {
        dismiss();
        expireDocumentation();
    }

    private void expireDocumentation() {
        documentationObservation.close();
        documentationInvalidated.run();
    }

    private void cancel() {
        popupObservation.close();
        cancelled.set(true);
        generation++;
    }

    private void request(int offset, boolean explicit) {
        cancel();
        var target = active;
        var bridge = context;
        if (target == null || !target.consultationAllowed().getAsBoolean()) return;
        if (bridge == null || executor == null) {
            unavailable(explicit);
            return;
        }
        var document = target.document().get();
        String text = target.area().getText();
        if ((document == null && target.request() == null)
                || (document != null && (!document.available() || !text.equals(document.text())))
                || !CodeEditorTarget.characterBoundary(text, offset)) return;
        var language = catalog.find(target.language()).flatMap(p -> p.hover());
        if (language.isEmpty()) {
            unavailable(explicit);
            return;
        }
        var token = new AtomicBoolean();
        cancelled = token;
        long requestGeneration = generation;
        long sourceGeneration = bridge.generation();
        Locale locale = appearance.settings().language().locale();
        CompletableFuture.supplyAsync(
                        () -> {
                            var snapshot =
                                    document == null
                                            ? bridge.captureHover(target.request(), token::get)
                                            : bridge.captureHover(document, token::get);
                            return snapshot.isEmpty()
                                    ? null
                                    : resolve(
                                            bridge,
                                            snapshot.orElseThrow(),
                                            language.orElseThrow(),
                                            text,
                                            offset,
                                            locale,
                                            token::get);
                        },
                        executor)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (token.get()
                                    || requestGeneration != generation
                                    || active != target
                                    || context != bridge
                                    || !appearance.settings().language().locale().equals(locale)
                                    || !bridge.isGenerationCurrent(sourceGeneration)
                                    || popup == null) return;
                            if (failure != null) {
                                message(explicit, "code.hover.failed");
                                return;
                            }
                            if (result == null) {
                                unavailable(explicit);
                                return;
                            }
                            var latest = target.document().get();
                            var captured = result.snapshot();
                            var response = result.result();
                            if (!Objects.equals(document, latest)
                                    || (explicit && target.area().getCaretPosition() != offset)
                                    || !target.area().getText().equals(text)
                                    || !target.consultationAllowed().getAsBoolean()
                                    || !bridge.isCurrent(captured)) return;
                            if (!response.available()) {
                                unavailable(explicit);
                                return;
                            }
                            if (response.candidates().isEmpty()) return;
                            var output =
                                    CodeHoverMarkdown.render(
                                            response,
                                            appearance.text("code.hover.alias"),
                                            appearance.text("code.hover.module"),
                                            appearance.text("code.hover.noDocumentation"),
                                            appearance.text("code.hover.documentationUnverified"));
                            bridge.runIfGenerationCurrent(
                                    sourceGeneration,
                                    () -> {
                                        if (explicit) {
                                            expireDocumentation();
                                            documentation.accept(output);
                                            documentationObservation.watch(
                                                    changed ->
                                                            bridge.observeDependencySources(
                                                                    captured, changed),
                                                    this::expireDocumentation);
                                        } else {
                                            popup.show(output);
                                            if (popup.isShowing()) {
                                                popupObservation.watch(
                                                        changed ->
                                                                bridge.observeDependencySources(
                                                                        captured, changed),
                                                        this::dismiss);
                                            }
                                        }
                                    });
                        }));
    }

    static CodeHoverResponse resolve(
            CodeHighlightContext bridge,
            HighlightSnapshot snapshot,
            HoverLanguage language,
            String text,
            int offset,
            Locale locale,
            BooleanSupplier cancelled) {
        String raw = snapshot.document().text();
        if (cancelled.getAsBoolean() || !text.equals(CodeConsultationInput.normalize(raw)))
            return null;
        int rawOffset = CodeConsultationInput.rawOffset(raw, offset);
        if (rawOffset < 0) return null;
        var resources = bridge.hoverDocumentation(snapshot);
        if (resources.isEmpty() || cancelled.getAsBoolean()) return null;
        var result =
                language.resolve(
                        new DeclarationSnapshot(snapshot, rawOffset, bridge.isComplete(snapshot)),
                        resources.orElseThrow(),
                        locale,
                        cancelled);
        return cancelled.getAsBoolean() || !bridge.isCurrentOnDisk(snapshot, cancelled)
                ? null
                : new CodeHoverResponse(snapshot, result);
    }

    private void unavailable(boolean explicit) {
        message(explicit, "code.hover.unavailable");
    }

    private void message(boolean explicit, String key) {
        if (explicit) {
            expireDocumentation();
            documentation.accept(appearance.text(key));
        }
    }

    @Override
    public void close() {
        contextEpoch++;
        documentationObservation.close();
        appearance.settingsProperty().removeListener(languageListener);
        if (popup != null) popup.close();
        else cancel();
        popup = null;
        if (popupAppearance != null) popupAppearance.close();
        popupAppearance = null;
        active = null;
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
        context = null;
    }
}
