package p.studio.ui.javafx.code;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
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
import javafx.stage.Popup;
import javafx.util.Duration;
import org.fxmisc.richtext.model.PlainTextChange;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.CompletionSuggestion;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeEditorTarget.Request;
import p.studio.ui.javafx.code.CodeEditorTarget.Revision;

/** One transient completion list for the focused editor in a Code workspace. */
final class CodeCompletion {
    private static final KeyCombination INVOKE =
            new KeyCodeCombination(KeyCode.SPACE, KeyCombination.CONTROL_DOWN);
    private static final int MAX_SUGGESTIONS = 100;
    private static final int VISIBLE_ROWS = 7;

    private record Choice(CompletionSuggestion suggestion, int start, int end) {}

    private record Typing(
            CodeEditorTarget target, String trigger, Predicate<PlainTextChange> matches) {}

    private final PauseTransition typingDelay = new PauseTransition(Duration.millis(220));
    private final Popup popup = new Popup();
    private final ListView<Choice> choices = new ListView<>();
    private Executor executor;
    private Supplier<ProjectLanguageService> provider;
    private CodeEditorTarget active;
    private Request request;
    private Typing typing;
    private long intent;

    CodeCompletion(AppearanceContext appearance) {
        choices.setId("code-completion");
        choices.getStyleClass().add("code-completion");
        choices.setFocusTraversable(false);
        choices.setCellFactory(view -> new SuggestionCell());
        popup.getContent().add(choices);
        popup.setAutoHide(true);
        popup.setHideOnEscape(false);
        popup.setConsumeAutoHidingEvents(false);
        popup.setOnAutoHide(event -> dismiss());
        appearance.attach(choices);
        appearance.observe(() -> {
            choices.setAccessibleText(appearance.text("code.documents.completion"));
            choices.setFixedCellSize(Math.ceil(28 * appearance.settings().scale()));
            choices.setPrefWidth(414 * appearance.settings().scale());
            dismiss();
        });
    }

    void configure(Executor executor, Supplier<ProjectLanguageService> provider) {
        dismiss();
        this.executor = executor;
        this.provider = provider;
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
        if (active != null && target == active) reset();
    }

    void committed(CodeEditorTarget target, Document document, PlainTextChange change) {
        var pending = typing;
        if (pending == null || pending.target() != target) return;
        typing = null;
        if (change == null || !pending.matches().test(change)) return;
        int caret = change.getPosition() + change.getInserted().length();
        long edit = intent;
        // RichTextFX moves its caret after publishing the plain-text change.
        Platform.runLater(() -> {
            if (edit != intent || target != active || !target.eligible()) return;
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
        if (active != target || request == null && typingDelay.getOnFinished() == null)
            return false;
        dismiss();
        return true;
    }

    private void dismiss() {
        intent++;
        typing = null;
        reset();
    }

    private void reset() {
        typingDelay.stop();
        typingDelay.setOnFinished(null);
        var previous = request;
        request = null;
        if (previous != null) previous.cancel();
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
        String trigger = Character.isUnicodeIdentifierPart(point) ? "" : inserted;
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
        intent++;
        typing = expected;
        Platform.runLater(() -> {
            if (typing == expected) typing = null;
        });
    }

    private void keyPressed(CodeEditorTarget target, KeyEvent event) {
        if (target != active || !target.eligible()) return;
        if (INVOKE.match(event)) {
            dismiss();
            start(target, "");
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
                            "",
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
                if (selected != null && accept(selected)) event.consume();
            }
            default -> {}
        }
    }

    private void start(CodeEditorTarget target, String trigger) {
        reset();
        if (executor == null || provider == null || target != active) return;
        var revision = target.capture();
        if (revision == null) return;
        var job = new Request(revision);
        request = job;
        var language = provider;
        try {
            job.submit(
                            executor,
                            cancelled ->
                                    language.get()
                                            .completeEditor(
                                                    revision.document(),
                                                    revision.position(),
                                                    trigger,
                                                    cancelled))
                    .thenApply(result -> applicable(revision, result))
                    .whenComplete((result, failure) -> Platform.runLater(() -> show(job, result)));
        } catch (RuntimeException rejected) {
            reset();
        }
    }

    private static List<Choice> applicable(
            Revision revision, List<CompletionSuggestion> suggestions) {
        var accepted = new ArrayList<Choice>();
        var source = revision.document().text();
        var caret = revision.position();
        int lineStart = revision.caret() - caret.character();
        for (var item : suggestions) {
            if (item.start().line() != caret.line()
                    || item.end().line() != caret.line()
                    || item.start().character() > caret.character()
                    || item.end().character() < caret.character()
                    || item.end().character() > revision.lineLength()
                    || !validText(item.text())) continue;
            int start = lineStart + item.start().character();
            int end = lineStart + item.end().character();
            if (!CodeEditorTarget.characterBoundary(source, start)
                    || !CodeEditorTarget.characterBoundary(source, end)) continue;
            if (end - start == item.text().length() && source.startsWith(item.text(), start))
                continue;
            accepted.add(new Choice(item, start, end));
            if (accepted.size() >= MAX_SUGGESTIONS) break;
        }
        return accepted;
    }

    private static boolean validText(String text) {
        return !text.isEmpty()
                && text.chars()
                        .noneMatch(character ->
                                character < ' ' && character != '\n' && character != '\t'
                                        || character == '\u007f')
                && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    private void show(Request job, List<Choice> result) {
        if (request != job) return;
        var area = job.revision.target().area();
        if (result == null
                || result.isEmpty()
                || !job.revision.current(active)
                || area.getCaretBounds().isEmpty()) {
            reset();
            return;
        }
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

    private boolean accept(Choice choice) {
        if (request == null || !request.revision.current(active)) {
            dismiss();
            return false;
        }
        var area = active.area();
        dismiss();
        var undo = area.getUndoManager();
        undo.preventMerge();
        area.replaceText(choice.start(), choice.end(), choice.suggestion().text());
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
                            accept(getItem());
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
