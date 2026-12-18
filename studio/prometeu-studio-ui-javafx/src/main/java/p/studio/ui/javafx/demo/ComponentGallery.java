package p.studio.ui.javafx.demo;

import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.code.CodeWorkspacePreview;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.shell.MinimalShell;

/** Development-only specimens. This is a separate launch, never a product workspace. */
public final class ComponentGallery extends VBox {
    private final StudioTextField name = new StudioTextField();
    private final StudioFeedback feedback;

    public ComponentGallery(AppearanceContext context) {
        super(22);
        setMinWidth(0);
        getStyleClass().add("studio-gallery");
        context.attach(this);
        var typeface =
                new StudioSelect<>(context, "font.label", Typeface::family, Typeface.values());
        typeface.setId("font-select");
        typeface.connect(
                () -> context.settings().typeface(),
                value -> context.update(context.settings().withTypeface(value)));
        var scale =
                new StudioSelect<>(
                        context,
                        "scale.label",
                        value -> context.text("scale.value", value),
                        .75,
                        1.,
                        1.25,
                        1.5,
                        2.);
        scale.setId("gallery-scale-select");
        scale.connect(
                () -> context.settings().scale(),
                value -> context.update(context.settings().withScale(value)));
        getChildren()
                .add(
                        new FlowPane(
                                20,
                                16,
                                MinimalShell.labeled(context, "font.label", typeface),
                                MinimalShell.labeled(context, "scale.label", scale)));
        StudioButton apply = new StudioButton(context, "action.apply", true);
        apply.setId("apply");
        StudioButton reset = new StudioButton(context, "action.reset", false);
        reset.setId("reset");
        StudioButton disabled = new StudioButton(context, "action.unavailable", false);
        disabled.setDisable(true);
        StudioToggle toggle = new StudioToggle(context, "toggle.enabled");
        toggle.setSelected(true);
        FlowPane buttons = new FlowPane(12, 14, apply, reset, disabled, toggle);
        name.setId("sample-name");
        name.setText("Prometeu");
        context.observe(() -> name.setAccessibleText(context.text("field.name")));
        feedback = new StudioFeedback(context);
        feedback.setId("feedback");
        feedback.setProgress(.6);
        apply.setOnAction(event -> {
            boolean invalid = name.getText().isBlank();
            name.setError(invalid);
            feedback.show(
                    invalid ? "feedback.required" : "feedback.applied", invalid, name.getText());
        });
        reset.setOnAction(event -> {
            name.setText("Prometeu");
            name.setError(false);
            feedback.show("feedback.reset", false);
        });
        VBox samples =
                new VBox(
                        18,
                        new StudioText(context, "components.title").title(),
                        buttons,
                        MinimalShell.labeled(context, "field.name", name),
                        feedback);
        StudioPanel panel = new StudioPanel(samples);
        panel.getStyleClass().add("specimen-panel");
        getChildren().add(panel);
        getChildren().add(new CodeWorkspacePreview(context));
        getChildren().add(new ConversationGallery(context));
        getChildren().add(new StudioText(context, "fonts.title").title());
        TextArea text = new TextArea();
        text.setId("comparison-input");
        text.setWrapText(true);
        text.setPrefRowCount(3);
        text.setMinWidth(0);
        boolean[] updating = {false};
        context.observe(() -> {
            updating[0] = true;
            if (!Boolean.TRUE.equals(text.getProperties().get("edited")))
                text.setText(context.text("fonts.sample"));
            text.setAccessibleText(context.text("fonts.input"));
            updating[0] = false;
        });
        text.textProperty()
                .addListener((o, b, a) -> {
                    if (!updating[0]) text.getProperties().put("edited", true);
                });
        getChildren().add(MinimalShell.labeled(context, "fonts.input", text));
        for (Typeface face : Typeface.values()) {
            Label specimen = new Label();
            specimen.setWrapText(true);
            specimen.textProperty().bind(text.textProperty());
            Label glyphs =
                    new Label(
                            "Aa Bb · á à â ã é ê í ó ô õ ú ç\nIl1 O0 · 0123456789 · {} [] () <> != == + - * /");
            glyphs.setWrapText(true);
            context.observe(() -> {
                String style =
                        "-fx-font-family: '"
                                + context.family(face)
                                + "'; -fx-font-size: "
                                + 16.5 * context.settings().scale()
                                + "px;";
                specimen.setStyle(style);
                glyphs.setStyle(style);
            });
            context.onClose(() -> specimen.textProperty().unbind());
            VBox fontSample = new VBox(10, new Label(face.family()), specimen, glyphs);
            fontSample.getStyleClass().add("font-sample");
            getChildren().add(fontSample);
        }
        getChildren().add(new StudioText(context, "fonts.licenses"));
    }

    public StudioTextField nameField() {
        return name;
    }

    public StudioFeedback feedback() {
        return feedback;
    }
}
