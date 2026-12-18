package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import p.studio.api.session.ProjectDocuments.WorkspaceFileEdit;
import p.studio.api.session.ProjectDocuments.WorkspaceTextEdit;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeWorkspaceEditPreview extends VBox {
    private final ComboBox<String> paths = new ComboBox<>();
    private final ComboBox<String> ranges = new ComboBox<>();
    private final TextArea before;
    private final TextArea after;

    CodeWorkspaceEditPreview(
            AppearanceContext appearance, String controlId, List<WorkspaceFileEdit> files) {
        super(8);
        before = textArea(controlId + "-before");
        after = textArea(controlId + "-after");
        String codeFont = "-fx-font-family: '" + appearance.editorFamily() + "';";
        before.setStyle(codeFont);
        after.setStyle(codeFont);
        var fileLabel = new Label(appearance.text("code.workspaceEdit.file"));
        var rangeLabel = new Label(appearance.text("code.workspaceEdit.change"));
        fileLabel.setLabelFor(paths);
        rangeLabel.setLabelFor(ranges);
        paths.setId(controlId + "-files");
        ranges.setId(controlId + "-ranges");
        paths.setMaxWidth(Double.MAX_VALUE);
        ranges.setMaxWidth(Double.MAX_VALUE);
        for (var file : files) {
            paths.getItems()
                    .add(
                            appearance.text(
                                    "code.workspaceEdit.fileSummary",
                                    file.path(),
                                    file.edits().size()));
        }
        var comparison =
                new SplitPane(
                        column(appearance.text("code.workspaceEdit.before"), before),
                        column(appearance.text("code.workspaceEdit.after"), after));
        VBox.setVgrow(comparison, Priority.ALWAYS);
        getChildren().addAll(fileLabel, paths, rangeLabel, ranges, comparison);
        setPrefSize(840, 420);
        paths.getSelectionModel()
                .selectedIndexProperty()
                .addListener((observable, old, selected) -> {
                    if (selected.intValue() >= 0)
                        display(appearance, files.get(selected.intValue()));
                });
        paths.getSelectionModel().selectFirst();
    }

    private void display(AppearanceContext appearance, WorkspaceFileEdit file) {
        var edits =
                file.edits().stream()
                        .sorted(Comparator.comparingInt(WorkspaceTextEdit::start))
                        .toList();
        var replacement = new StringBuilder(file.text().length());
        var positions = new ArrayList<Integer>();
        var labels = new ArrayList<String>();
        int previous = 0;
        int line = 1;
        int lineStart = 0;
        int scanned = 0;
        for (var edit : edits) {
            for (; scanned < edit.start(); scanned++) {
                if (file.text().charAt(scanned) == '\n') {
                    line++;
                    lineStart = scanned + 1;
                }
            }
            labels.add(
                    appearance.text(
                            "code.workspaceEdit.location", line, edit.start() - lineStart + 1));
            replacement.append(file.text(), previous, edit.start());
            positions.add(replacement.length());
            replacement.append(edit.newText());
            previous = edit.end();
        }
        before.setText(file.text());
        after.setText(replacement.append(file.text(), previous, file.text().length()).toString());
        // Keep only the handler for the displayed file.
        ranges.setOnAction(null);
        ranges.getItems().setAll(labels);
        Runnable reveal =
                () -> {
                    int index = ranges.getSelectionModel().getSelectedIndex();
                    if (index < 0) return;
                    var edit = edits.get(index);
                    before.selectRange(edit.start(), edit.end());
                    int start = positions.get(index);
                    after.selectRange(start, start + edit.newText().length());
                };
        ranges.setOnAction(event -> reveal.run());
        ranges.getSelectionModel().selectFirst();
        reveal.run();
    }

    private static VBox column(String title, TextArea area) {
        var label = new Label(title);
        label.setLabelFor(area);
        var panel = new VBox(4, label, area);
        panel.setMinWidth(0);
        VBox.setVgrow(area, Priority.ALWAYS);
        return panel;
    }

    private static TextArea textArea(String id) {
        var area = new TextArea();
        area.setId(id);
        area.getStyleClass().add("studio-field");
        area.setEditable(false);
        area.setWrapText(false);
        return area;
    }
}
