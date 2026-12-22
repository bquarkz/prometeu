package p.studio.ui.javafx.code;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.editor.EditorHoverPopup;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.LanguageCatalog;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Coordinates a single hover request against a coherent project view. */
final class CodeHover implements AutoCloseable {
    private final AppearanceContext appearance;

    CodeHover(AppearanceContext appearance) {
        this.appearance = appearance;
    }

    private Executor executor;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private CodeHighlightContext context;
    private CodeHoverTarget active;
    private EditorHoverPopup popup;
    private AppearanceContext popupAppearance;
    private java.util.function.Consumer<String> documentation = value -> {};

    void documentation(java.util.function.Consumer<String> callback) {
        documentation = callback;
    }

    private AtomicBoolean cancelled = new AtomicBoolean();
    private long generation;

    void configure(Executor executor) {
        this.executor = executor;
    }

    void catalog(LanguageCatalog catalog) {
        dismiss();
        this.catalog = catalog;
    }

    void context(ProjectHighlightContext value) {
        dismiss();
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
        context = new CodeHighlightContext(value, () -> Platform.runLater(this::dismiss));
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

    private void cancel() {
        cancelled.set(true);
        generation++;
    }

    private void request(int offset, boolean explicit) {
        cancel();
        var target = active;
        var bridge = context;
        if (target == null || !target.allowed().getAsBoolean()) return;
        if (bridge == null || executor == null) {
            unavailable(explicit);
            return;
        }
        var document = target.document().get();
        String text = target.area().getText();
        if ((document == null && target.installed() == null)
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
        CompletableFuture.supplyAsync(
                        () -> {
                            var snapshot =
                                    document == null
                                            ? bridge.captureInstalled(
                                                    target.installed(), token::get)
                                            : bridge.capture(document, token::get);
                            if (snapshot.isEmpty()
                                    || token.get()
                                    || !snapshot.get().document().text().equals(text)) return null;
                            var captured = snapshot.orElseThrow();
                            var result =
                                    language.orElseThrow()
                                            .resolve(
                                                    new DeclarationSnapshot(
                                                            captured,
                                                            offset,
                                                            bridge.isComplete(captured)),
                                                    token::get);
                            if (!bridge.isCurrentOnDisk(captured, token::get)) return null;
                            return new CodeHoverResponse(captured, result);
                        },
                        executor)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (token.get()
                                    || requestGeneration != generation
                                    || active != target
                                    || context != bridge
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
                            if (!java.util.Objects.equals(document, latest)
                                    || (explicit && target.area().getCaretPosition() != offset)
                                    || !target.area().getText().equals(text)
                                    || !target.allowed().getAsBoolean()
                                    || !bridge.isCurrent(captured)) return;
                            if (!response.available()) {
                                unavailable(explicit);
                                return;
                            }
                            if (response.candidates().isEmpty()) {
                                if (!response.complete()) message(explicit, "code.hover.partial");
                                return;
                            }
                            var output =
                                    CodeHoverMarkdown.render(
                                            response,
                                            appearance.text("code.hover.alias"),
                                            appearance.text("code.hover.partial"),
                                            appearance.text("code.hover.module"));
                            if (explicit) documentation.accept(output.toString());
                            else popup.show(output.toString());
                        }));
    }

    private void unavailable(boolean explicit) {
        message(explicit, "code.hover.unavailable");
    }

    private void message(boolean explicit, String key) {
        if (explicit) documentation.accept(appearance.text(key));
    }

    @Override
    public void close() {
        if (popup != null) popup.close();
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
