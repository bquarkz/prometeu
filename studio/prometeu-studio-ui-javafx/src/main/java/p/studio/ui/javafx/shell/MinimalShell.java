package p.studio.ui.javafx.shell;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.i18n.StudioLanguage;

/** Shared shell: identity, presentation selectors and a workspace supplied by its coordinator. */
public final class MinimalShell extends BorderPane {
    private final StackPane workspace;
    private final StudioSelect<Theme> theme;
    private final StudioSelect<StudioLanguage> language;

    public MinimalShell(AppearanceContext context) {
        this(context, true);
    }

    /** Product shell delegates navigation and presentation preferences to its coordinator. */
    public MinimalShell(AppearanceContext context, boolean foundationSelectors) {
        workspace = foundationSelectors ? new StudioPanel() : new StackPane();
        setId("studio-shell");
        getStyleClass().add("studio-shell");
        context.attach(this);
        if (!foundationSelectors) {
            getStyleClass().add("studio-project-shell");
            setMinSize(0, 0);
            workspace.setMinSize(0, 0);
        }
        theme =
                new StudioSelect<>(
                        context,
                        "theme.label",
                        item ->
                                item.isInstalled()
                                        ? item.labelKey()
                                        : context.text(item.labelKey()),
                        Theme.values());
        theme.setId("theme-select");
        theme.connect(
                () -> context.settings().theme(),
                value -> context.update(context.settings().withTheme(value)));
        language =
                new StudioSelect<>(
                        context, "language.label", StudioLanguage::label, StudioLanguage.values());
        language.setId("language-select");
        language.connect(
                () -> context.settings().language(),
                value -> context.update(context.settings().withLanguage(value)));
        var typeface =
                new StudioSelect<Typeface>(
                        context, "font.label", Typeface::family, Typeface.values());
        typeface.setId("typeface-select");
        typeface.connect(
                () -> context.settings().typeface(),
                value -> context.update(context.settings().withTypeface(value)));
        var scale =
                new StudioSelect<Double>(
                        context,
                        "scale.label",
                        value -> context.text("scale.value", value),
                        .75,
                        1.0,
                        1.25,
                        1.5,
                        2.0);
        scale.setId("scale-select");
        scale.connect(
                () -> context.settings().scale(),
                value -> context.update(context.settings().withScale(value)));
        HBox identity = new HBox(12, new StudioIcon(), new StudioText(context, "brand").title());
        identity.setAlignment(Pos.CENTER_LEFT);
        FlowPane selectors =
                new FlowPane(
                        18,
                        14,
                        labeled(context, "theme.label", theme),
                        labeled(context, "language.label", language),
                        labeled(context, "font.label", typeface),
                        labeled(context, "scale.label", scale));
        selectors.setPrefWrapLength(680);
        PresentationToolbar toolbar = new PresentationToolbar(identity, selectors);
        if (foundationSelectors) setTop(toolbar);
        workspace.setId("empty-workspace");
        workspace.getStyleClass().add("workspace");
        context.observe(() -> workspace.setAccessibleText(context.text("workspace.empty")));
        setMargin(workspace, foundationSelectors ? new Insets(18, 18, 0, 18) : new Insets(18));
        setCenter(workspace);
    }

    public static VBox labeled(AppearanceContext context, String key, Node input) {
        Label label = new StudioText(context, key);
        label.setLabelFor(input);
        VBox box = new VBox(6, label, input);
        box.setFillWidth(true);
        return box;
    }

    public StackPane workspace() {
        return workspace;
    }

    public StudioSelect<Theme> themeSelector() {
        return theme;
    }

    public StudioSelect<StudioLanguage> languageSelector() {
        return language;
    }
}
