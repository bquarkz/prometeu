package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService.ViewDiagnostic;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Reported diagnostics for the currently displayed source snapshot. */
final class CodeProblems extends BorderPane {
    enum State {
        NO_DOCUMENT,
        PENDING,
        PARTIAL,
        FAILED,
        CANCELLED,
        UNAVAILABLE,
        AVAILABLE
    }

    record Problem(
            ViewDiagnostic diagnostic,
            int start,
            int end,
            ProjectDocuments.Document revision,
            p.studio.language.api.Diagnostic metadata) {
        Problem(ViewDiagnostic diagnostic, int start, int end, ProjectDocuments.Document revision) {
            this(diagnostic, start, end, revision, null);
        }
    }

    private final AppearanceContext appearance;
    private final ListView<Problem> list = new ListView<>();
    private final Label heading = new Label();
    private final Label context = new Label();
    private final Label status = new Label();
    private final Button quickFix = new Button();
    private final Label quickFixFeedback = new Label();
    private String quickFixStatus;
    private String quickFixHint;
    private final Tooltip quickFixTooltip = new Tooltip();
    private final Tooltip contextHint = new Tooltip();
    private final ReadOnlyIntegerWrapper count = new ReadOnlyIntegerWrapper(-1);
    private State state = State.NO_DOCUMENT;
    private String path;
    private List<String> limitations = List.of();
    private Runnable quickFixSelectionChanged = () -> {};
    private boolean publishing;

    CodeProblems(AppearanceContext appearance, Consumer<Problem> navigate) {
        this.appearance = appearance;
        setId("code-problems-panel");
        setMinSize(0, 0);
        getStyleClass().addAll("code-navigation", "code-problems");
        heading.getStyleClass().add("code-dock-heading");
        context.setId("code-problems-context");
        context.setMinWidth(0);
        context.setTooltip(contextHint);
        status.setId("code-problems-status");
        status.setWrapText(true);
        var title = new VBox(heading, context);
        title.getStyleClass().add("code-navigation-header");
        setTop(title);
        list.setId("code-problems-list");
        list.setMinSize(0, 0);
        list.setPlaceholder(status);
        list.setCellFactory(view -> new ProblemCell(navigate));
        list.setOnKeyPressed(event -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null) {
                navigate.accept(selected);
                event.consume();
            }
        });
        setCenter(list);
        quickFix.setId("code-problems-quick-fix");
        quickFix.getStyleClass().add("studio-button");
        quickFix.setDisable(true);
        var quickFixTarget = new HBox(quickFix);
        Tooltip.install(quickFixTarget, quickFixTooltip);
        appearance.onClose(() -> Tooltip.uninstall(quickFixTarget, quickFixTooltip));
        quickFixFeedback.setId("code-problems-quick-fix-status");
        quickFixFeedback.setWrapText(true);
        quickFixFeedback.managedProperty().bind(quickFixFeedback.visibleProperty());
        quickFixFeedback.setVisible(false);
        var fixes = new VBox(4, quickFixTarget, quickFixFeedback);
        fixes.getStyleClass().add("code-navigation-header");
        setBottom(fixes);
        appearance.observe(this::refresh);
    }

    ReadOnlyIntegerProperty countProperty() {
        return count.getReadOnlyProperty();
    }

    void configureQuickFix(Consumer<Problem> invoke, Runnable changed) {
        quickFix.setOnAction(event -> invoke.accept(selected()));
        quickFixSelectionChanged = changed;
        list.getSelectionModel()
                .selectedItemProperty()
                .addListener((observable, previous, current) -> {
                    if (!publishing) quickFixSelectionChanged.run();
                });
    }

    Problem selected() {
        return list.getSelectionModel().getSelectedItem();
    }

    void updateQuickFix(boolean enabled, String hint) {
        quickFix.setDisable(!enabled);
        quickFixHint = hint;
        refreshQuickFix();
    }

    void setWorkspaceEditApplying(boolean applying) {
        list.setDisable(applying);
    }

    void showQuickFixStatus(String key) {
        quickFixStatus = key;
        refreshQuickFix();
    }

    private void refreshQuickFix() {
        quickFix.setText(appearance.text("code.quickFix.command"));
        quickFixTooltip.setText(
                appearance.text(quickFixHint == null ? "code.quickFix.hint" : quickFixHint));
        quickFix.setAccessibleHelp(quickFixTooltip.getText());
        quickFixFeedback.setText(quickFixStatus == null ? "" : appearance.text(quickFixStatus));
        quickFixFeedback.setVisible(quickFixStatus != null);
    }

    static State pendingForDocument(boolean available) {
        return available ? State.PENDING : State.UNAVAILABLE;
    }

    static boolean provisional(State state, boolean hasRows) {
        return hasRows && state != State.AVAILABLE && state != State.NO_DOCUMENT;
    }

    static State revalidate(State state, boolean contextCurrent) {
        return !contextCurrent && (state == State.AVAILABLE || state == State.PARTIAL)
                ? State.PENDING
                : state;
    }

    static boolean permitsQuickFix(State state, Problem problem) {
        return permitsQuickFix(state) && problem != null && problem.metadata() == null;
    }

    boolean permitsQuickFix(Problem problem) {
        return permitsQuickFix(state, problem);
    }

    static boolean permitsQuickFix(State state) {
        return state == State.AVAILABLE;
    }

    boolean contains(Problem problem) {
        return list.getItems().stream().anyMatch(current -> current == problem);
    }

    void limitations(List<String> values) {
        limitations = List.copyOf(values);
    }

    void show(String path, State state, List<Problem> problems) {
        this.path = path;
        var previousState = this.state;
        this.state = state;
        if (!list.getItems().equals(problems)) publish(problems);
        count.set(state == State.AVAILABLE ? problems.size() : -1);
        if (previousState != state) quickFixSelectionChanged.run();
        refresh();
    }

    private void publish(List<Problem> problems) {
        var selection = list.getSelectionModel();
        var previous = selection.getSelectedItem();
        int retained = previous == null ? -1 : problems.indexOf(previous);
        List<Problem> rows = problems;
        if (retained >= 0) {
            // A semantic publication can supplement an unchanged lexical diagnostic.
            rows = new ArrayList<>(problems);
            rows.set(retained, previous);
        }
        publishing = true;
        try {
            list.getItems().setAll(rows);
            if (retained >= 0) selection.select(retained);
            else selection.clearSelection();
        } finally {
            publishing = false;
        }
        if (selection.getSelectedItem() != previous) quickFixSelectionChanged.run();
    }

    private void refresh() {
        heading.setText(appearance.text("code.dock.debug.problems"));
        list.setAccessibleText(heading.getText());
        var scope = appearance.text("code.problems.scope");
        var stateText =
                switch (state) {
                    case PENDING -> appearance.text("code.language.diagnostics.pending");
                    case PARTIAL -> appearance.text("code.language.diagnostics.partial");
                    case FAILED -> appearance.text("code.language.diagnostics.failed");
                    case CANCELLED -> appearance.text("code.language.diagnostics.cancelled");
                    case UNAVAILABLE -> appearance.text("code.language.diagnostics.unavailable");
                    default -> "";
                };
        context.setText(
                (path == null ? scope : scope + " · " + path)
                        + (stateText.isEmpty() ? "" : " · " + stateText));
        if (provisional(state, !list.getItems().isEmpty()))
            context.setText(
                    context.getText()
                            + " · "
                            + appearance.text("code.language.diagnostics.provisional"));
        context.setAccessibleText(context.getText());
        var reasons =
                limitations.stream()
                        .map(value ->
                                switch (value) {
                                    case "source-context-incomplete" ->
                                            appearance.text(
                                                    "code.language.diagnostics.reason.context");
                                    case "project-surface-unavailable" ->
                                            appearance.text(
                                                    "code.language.diagnostics.reason.project");
                                    case "analysis-incomplete" ->
                                            appearance.text(
                                                    "code.language.diagnostics.reason.incomplete");
                                    default ->
                                            appearance.text(
                                                    "code.language.diagnostics.reason.unknown");
                                })
                        .distinct()
                        .toList();
        if (state == State.PARTIAL && !reasons.isEmpty())
            context.setText(context.getText() + " · " + String.join(" ", reasons));
        contextHint.setText(context.getText());
        context.setAccessibleText(context.getText());
        context.setAccessibleHelp(contextHint.getText());
        status.setText(
                appearance.text(
                        switch (state) {
                            case NO_DOCUMENT -> "code.problems.noDocument";
                            case PENDING -> "code.language.diagnostics.pending";
                            case PARTIAL -> "code.language.diagnostics.partial";
                            case FAILED -> "code.language.diagnostics.failed";
                            case CANCELLED -> "code.language.diagnostics.cancelled";
                            case UNAVAILABLE -> "code.language.diagnostics.unavailable";
                            case AVAILABLE -> "code.problems.empty";
                        }));
        list.refresh();
        refreshQuickFix();
    }

    private final class ProblemCell extends ListCell<Problem> {
        private final Label message = new Label();
        private final Label location = new Label();
        private final VBox body = new VBox(message, location);
        private final Tooltip detail = new Tooltip();
        private final javafx.scene.shape.SVGPath icon = CodeIcon.INFO_BADGE.glyph(appearance);
        private final HBox row = new HBox(6, icon, body);

        ProblemCell(Consumer<Problem> navigate) {
            message.setWrapText(true);
            location.getStyleClass().add("code-problems-location");
            detail.setWrapText(true);
            detail.setMaxWidth(480);
            body.maxWidthProperty()
                    .bind(javafx.beans.binding.Bindings.max(0, widthProperty().subtract(32)));
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && getItem() != null) {
                    navigate.accept(getItem());
                }
            });
        }

        @Override
        protected void updateItem(Problem problem, boolean empty) {
            super.updateItem(problem, empty);
            if (empty || problem == null) {
                setGraphic(null);
                setTooltip(null);
                setAccessibleText(null);
                return;
            }
            var issue = problem.diagnostic();
            var severity =
                    appearance.text(
                            "code.language.severity."
                                    + issue.severity().name().toLowerCase(Locale.ROOT));
            var badge =
                    switch (issue.severity()) {
                        case ERROR -> CodeIcon.ERROR_BADGE;
                        case WARNING -> CodeIcon.WARNING_BADGE;
                        case INFO, HINT -> CodeIcon.INFO_BADGE;
                    };
            badge.applyTo(icon, appearance);
            icon.getStyleClass()
                    .setAll(
                            "code-glyph",
                            "code-problems-severity-"
                                    + issue.severity().name().toLowerCase(Locale.ROOT));
            message.setText(
                    CodeLanguagePresentation.boundedText(
                            severity + " · " + localizedMessage(issue)));
            var code = issue.code();
            location.setText(
                    (path == null ? "" : path)
                            + (issue.start() == null
                                    ? ""
                                    : ":"
                                            + (issue.start().line() + 1)
                                            + ":"
                                            + (issue.start().character() + 1))
                            + (problem.start() >= 0 && problem.start() == problem.end()
                                    ? " · ◇"
                                    : "")
                            + (code == null || code.isBlank() ? "" : " · " + code));
            detail.setText(
                    CodeLanguagePresentation.boundedText(
                            location.getText() + "\n" + message.getText()));
            setGraphic(row);
            setTooltip(detail);
            setAccessibleText(detail.getText());
        }
    }

    private String localizedMessage(ViewDiagnostic issue) {
        var key =
                "code.diagnostic."
                        + issue.language().toLowerCase(Locale.ROOT)
                        + "."
                        + issue.template();
        var pattern = appearance.rawText(key);
        if (pattern.isEmpty()) return issue.message();
        var matcher =
                java.util.regex.Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]*)\\}")
                        .matcher(pattern.orElseThrow());
        var result = new StringBuilder();
        while (matcher.find()) {
            var value = issue.parameters().get(matcher.group(1));
            if (value == null) return issue.message();
            matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(value));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
