package p.studio.ui.javafx.code;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.beans.value.ChangeListener;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.SignatureHelpReason;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Coordinates signature help for the active editor and its current source capture. */
final class CodeSignatureHelp implements AutoCloseable {
    private final AppearanceContext appearance;
    private Executor executor;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private CodeHighlightContext context;
    private long contextEpoch;
    private p.studio.language.api.HighlightSnapshot acceptedSnapshot;
    private CodeHoverTarget active;
    private final Popup popup = new Popup();
    private final Label label = new Label();
    private final VBox entries = new VBox(4);
    private final ScrollPane scroll = new ScrollPane(entries);
    private final VBox root = new VBox(scroll);
    private final CodeSignatureHelpState state = new CodeSignatureHelpState();
    private final javafx.animation.PauseTransition unavailableDelay =
            new javafx.animation.PauseTransition(javafx.util.Duration.seconds(3));
    private boolean waitingForContext;
    private SignatureHelpReason waitingReason = SignatureHelpReason.UPDATE;
    private SignatureHelpReason intentReason = SignatureHelpReason.UPDATE;
    private SignatureHelpReason queuedReason = SignatureHelpReason.UPDATE;
    private CodeHoverTarget explicitTarget;
    private p.studio.api.session.ProjectDocuments.Document explicitDocument;
    private String explicitText;
    private int explicitOffset;
    private long requestContextGeneration = -1;
    private boolean updateQueued;
    private long updateTicket;
    private boolean tracking;
    private java.util.function.Supplier<javafx.geometry.Rectangle2D> completionBounds = () -> null;
    private boolean repositionQueued;
    private boolean renderedCurrent;
    private long session;
    private final InvalidationListener caretBoundsListener = ignored -> popupGeometryChanged();
    private final ChangeListener<Boolean> focusListener =
            (obs, old, focused) -> {
                if (!focused) dismiss();
            };
    private final ChangeListener<Number> caretListener =
            (obs, old, value) -> {
                if (old.intValue() != value.intValue()) {
                    intentReason = SignatureHelpReason.UPDATE;
                    waitingReason = SignatureHelpReason.UPDATE;
                    if (updateQueued) queuedReason = SignatureHelpReason.UPDATE;
                    invalidate();
                }
                var target = active;
                long currentSession = session;
                Platform.runLater(() -> {
                    if (target == null || active != target || session != currentSession) return;
                    if (tracking) schedule(SignatureHelpReason.UPDATE);
                    else if (state.resumeOnCaretMove(target.area().getCaretPosition())) {
                        tracking = true;
                        schedule(SignatureHelpReason.UPDATE);
                    } else if (popup.isShowing()) dismiss();
                });
            };
    private final javafx.event.EventHandler<KeyEvent> typed =
            event -> {
                if (active == null) return;
                var language = catalog.find(active.language()).flatMap(p -> p.signatureHelp());
                if (language.isPresent()
                        && (language.get().triggerCharacters().contains(event.getCharacter())
                                || (tracking
                                        && language.get()
                                                .retriggerCharacters()
                                                .contains(event.getCharacter())))) {
                    var reason =
                            tracking ? SignatureHelpReason.UPDATE : SignatureHelpReason.AUTOMATIC;
                    tracking = true;
                    intentReason = reason;
                    schedule(reason);
                }
            };
    private final javafx.event.EventHandler<KeyEvent> pressed =
            event -> {
                if (event.getCode() == KeyCode.ESCAPE && (tracking || popup.isShowing())) {
                    dismiss();
                    event.consume();
                } else if (event.getCode() == KeyCode.SPACE
                        && event.isShortcutDown()
                        && event.isShiftDown()) {
                    session++;
                    updateQueued = false;
                    updateTicket++;
                    stopWaitingForContext();
                    intentReason = SignatureHelpReason.EXPLICIT;
                    explicitTarget = active;
                    explicitDocument = active == null ? null : active.document().get();
                    explicitText = active == null ? null : active.area().getText();
                    explicitOffset = active == null ? -1 : active.area().getCaretPosition();
                    tracking = true;
                    request(SignatureHelpReason.EXPLICIT);
                    event.consume();
                }
            };

    CodeSignatureHelp(AppearanceContext appearance) {
        this.appearance = appearance.child();
        unavailableDelay.setOnFinished(ignored -> {
            if (waitingReason == SignatureHelpReason.EXPLICIT && !explicitIntentCurrent())
                waitingReason = SignatureHelpReason.UPDATE;
            if (waitingForContext && active != null)
                feedback(active, waitingReason, "code.signature.unavailable");
        });
        javafx.beans.value.ChangeListener<p.studio.ui.javafx.appearance.PresentationSettings>
                languageListener =
                        (observable, before, after) -> {
                            if (before.language() != after.language()) dismiss();
                        };
        this.appearance.settingsProperty().addListener(languageListener);
        this.appearance.onClose(
                () -> this.appearance.settingsProperty().removeListener(languageListener));
        label.getStyleClass().add("code-signature-item");
        label.setWrapText(true);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, javafx.scene.layout.Priority.ALWAYS);
        scroll.setMinWidth(0);
        scroll.setMinHeight(0);
        root.setMinWidth(0);
        root.setMinHeight(0);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("code-signature-scroll");
        root.getStyleClass().add("code-language-tooltip");
        root.setId("editor-signature-help");
        this.appearance.attach(root);
        popup.getContent().add(root);
        popup.setAutoHide(false);
        popup.setAutoFix(false);
        popup.setHideOnEscape(false);
        popup.widthProperty().addListener(ignored -> popupSizeChanged());
        popup.heightProperty().addListener(ignored -> popupSizeChanged());
    }

    void completionBounds(java.util.function.Supplier<javafx.geometry.Rectangle2D> bounds) {
        completionBounds = java.util.Objects.requireNonNull(bounds);
    }

    void popupGeometryChanged() {
        if (repositionQueued) return;
        repositionQueued = true;
        Platform.runLater(() -> {
            repositionQueued = false;
            if (!renderedCurrent || active == null) return;
            if (popup.isShowing()) position(active);
            else if (tracking) showContent(active);
        });
    }

    private void popupSizeChanged() {
        if (!popup.isShowing()) return;
        popupGeometryChanged();
    }

    void configure(Executor executor) {
        this.executor = executor;
    }

    void catalog(LanguageCatalog value) {
        dismiss();
        catalog = value;
    }

    void context(ProjectHighlightContext value) {
        dismiss();
        closeContext();
        state.resetContext();
        long epoch = ++contextEpoch;
        context =
                new CodeHighlightContext(
                        value, () -> Platform.runLater(() -> contextChanged(epoch)));
    }

    private void contextChanged(long epoch) {
        if (epoch != contextEpoch || context == null) return;
        var target = active;
        if (target == null || !target.allowed().getAsBoolean()) {
            dismiss();
            return;
        }
        if (intentReason == SignatureHelpReason.EXPLICIT && !explicitIntentCurrent()) {
            intentReason = SignatureHelpReason.UPDATE;
            waitingReason = SignatureHelpReason.UPDATE;
            if (updateQueued) queuedReason = SignatureHelpReason.UPDATE;
        }
        long generation = context.generation();
        boolean acceptedCurrent = acceptedSnapshot != null && context.isCurrent(acceptedSnapshot);
        if (context.generation() != generation) {
            Platform.runLater(() -> contextChanged(epoch));
            return;
        }
        if (!state.contextChanged(generation, acceptedCurrent, requestContextGeneration)) return;
        invalidate();
        if (tracking)
            schedule(
                    intentReason == SignatureHelpReason.EXPLICIT
                            ? intentReason
                            : SignatureHelpReason.UPDATE);
    }

    private boolean explicitIntentCurrent() {
        return explicitTarget != null
                && active == explicitTarget
                && java.util.Objects.equals(explicitDocument, active.document().get())
                && java.util.Objects.equals(explicitText, active.area().getText())
                && explicitOffset == active.area().getCaretPosition();
    }

    void activate(CodeHoverTarget target) {
        if (active == target) return;
        dismiss();
        if (active != null) {
            active.area().caretPositionProperty().removeListener(caretListener);
            active.area().caretBoundsProperty().removeListener(caretBoundsListener);
            active.area().focusedProperty().removeListener(focusListener);
            active.area().removeEventFilter(KeyEvent.KEY_TYPED, typed);
            active.area().removeEventFilter(KeyEvent.KEY_PRESSED, pressed);
        }
        active = target;
        if (target != null) {
            target.area().caretPositionProperty().addListener(caretListener);
            target.area().caretBoundsProperty().addListener(caretBoundsListener);
            target.area().focusedProperty().addListener(focusListener);
            target.area().addEventFilter(KeyEvent.KEY_TYPED, typed);
            target.area().addEventFilter(KeyEvent.KEY_PRESSED, pressed);
        }
    }

    void completionAccepted(CodeHoverTarget target) {
        if (target != active
                || tracking
                || catalog.find(target.language()).flatMap(p -> p.signatureHelp()).isEmpty())
            return;
        tracking = true;
        intentReason = SignatureHelpReason.AUTOMATIC;
        schedule(intentReason);
    }

    void changed(CodeHoverTarget target) {
        if (target != active) return;
        intentReason = SignatureHelpReason.UPDATE;
        waitingReason = SignatureHelpReason.UPDATE;
        if (updateQueued) queuedReason = SignatureHelpReason.UPDATE;
        state.changed(target.area().getText());
        invalidate();
        if (tracking) schedule(SignatureHelpReason.UPDATE);
    }

    private void schedule(SignatureHelpReason reason) {
        boolean coalesced = reason != SignatureHelpReason.AUTOMATIC;
        if (coalesced && updateQueued) {
            if (reason == SignatureHelpReason.EXPLICIT) queuedReason = reason;
            return;
        }
        var target = active;
        long scheduledSession = session;
        long ticket = 0;
        if (coalesced) {
            updateQueued = true;
            queuedReason = reason;
            ticket = ++updateTicket;
        }
        long scheduledTicket = ticket;
        Platform.runLater(() -> {
            var actualReason = reason;
            if (coalesced) {
                if (!updateQueued || scheduledTicket != updateTicket) return;
                updateQueued = false;
                actualReason = queuedReason;
            }
            if (tracking && target == active && session == scheduledSession) request(actualReason);
        });
    }

    private void waitForContext(SignatureHelpReason reason) {
        if (reason == SignatureHelpReason.EXPLICIT || !waitingForContext) waitingReason = reason;
        if (!waitingForContext) {
            waitingForContext = true;
            unavailableDelay.playFromStart();
        }
    }

    private void stopWaitingForContext() {
        waitingForContext = false;
        unavailableDelay.stop();
    }

    void dismiss() {
        tracking = false;
        intentReason = SignatureHelpReason.UPDATE;
        waitingReason = SignatureHelpReason.UPDATE;
        explicitTarget = null;
        explicitDocument = null;
        explicitText = null;
        renderedCurrent = false;
        acceptedSnapshot = null;
        requestContextGeneration = -1;
        updateQueued = false;
        updateTicket++;
        stopWaitingForContext();
        session++;
        state.endSession();
        popup.hide();
    }

    private void invalidate() {
        renderedCurrent = false;
        acceptedSnapshot = null;
        requestContextGeneration = -1;
        state.invalidate();
        popup.hide();
    }

    private void request(SignatureHelpReason reason) {
        invalidate();
        var target = active;
        var bridge = context;
        if (!tracking) return;
        if (target == null
                || bridge == null
                || executor == null
                || !target.allowed().getAsBoolean()) {
            if (target != null && target.allowed().getAsBoolean())
                feedback(target, reason, "code.signature.unavailable");
            else dismiss();
            return;
        }
        var language = catalog.find(target.language()).flatMap(p -> p.signatureHelp());
        if (language.isEmpty()) {
            feedback(target, reason, "code.signature.unavailable");
            return;
        }
        var document = target.document().get();
        String text = target.area().getText();
        int offset = target.area().getCaretPosition();
        if ((document == null && target.installed() == null)
                || (document != null && !document.available())
                || !CodeEditorTarget.characterBoundary(text, offset)) {
            feedback(target, reason, "code.signature.unavailable");
            return;
        }
        if (document != null && !text.equals(document.text())) {
            if (reason == SignatureHelpReason.EXPLICIT)
                feedback(target, reason, "code.signature.unavailable");
            return;
        }
        var request = state.next();
        long submittedContextGeneration = bridge.generation();
        requestContextGeneration = submittedContextGeneration;
        var token = request.cancelled();
        var locale = appearance.settings().language().locale();
        CompletableFuture.supplyAsync(
                        () -> {
                            var capture =
                                    document == null
                                            ? bridge.captureInstalled(
                                                    target.installed(), token::get)
                                            : bridge.capture(document, token::get);
                            if (capture.isEmpty()
                                    || token.get()
                                    || !capture.get().document().text().equals(text)) return null;
                            var snapshot = capture.get();
                            var result =
                                    language.get()
                                            .resolve(
                                                    new DeclarationSnapshot(
                                                            snapshot,
                                                            offset,
                                                            bridge.isComplete(snapshot)),
                                                    reason,
                                                    token::get);
                            var view = bridge.view(snapshot);
                            if (view.isEmpty()) return null;
                            var resources =
                                    new p.studio.language.api.SignatureHelpDocumentationContext(
                                            bridge.projectInputs(snapshot),
                                            view.orElseThrow().installedResources().stream()
                                                    .map(r ->
                                                            new p.studio.language.api
                                                                    .SignatureHelpDocumentationContext
                                                                    .InstalledResource(
                                                                    r.moduleProject(),
                                                                    r.modulePath(),
                                                                    r.name(),
                                                                    r.text()))
                                                    .toList(),
                                            view.orElseThrow().dependencyIndices().stream()
                                                    .map(r ->
                                                            new p.studio.language.api
                                                                    .SignatureHelpDocumentationContext
                                                                    .PublishedIndex(
                                                                    r.root(), r.text()))
                                                    .toList());
                            result =
                                    language.get()
                                            .resolveDocumentation(
                                                    result, resources, locale, token::get);
                            if (!bridge.isCurrentOnDisk(snapshot, token::get)) return null;
                            return new Object[] {snapshot, result};
                        },
                        executor)
                .whenComplete((response, failure) ->
                        Platform.runLater(() -> {
                            if (!state.isCurrent(request)
                                    || active != target
                                    || context != bridge
                                    || !target.allowed().getAsBoolean()
                                    || target.area().getCaretPosition() != offset
                                    || !appearance.settings().language().locale().equals(locale)
                                    || !target.area().getText().equals(text)
                                    || !java.util.Objects.equals(document, target.document().get()))
                                return;
                            requestContextGeneration = -1;
                            if (failure != null) {
                                if (!bridge.runIfGenerationCurrent(
                                        submittedContextGeneration,
                                        () -> reportFailure(target, reason))) {
                                    waitForContext(reason);
                                    contextChanged(contextEpoch);
                                }
                                return;
                            }
                            if (response == null) {
                                waitForContext(reason);
                                return;
                            }
                            var snapshot = (p.studio.language.api.HighlightSnapshot) response[0];
                            var result = (p.studio.language.api.SignatureHelpResult) response[1];
                            if (!bridge.isCurrent(snapshot)) {
                                waitForContext(reason);
                                contextChanged(contextEpoch);
                                return;
                            }
                            stopWaitingForContext();
                            acceptedSnapshot = snapshot;
                            if (!result.available()) {
                                feedback(target, reason, "code.signature.unavailable");
                                return;
                            }
                            if (result.candidates().isEmpty()) {
                                tracking = false;
                                state.empty();
                                popup.hide();
                                return;
                            }
                            result.callRange()
                                    .ifPresent(range ->
                                            state.shown(
                                                    text, range.startUtf16(), range.endUtf16()));
                            var rows = new java.util.ArrayList<Label>();
                            for (int i = 0; i < result.candidates().size(); i++) {
                                var candidate = result.candidates().get(i);
                                StringBuilder output = new StringBuilder();
                                if ((result.activeSignature().isPresent()
                                                && result.activeSignature().getAsInt() == i)
                                        || candidate.compatibility()
                                                == p.studio.language.api.SignatureHelpCompatibility
                                                        .COMPATIBLE) output.append("✓ ");
                                else if (candidate.compatibility()
                                        == p.studio.language.api.SignatureHelpCompatibility
                                                .INCOMPATIBLE) output.append("– ");
                                output.append(candidate.label());
                                if (result.activeParameter() < candidate.parameters().size())
                                    output.append("\n→ ")
                                            .append(
                                                    candidate
                                                            .parameters()
                                                            .get(result.activeParameter()));
                                if (!candidate.documentation().isBlank())
                                    output.append("\n").append(candidate.documentation());
                                var row = new Label(output.toString());
                                row.setWrapText(true);
                                row.setMaxWidth(Double.MAX_VALUE);
                                row.getStyleClass().add("code-signature-item");
                                switch (candidate.compatibility()) {
                                    case COMPATIBLE ->
                                            row.getStyleClass().add("code-signature-compatible");
                                    case INCOMPATIBLE ->
                                            row.getStyleClass().add("code-signature-incompatible");
                                    case UNKNOWN -> {}
                                }
                                rows.add(row);
                            }
                            entries.getChildren().setAll(rows);
                            renderedCurrent = true;
                            scroll.setVvalue(0);
                            showContent(target);
                        }));
    }

    private void reportFailure(CodeHoverTarget target, SignatureHelpReason reason) {
        if (reason == SignatureHelpReason.EXPLICIT
                && intentReason == SignatureHelpReason.EXPLICIT
                && explicitIntentCurrent()) {
            stopWaitingForContext();
            invalidate();
            show(target, appearance.text("code.signature.failed"));
        } else {
            waitForContext(
                    intentReason == SignatureHelpReason.EXPLICIT
                            ? reason
                            : SignatureHelpReason.UPDATE);
        }
    }

    private void feedback(CodeHoverTarget target, SignatureHelpReason reason, String key) {
        dismiss();
        if (showFeedback(reason)) show(target, appearance.text(key));
    }

    static boolean showFeedback(SignatureHelpReason reason) {
        return reason == SignatureHelpReason.EXPLICIT;
    }

    private void show(CodeHoverTarget target, String text) {
        label.setText(text);
        entries.getChildren().setAll(label);
        renderedCurrent = true;
        scroll.setVvalue(0);
        showContent(target);
    }

    private void showContent(CodeHoverTarget target) {
        var bounds = target.area().getCaretBounds().orElse(null);
        if (bounds != null
                && target.area().getScene() != null
                && target.area().getScene().getWindow() != null) {
            var screens =
                    javafx.stage.Screen.getScreensForRectangle(
                            bounds.getMinX(),
                            bounds.getMinY(),
                            bounds.getWidth(),
                            bounds.getHeight());
            var screen = screens.isEmpty() ? javafx.stage.Screen.getPrimary() : screens.getFirst();
            var visible = screen.getVisualBounds();
            double width =
                    Math.min(
                            600 * appearance.settings().scale(),
                            Math.max(100, visible.getWidth() - 24));
            scroll.setPrefViewportWidth(width);
            scroll.setPrefViewportHeight(
                    Math.min(100 * appearance.settings().scale(), visible.getHeight() * .45));
            popup.show(target.area().getScene().getWindow(), bounds.getMinX(), bounds.getMinY());
            root.applyCss();
            double desiredHeight =
                    Math.max(28 * appearance.settings().scale(), entries.prefHeight(width));
            scroll.setPrefViewportHeight(
                    Math.min(desiredHeight, Math.max(80, visible.getHeight() * .45)));
            root.autosize();
            root.layout();
            position(target);
        }
    }

    private void position(CodeHoverTarget target) {
        if (!popup.isShowing()) return;
        var caret = target.area().getCaretBounds().orElse(null);
        if (caret == null) {
            popup.hide();
            return;
        }
        var screens =
                javafx.stage.Screen.getScreensForRectangle(
                        caret.getMinX(), caret.getMinY(), caret.getWidth(), caret.getHeight());
        var screen =
                (screens.isEmpty() ? javafx.stage.Screen.getPrimary() : screens.getFirst())
                        .getVisualBounds();
        // Recompute the preferred size on every placement so it can grow again after completion
        // closes.
        double width =
                Math.min(
                        600 * appearance.settings().scale(), Math.max(100, screen.getWidth() - 24));
        double height =
                Math.min(
                        Math.max(28 * appearance.settings().scale(), entries.prefHeight(width)),
                        Math.max(80, screen.getHeight() * .45));
        var fit =
                CodeSignaturePopupPlacement.fit(
                        caret, screen, completionBounds.get(), width + 20, height + 20);
        if (fit.isEmpty() || fit.get().getWidth() < 80 || fit.get().getHeight() < 32) {
            popup.hide();
            return;
        }
        var area = fit.orElseThrow();
        root.setPrefWidth(area.getWidth());
        root.setMaxWidth(area.getWidth());
        root.setPrefHeight(area.getHeight());
        root.setMaxHeight(area.getHeight());
        scroll.setPrefViewportWidth(Math.max(1, area.getWidth() - 40));
        scroll.setPrefViewportHeight(Math.max(1, area.getHeight() - 40));
        root.autosize();
        root.layout();
        popup.setWidth(area.getWidth());
        popup.setHeight(area.getHeight());
        popup.setX(area.getMinX());
        popup.setY(area.getMinY());
    }

    private void closeContext() {
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void close() {
        activate(null);
        closeContext();
        context = null;
        contextEpoch++;
        appearance.close();
    }
}
