package p.studio.ui.javafx.code;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.util.Duration;
import org.fxmisc.richtext.model.PlainTextChange;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.CompletionEdit;
import p.studio.language.api.CompletionItem;
import p.studio.language.api.CompletionRequest;
import p.studio.language.api.CompletionStatus;
import p.studio.language.api.CompletionTrigger;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeEditorTarget.Request;

/** One transient completion list for the focused editor in a Code workspace. */
final class CodeCompletion {
    private static final KeyCombination INVOKE =
            new KeyCodeCombination(KeyCode.SPACE, KeyCombination.CONTROL_DOWN);
    private static final int MAX_SUGGESTIONS = 100;
    private static final int VISIBLE_ROWS = 7;

    private record Choice(CompletionItem suggestion) {}

    private record Response(
            HighlightSnapshot snapshot,
            List<Choice> choices,
            CompletionStatus status,
            int prefixStart,
            int prefixEnd,
            String source) {}

    private record Attempt(long generation, Response response) {}

    private record Typing(
            CodeEditorTarget target,
            CompletionTrigger trigger,
            Predicate<PlainTextChange> matches) {}

    private final PauseTransition unavailableDelay = new PauseTransition(Duration.seconds(3));
    private final PauseTransition typingDelay = new PauseTransition(Duration.millis(220));
    private final Popup popup = new Popup();
    private final ListView<Choice> choices = new ListView<>();
    private final Label partial = new Label();
    private Executor executor;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private CodeHighlightContext context;
    private final CodeCompletionState state = new CodeCompletionState();
    private Response provisional;
    private CodeEditorTarget active;
    private Request request;
    private Typing typing;
    private String partialText;
    private String unavailableText;
    private String failedText;

    CodeCompletion(AppearanceContext appearance) {
        choices.setId("code-completion");
        choices.getStyleClass().add("code-completion");
        choices.setFocusTraversable(false);
        choices.setCellFactory(view -> new SuggestionCell());
        partial.getStyleClass().add("code-completion-detail");
        partial.setManaged(false);
        partial.setVisible(false);
        popup.getContent().add(new VBox(partial, choices));
        popup.setAutoHide(true);
        popup.setHideOnEscape(false);
        popup.setConsumeAutoHidingEvents(false);
        popup.setOnAutoHide(event -> dismiss());
        appearance.attach(choices);
        appearance.observe(() -> {
            choices.setAccessibleText(appearance.text("code.documents.completion"));
            partialText = appearance.text("code.documents.completion.partial");
            unavailableText = appearance.text("code.documents.completion.unavailable");
            failedText = appearance.text("code.documents.completion.failed");
            partial.setText(partialText);
            choices.setFixedCellSize(Math.ceil(28 * appearance.settings().scale()));
            choices.setPrefWidth(414 * appearance.settings().scale());
            dismiss();
        });
    }

    void configure(Executor executor) {
        dismiss();
        this.executor = executor;
    }

    void setLanguageCatalog(LanguageCatalog catalog) {
        dismiss();
        this.catalog = catalog;
    }

    void configureHighlightContext(ProjectHighlightContext projectContext) {
        dismiss();
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
        long generation = state.replaceContext();
        context =
                new CodeHighlightContext(
                        projectContext, () -> Platform.runLater(() -> contextChanged(generation)));
    }

    private void contextChanged(long generation) {
        var snapshot = state.accepted();
        boolean current = snapshot != null && context != null && context.isCurrent(snapshot);
        if (!state.contextChanged(generation, current)) return;
        if (request != null && context != null && state.resumeIfChanged(context.generation())) {
            unavailableDelay.stop();
            if (request.revision.current(active))
                submit(request, state.intent(), context, CompletionTrigger.EXPLICIT);
            else reset();
            return;
        }
        if (active == null || !retainProvisional(active)) {
            provisional = null;
            popup.hide();
            choices.getItems().clear();
        }
    }

    void close() {
        state.replaceContext();
        dismiss();
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
            context = null;
        }
    }

    void activate(CodeEditorTarget target) {
        if (active != target) {
            dismiss();
            active = target;
        }
    }

    void observe(CodeEditorTarget target) {
        var area = target.area();
        area.addEventFilter(KeyEvent.KEY_PRESSED, event -> keyPressed(target, event));
        area.addEventFilter(KeyEvent.KEY_TYPED, event -> typed(target, event));
        area.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> dismiss(target));
        area.addEventFilter(ScrollEvent.SCROLL, event -> dismiss(target));
        area.caretPositionProperty().addListener((observable, before, after) -> changed(target));
        area.selectionProperty().addListener((observable, before, after) -> changed(target));
        area.focusedProperty()
                .addListener((observable, before, focused) -> {
                    if (!focused) dismiss(target);
                });
        area.editableProperty()
                .addListener((observable, before, editable) -> {
                    if (!editable) dismiss(target);
                });
        area.sceneProperty().addListener((observable, before, after) -> dismiss(target));
    }

    void changed(CodeEditorTarget target) {
        if (active != null && target == active) {
            if (typing != null && retainProvisional(target)) {
                var previous = request;
                request = null;
                state.invalidate();
                if (previous != null) previous.cancel();
            } else reset();
        }
    }

    void committed(CodeEditorTarget target, Document document, PlainTextChange change) {
        var pending = typing;
        if (pending == null || pending.target() != target) return;
        if (change == null || !pending.matches().test(change)) {
            typing = null;
            return;
        }
        int caret = change.getPosition() + change.getInserted().length();
        long edit = state.intent();
        // RichTextFX moves its caret after publishing the plain-text change.
        Platform.runLater(() -> {
            if (typing == pending) typing = null;
            if (edit != state.intent() || target != active || !target.eligible()) return;
            var latest = target.document().get();
            if (latest.available()
                    && latest.binding().equals(document.binding())
                    && latest.revision() == document.revision()
                    && target.area().getCaretPosition() == caret
                    && target.area().getAnchor() == caret) {
                typingDelay.setOnFinished(ignored -> start(target, pending.trigger()));
                typingDelay.playFromStart();
            }
        });
    }

    void dismiss(CodeEditorTarget target) {
        if (active != null && target == active) dismiss();
    }

    boolean dismissPending(CodeEditorTarget target) {
        if (active != target
                || request == null && typingDelay.getOnFinished() == null && !popup.isShowing())
            return false;
        dismiss();
        return true;
    }

    private void dismiss() {
        state.nextIntent();
        typing = null;
        provisional = null;
        reset();
    }

    private void reset() {
        unavailableDelay.stop();
        state.stopWaiting();
        typingDelay.stop();
        typingDelay.setOnFinished(null);
        var previous = request;
        request = null;
        if (previous != null) previous.cancel();
        state.invalidate();
        popup.hide();
        choices.getItems().clear();
    }

    private void typed(CodeEditorTarget target, KeyEvent event) {
        String inserted = event.getCharacter();
        if (target != active
                || !target.eligible()
                || inserted == null
                || inserted.codePointCount(0, inserted.length()) != 1
                || event.isControlDown()
                || event.isMetaDown()) {
            return;
        }
        int point = inserted.codePointAt(0);
        if (Character.isISOControl(point) || Character.isWhitespace(point)) return;
        var selection = target.area().getSelection();
        CompletionTrigger trigger = CompletionTrigger.AUTOMATIC;
        expectEdit(
                new Typing(
                        target,
                        trigger,
                        change ->
                                change.getPosition() == selection.getStart()
                                        && change.getRemoved().length() == selection.getLength()
                                        && change.getInserted().equals(inserted)));
    }

    private void expectEdit(Typing expected) {
        state.nextIntent();
        typing = expected;
        Platform.runLater(() -> {
            if (typing == expected) typing = null;
        });
    }

    private void keyPressed(CodeEditorTarget target, KeyEvent event) {
        if (target != active || !target.eligible()) return;
        if (INVOKE.match(event)) {
            dismiss();
            start(target, CompletionTrigger.EXPLICIT);
            event.consume();
            return;
        }
        if ((request != null || typingDelay.getOnFinished() != null)
                && (event.getCode() == KeyCode.BACK_SPACE || event.getCode() == KeyCode.DELETE)
                && !event.isControlDown()
                && !event.isAltDown()
                && !event.isMetaDown()
                && !event.isShiftDown()) {
            expectEdit(
                    new Typing(
                            target,
                            CompletionTrigger.AUTOMATIC,
                            change ->
                                    change.getInserted().isEmpty()
                                            && !change.getRemoved().isEmpty()));
        }
        if (!popup.isShowing()
                || event.isControlDown()
                || event.isAltDown()
                || event.isMetaDown()
                || event.isShiftDown()) {
            return;
        }
        switch (event.getCode()) {
            case DOWN, UP -> {
                if (choices.getItems().isEmpty()) return;
                int offset = event.getCode() == KeyCode.DOWN ? 1 : -1;
                int index =
                        Math.floorMod(
                                choices.getSelectionModel().getSelectedIndex() + offset,
                                choices.getItems().size());
                choices.getSelectionModel().select(index);
                choices.scrollTo(index);
                event.consume();
            }
            case ENTER, TAB -> {
                var selected = choices.getSelectionModel().getSelectedItem();
                if (selected != null && accept(selected, event.getCode() == KeyCode.TAB))
                    event.consume();
            }
            default -> {}
        }
    }

    private void start(CodeEditorTarget target, CompletionTrigger trigger) {
        typingDelay.stop();
        typingDelay.setOnFinished(null);
        var previous = request;
        request = null;
        state.invalidate();
        if (previous != null) previous.cancel();
        if (executor == null || context == null || target != active) {
            reset();
            return;
        }
        var revision = target.capture();
        if (revision == null) {
            reset();
            return;
        }
        var bridge = context;
        var job = new Request(revision);
        long jobIntent = state.intent();
        request = job;
        state.stopWaiting();
        submit(job, jobIntent, bridge, trigger);
    }

    private void submit(
            Request job, long jobIntent, CodeHighlightContext bridge, CompletionTrigger trigger) {
        var revision = job.revision;
        var language =
                catalog.find(revision.document().languageId())
                        .flatMap(LanguageProvider::completion)
                        .orElse(null);
        if (language == null) {
            reset();
            return;
        }
        try {
            job.submit(
                            executor,
                            cancelled -> {
                                long generation = bridge.generation();
                                var snapshot = bridge.capture(revision.document(), cancelled);
                                if (snapshot.isEmpty())
                                    return CompletableFuture.completedFuture(
                                            new Attempt(generation, null));
                                var view = snapshot.orElseThrow();
                                var result =
                                        language.complete(
                                                new CompletionRequest(
                                                        view,
                                                        revision.caret(),
                                                        revision.caret(),
                                                        trigger,
                                                        bridge.isComplete(view)),
                                                cancelled);
                                var items = new ArrayList<Choice>();
                                if (result.status() == CompletionStatus.COMPLETE
                                        || result.status() == CompletionStatus.PARTIAL) {
                                    for (var item : result.items()) {
                                        if (validEdit(revision.document().text(), item.enter())
                                                && validEdit(
                                                        revision.document().text(), item.tab())) {
                                            items.add(new Choice(item));
                                            if (items.size() >= MAX_SUGGESTIONS) break;
                                        }
                                    }
                                }
                                return CompletableFuture.completedFuture(
                                        new Attempt(
                                                generation,
                                                new Response(
                                                        view,
                                                        items,
                                                        result.status(),
                                                        result.prefixStartUtf16(),
                                                        result.prefixEndUtf16(),
                                                        revision.document().text())));
                            })
                    .whenComplete((result, failure) ->
                            Platform.runLater(() ->
                                    completed(job, jobIntent, bridge, trigger, result, failure)));
        } catch (RuntimeException rejected) {
            reset();
        }
    }

    private void completed(
            Request job,
            long intent,
            CodeHighlightContext bridge,
            CompletionTrigger trigger,
            Attempt attempt,
            Throwable failure) {
        if (request != job
                || intent != state.intent()
                || bridge != context
                || !job.revision.current(active)) return;
        if (failure != null) {
            unavailableDelay.stop();
            while (failure instanceof CompletionException && failure.getCause() != null)
                failure = failure.getCause();
            if (failure instanceof CancellationException) reset();
            else showStatus(job, failedText);
            return;
        }
        if (attempt.response() != null) {
            var status = attempt.response().status();
            if (status == CompletionStatus.CANCELLED) {
                reset();
                return;
            }
            if (status == CompletionStatus.UNAVAILABLE || status == CompletionStatus.FAILED) {
                unavailableDelay.stop();
                state.stopWaiting();
                showStatus(
                        job, status == CompletionStatus.UNAVAILABLE ? unavailableText : failedText);
                return;
            }
        }
        if (attempt.response() == null || !bridge.isCurrent(attempt.response().snapshot())) {
            if (trigger != CompletionTrigger.EXPLICIT) {
                reset();
                return;
            }
            waitForContext(job, intent, bridge, attempt.generation());
            return;
        }
        unavailableDelay.stop();
        show(job, intent, bridge, attempt.response(), attempt.generation(), trigger);
    }

    private void waitForContext(
            Request job, long intent, CodeHighlightContext bridge, long generation) {
        long remaining = state.remainingWait(System.nanoTime(), TimeUnit.SECONDS.toNanos(3));
        if (remaining == 0) {
            expire(job, intent, bridge, false);
            return;
        }
        state.waitFor(generation);
        if (state.resumeIfChanged(bridge.generation())) {
            submit(job, intent, bridge, CompletionTrigger.EXPLICIT);
            return;
        }
        unavailableDelay.setDuration(Duration.millis(remaining / 1_000_000.0));
        unavailableDelay.setOnFinished(ignored -> expire(job, intent, bridge, true));
        unavailableDelay.playFromStart();
    }

    private void expire(
            Request job, long intent, CodeHighlightContext bridge, boolean checkGeneration) {
        if (request != job
                || intent != state.intent()
                || bridge != context
                || !job.revision.current(active)) return;
        if (checkGeneration && state.retryAtExpiry(bridge.generation())) {
            submit(job, intent, bridge, CompletionTrigger.EXPLICIT);
            return;
        }
        job.cancel();
        state.stopWaiting();
        showStatus(job, unavailableText);
        request = null;
    }

    private void showStatus(Request job, String message) {
        var area = job.revision.target().area();
        if (!job.revision.current(active) || area.getCaretBounds().isEmpty()) {
            reset();
            return;
        }
        state.invalidate();
        provisional = null;
        choices.getItems().clear();
        choices.setPrefHeight(0);
        partial.setText(message);
        partial.setVisible(true);
        partial.setManaged(true);
        var bounds = area.getCaretBounds().orElseThrow();
        popup.show(area, bounds.getMinX(), bounds.getMaxY() + 2);
    }

    private boolean retainProvisional(CodeEditorTarget target) {
        var old = provisional;
        if (old == null
                || context == null
                || !context.dependenciesCurrent(old.snapshot())
                || old.prefixStart() < 0
                || old.prefixEnd() < old.prefixStart()
                || old.prefixEnd() > old.source().length()) return false;
        var prefix =
                provisionalPrefix(
                        old.source(),
                        old.prefixStart(),
                        old.prefixEnd(),
                        target.area().getText(),
                        target.area().getCaretPosition());
        if (prefix == null) return false;
        var filtered =
                old.choices().stream()
                        .filter(choice -> choice.suggestion().label().startsWith(prefix))
                        .toList();
        if (filtered.isEmpty()) return false;
        choices.getItems().setAll(filtered);
        choices.getSelectionModel().selectFirst();
        return popup.isShowing();
    }

    static String provisionalPrefix(String source, int start, int end, String text, int caret) {
        if (start < 0 || end < start || end > source.length()) return null;
        int suffix = source.length() - end;
        int newEnd = text.length() - suffix;
        if (newEnd < start
                || caret < start
                || caret > newEnd
                || !text.startsWith(source.substring(0, start))
                || !text.endsWith(source.substring(end))
                || !CodeEditorTarget.characterBoundary(text, caret)) return null;
        return text.substring(start, caret);
    }

    private static boolean validEdit(String source, CompletionEdit edit) {
        if (edit == null
                || !validText(edit.text())
                || !CodeEditorTarget.characterBoundary(source, edit.startUtf16())
                || !CodeEditorTarget.characterBoundary(source, edit.endUtf16())) return false;
        var result =
                source.substring(0, edit.startUtf16())
                        + edit.text()
                        + source.substring(edit.endUtf16());
        return CodeEditorTarget.characterBoundary(result, edit.caretAfterUtf16());
    }

    private static boolean validText(String text) {
        return !text.isEmpty()
                && text.chars()
                        .noneMatch(character ->
                                character < ' ' && character != '\n' && character != '\t'
                                        || character == '\u007f')
                && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    private void show(
            Request job,
            long jobIntent,
            CodeHighlightContext bridge,
            Response response,
            long generation,
            CompletionTrigger trigger) {
        var result = response == null ? null : response.choices();
        if (request != job) return;
        var area = job.revision.target().area();
        if (result == null
                || bridge != context
                || !job.revision.current(active)
                || area.getCaretBounds().isEmpty()) {
            reset();
            return;
        }
        if (!bridge.isCurrent(response.snapshot())) {
            if (trigger == CompletionTrigger.EXPLICIT)
                waitForContext(job, jobIntent, bridge, generation);
            else reset();
            return;
        }
        if (result.isEmpty() && response.status() != CompletionStatus.PARTIAL) {
            reset();
            return;
        }
        state.stopWaiting();
        if (!state.publish(jobIntent, response.snapshot())) {
            reset();
            return;
        }
        provisional = response;
        partial.setText(partialText);
        partial.setVisible(response.status() == CompletionStatus.PARTIAL);
        partial.setManaged(partial.isVisible());
        var bounds = area.getCaretBounds().orElseThrow();
        choices.getItems().setAll(result);
        choices.getSelectionModel().selectFirst();
        choices.applyCss();
        var insets = choices.getInsets();
        choices.setPrefHeight(
                Math.ceil(insets.getTop())
                        + Math.ceil(insets.getBottom())
                        + Math.min(VISIBLE_ROWS, result.size()) * choices.getFixedCellSize());
        popup.show(area, bounds.getMinX(), bounds.getMaxY() + 2);
    }

    private boolean accept(Choice choice, boolean tab) {
        if (request == null
                || state.accepted() == null
                || context == null
                || !context.isCurrent(state.accepted())
                || !request.revision.current(active)) {
            dismiss();
            return false;
        }
        var area = active.area();
        var edit = tab ? choice.suggestion().tab() : choice.suggestion().enter();
        dismiss();
        var undo = area.getUndoManager();
        undo.preventMerge();
        area.replaceText(edit.startUtf16(), edit.endUtf16(), edit.text());
        area.moveTo(edit.caretAfterUtf16());
        undo.preventMerge();
        return true;
    }

    private final class SuggestionCell extends ListCell<Choice> {
        private final Label label = new Label();
        private final Label detail = new Label();
        private final HBox row = new HBox(label, detail);
        private final Tooltip fullText = new Tooltip();

        SuggestionCell() {
            // VirtualFlow measures cell preferred widths to decide if it needs a horizontal bar.
            setMinWidth(0);
            setPrefWidth(0);
            row.setMinWidth(0);
            row.prefWidthProperty()
                    .bind(
                            Bindings.createDoubleBinding(
                                    () ->
                                            Math.max(
                                                    0,
                                                    getWidth()
                                                            - snappedLeftInset()
                                                            - snappedRightInset()),
                                    widthProperty(),
                                    insetsProperty()));
            row.maxWidthProperty().bind(row.prefWidthProperty());
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("code-completion-row");
            label.getStyleClass().add("code-completion-label");
            label.setMinWidth(0);
            detail.getStyleClass().add("code-completion-detail");
            detail.setMinWidth(0);
            detail.setPrefWidth(0);
            detail.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(detail, Priority.ALWAYS);
            fullText.setWrapText(true);
            fullText.maxWidthProperty().bind(choices.prefWidthProperty());
            addEventFilter(
                    MouseEvent.MOUSE_PRESSED,
                    event -> {
                        if (getItem() != null && event.getButton() == MouseButton.PRIMARY) {
                            accept(getItem(), false);
                            event.consume();
                        }
                    });
        }

        @Override
        protected void updateItem(Choice choice, boolean empty) {
            super.updateItem(choice, empty);
            if (empty || choice == null) {
                setGraphic(null);
                setAccessibleText(null);
                setTooltip(null);
                return;
            }
            var item = choice.suggestion();
            label.setText(item.label());
            detail.setText(item.detail());
            detail.setManaged(!item.detail().isBlank());
            detail.setVisible(detail.isManaged());
            setGraphic(row);
            var description =
                    item.detail().isBlank() ? item.label() : item.label() + ", " + item.detail();
            fullText.setText(description);
            setTooltip(fullText);
            setAccessibleText(description);
        }
    }
}
