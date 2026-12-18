package p.studio.ui.javafx.code;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.PopupWindow.AnchorLocation;
import javafx.util.Duration;
import org.fxmisc.richtext.model.PlainTextChange;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.SignatureHelp;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeEditorTarget.Request;

/** Call information for the exact focused editor position, without taking input focus. */
final class CodeSignatureHelp {
    private static final KeyCombination INVOKE =
            new KeyCodeCombination(
                    KeyCode.SPACE, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN);

    private final AppearanceContext appearance;
    private final PauseTransition refreshDelay = new PauseTransition(Duration.millis(100));
    private final Popup popup = new Popup();
    private final Label signature = new Label();
    private final Label parameter = new Label();
    private final Label overload = new Label();
    private final VBox content = new VBox(signature, parameter, overload);
    private Executor executor;
    private Supplier<ProjectLanguageService> provider;
    private CodeEditorTarget active;
    private Request request;
    private final Set<String> triggers = new HashSet<>();
    private boolean tracking;
    private SignatureHelp lastHelp;
    private boolean manualSelection;
    private int selected;

    CodeSignatureHelp(AppearanceContext appearance) {
        this.appearance = appearance;
        content.setId("code-signature-help");
        content.getStyleClass().add("code-signature-help");
        content.setMouseTransparent(true);
        signature.setWrapText(true);
        signature.getStyleClass().add("code-signature-label");
        parameter.setWrapText(true);
        parameter.getStyleClass().add("code-signature-parameter");
        overload.getStyleClass().add("code-signature-overload");
        parameter.managedProperty().bind(parameter.visibleProperty());
        overload.managedProperty().bind(overload.visibleProperty());
        popup.getContent().add(content);
        popup.setAnchorLocation(AnchorLocation.CONTENT_BOTTOM_LEFT);
        popup.setHideOnEscape(false);
        refreshDelay.setOnFinished(ignored -> start());
        appearance.attach(content);
        appearance.observe(() -> {
            content.setAccessibleText(appearance.text("code.documents.signatureHelp"));
            signature.setMaxWidth(412 * appearance.settings().scale());
            parameter.setMaxWidth(412 * appearance.settings().scale());
            dismiss();
        });
    }

    void configure(Executor executor, Supplier<ProjectLanguageService> provider) {
        dismiss();
        this.executor = executor;
        this.provider = provider;
    }

    void activate(CodeEditorTarget target) {
        if (active == target) return;
        dismiss();
        active = target;
    }

    void observe(CodeEditorTarget target) {
        var area = target.area();
        area.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (target != active || !target.eligible() || !INVOKE.match(event)) return;
                    if (popup.isShowing() && request != null && request.revision.current(active)) {
                        selected = (selected + 1) % lastHelp.signatures().size();
                        manualSelection = lastHelp.signatures().size() > 1;
                        render();
                    } else {
                        tracking = true;
                        triggers.clear();
                        start();
                    }
                    event.consume();
                });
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
        area.addEventFilter(ScrollEvent.SCROLL, event -> dismiss(target));
    }

    void changed(CodeEditorTarget target) {
        if (target == active && (tracking || !triggers.isEmpty())) {
            resetRequest();
            refreshDelay.playFromStart();
        }
    }

    void committed(CodeEditorTarget target, PlainTextChange change) {
        if (target == null || target != active || change == null || !target.eligible()) return;
        String inserted = change.getInserted();
        if (!tracking && inserted.codePointCount(0, inserted.length()) == 1) {
            int point = inserted.codePointAt(0);
            if (!Character.isUnicodeIdentifierPart(point)
                    && !Character.isWhitespace(point)
                    && !Character.isISOControl(point)) {
                triggers.add(inserted);
            }
        }
        changed(target);
    }

    void dismiss(CodeEditorTarget target) {
        if (target != null && target == active) dismiss();
    }

    boolean dismissPending(CodeEditorTarget target) {
        if (target != active || !tracking && triggers.isEmpty()) return false;
        dismiss();
        return true;
    }

    private void dismiss() {
        tracking = false;
        triggers.clear();
        lastHelp = null;
        manualSelection = false;
        resetRequest();
    }

    private void resetRequest() {
        refreshDelay.stop();
        var previous = request;
        request = null;
        if (previous != null) previous.cancel();
        popup.hide();
    }

    private void start() {
        resetRequest();
        if (active == null
                || !tracking && triggers.isEmpty()
                || executor == null
                || provider == null) {
            dismiss();
            return;
        }
        var revision = active.capture();
        if (revision == null) {
            dismiss();
            return;
        }
        var job = new Request(revision);
        request = job;
        var language = provider;
        var committed = Set.copyOf(triggers);
        try {
            job.submit(
                            executor,
                            cancelled ->
                                    language.get()
                                            .signatureHelpEditor(
                                                    revision.document(),
                                                    revision.position(),
                                                    committed,
                                                    cancelled))
                    .whenComplete((help, failure) -> Platform.runLater(() -> show(job, help)));
        } catch (RuntimeException rejected) {
            dismiss();
        }
    }

    private void show(Request job, Optional<SignatureHelp> help) {
        if (request != job) return;
        var area = job.revision.target().area();
        var bounds = area.getCaretBounds();
        if (help == null || help.isEmpty() || !job.revision.current(active) || bounds.isEmpty()) {
            dismiss();
            return;
        }
        var result = help.orElseThrow();
        if (lastHelp == null || !lastHelp.signatures().equals(result.signatures())) {
            manualSelection = false;
        }
        if (!manualSelection) selected = result.activeSignature();
        lastHelp = result;
        tracking = true;
        triggers.clear();
        render();
        var caret = bounds.orElseThrow();
        popup.show(area, caret.getMinX(), caret.getMinY() - 2);
    }

    private void render() {
        var current = lastHelp.signatures().get(selected);
        signature.setText(current.label());
        int index = lastHelp.activeParameter();
        boolean hasParameter = index < current.parameters().size();
        parameter.setText(hasParameter ? current.parameters().get(index) : "");
        parameter.setAccessibleText(
                hasParameter
                        ? appearance.text("code.documents.activeParameter", parameter.getText())
                        : null);
        parameter.setVisible(hasParameter);
        int count = lastHelp.signatures().size();
        overload.setText(
                count > 1 ? appearance.text("code.documents.overloads", selected + 1, count) : "");
        overload.setVisible(count > 1);
    }
}
