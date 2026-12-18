package p.studio.ui.javafx.play;

import java.util.List;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import p.studio.api.execution.ExecutionDiagnostic;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Static values resolved by the execution service; no document or filesystem access. */
public final class RuntimeDiagnosticsPane extends VBox {
    private final AppearanceContext context;
    private final VBox content = new VBox(10);
    private List<ExecutionDiagnostic> displayed = List.of();

    public RuntimeDiagnosticsPane(AppearanceContext context) {
        this.context = context;
        setId("runtime-diagnostics");
        getStyleClass().add("runtime-diagnostics");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setMinHeight(0);
        scroll.setPrefHeight(240);
        getChildren().add(scroll);
        setMinHeight(0);
        setMaxHeight(USE_PREF_SIZE);
        context.observe(this::render);
    }

    public void show(List<ExecutionDiagnostic> diagnostics) {
        if (displayed.equals(diagnostics)) return;
        displayed = List.copyOf(diagnostics);
        render();
    }

    private void render() {
        boolean present = !displayed.isEmpty();
        setVisible(present);
        setManaged(present);
        content.getChildren().clear();
        if (!present) return;
        content.setPadding(new Insets(10));
        for (int index = 0; index < displayed.size(); index++) {
            var value = displayed.get(index);
            var fault = value.fault();
            var excerpt = value.excerpt();
            String suffix = index == 0 ? "" : "-" + index;
            var category =
                    label(
                            context.text("diagnostic.kind." + fault.kind()),
                            "runtime-diagnostic-category" + suffix);
            category.getStyleClass().add("runtime-diagnostic-category");
            var message = label(fault.message(), "runtime-diagnostic-message" + suffix);
            var location =
                    label(
                            excerpt.availability().equals("available")
                                    ? context.text(
                                            "diagnostic.location",
                                            excerpt.logicalPath(),
                                            Integer.toString(excerpt.line()),
                                            Integer.toString(excerpt.column()),
                                            context.text(
                                                    "diagnostic.source." + excerpt.sourceKind()))
                                    : context.text(
                                            "diagnostic.unavailable." + excerpt.availability()),
                            "runtime-diagnostic-location" + suffix);
            var card = new VBox(5, category, message, location);
            if (!excerpt.revision().isEmpty()) {
                var revision =
                        label(
                                context.text(
                                        "diagnostic.revision",
                                        excerpt.revision().substring(0, 12),
                                        shortIdentity(excerpt.buildId()),
                                        shortIdentity(fault.runId())),
                                "runtime-diagnostic-revision" + suffix);
                revision.setAccessibleText(
                        context.text(
                                "diagnostic.revision",
                                excerpt.revision(),
                                excerpt.buildId(),
                                fault.runId()));
                var source = label(excerpt.text(), "runtime-diagnostic-source" + suffix);
                source.setWrapText(false);
                var sourceScroll = new ScrollPane(source);
                sourceScroll.setFitToHeight(true);
                sourceScroll.setMinHeight(0);
                card.getChildren().addAll(revision, sourceScroll);
            }
            if (fault.truncated() || excerpt.truncated())
                card.getChildren()
                        .add(
                                label(
                                        context.text("diagnostic.truncated"),
                                        "runtime-diagnostic-truncated" + suffix));
            content.getChildren().add(card);
        }
    }

    private static String shortIdentity(String value) {
        return value.substring(0, Math.min(8, value.length()));
    }

    private static Label label(String text, String id) {
        var label = new Label(text);
        label.setId(id);
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setAccessibleText(text);
        return label;
    }
}
