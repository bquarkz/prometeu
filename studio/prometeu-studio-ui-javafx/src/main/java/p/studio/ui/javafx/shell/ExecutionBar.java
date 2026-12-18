package p.studio.ui.javafx.shell;

import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.text.Text;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Keeps navigation on the left and a stable command pair on the right. */
public final class ExecutionBar extends Region {
    private static final double GAP = 12;
    private final MenuBar navigation;
    private final HBox commands;

    public ExecutionBar(
            AppearanceContext context, MenuBar navigation, ButtonBase play, ButtonBase pause) {
        this(context, navigation, play, null, pause);
    }

    public ExecutionBar(
            AppearanceContext context,
            MenuBar navigation,
            ButtonBase play,
            ButtonBase debug,
            ButtonBase pause) {
        this.navigation = navigation;
        commands = debug == null ? new HBox(10, play, pause) : new HBox(10, debug, play, pause);
        commands.setAlignment(Pos.CENTER);
        getChildren().addAll(navigation, commands);
        getStyleClass().add("studio-execution-bar");
        setId("execution-toolbar");
        Runnable measure =
                () -> {
                    double width = 0;
                    for (var button : new ButtonBase[] {play, pause})
                        for (String key :
                                new String[] {
                                    "play.start", "play.stop", "play.pause", "play.resume"
                                }) {
                            var text = new Text(context.text(key));
                            text.setFont(button.getFont());
                            width =
                                    Math.max(
                                            width,
                                            text.getLayoutBounds().getWidth()
                                                    + button.getPadding().getLeft()
                                                    + button.getPadding().getRight()
                                                    + 12);
                        }
                    double slot = Math.ceil(width);
                    for (var button : new ButtonBase[] {play, pause}) {
                        button.setMinWidth(slot);
                        button.setPrefWidth(slot);
                        button.setMaxWidth(slot);
                    }
                    requestLayout();
                };
        ChangeListener<Object> changed = (o, a, b) -> measure.run();
        play.fontProperty().addListener(changed);
        pause.fontProperty().addListener(changed);
        play.paddingProperty().addListener(changed);
        pause.paddingProperty().addListener(changed);
        context.observe(measure);
        context.onClose(() -> {
            play.fontProperty().removeListener(changed);
            pause.fontProperty().removeListener(changed);
            play.paddingProperty().removeListener(changed);
            pause.paddingProperty().removeListener(changed);
        });
    }

    private boolean beside(double width) {
        return width >= navigation.prefWidth(-1) + GAP + commands.prefWidth(-1);
    }

    @Override
    public javafx.geometry.Orientation getContentBias() {
        return javafx.geometry.Orientation.HORIZONTAL;
    }

    @Override
    protected double computeMinWidth(double height) {
        return snappedLeftInset()
                + snappedRightInset()
                + Math.max(navigation.minWidth(-1), commands.minWidth(-1));
    }

    @Override
    protected double computePrefWidth(double height) {
        return snappedLeftInset()
                + snappedRightInset()
                + navigation.prefWidth(-1)
                + GAP
                + commands.prefWidth(-1);
    }

    @Override
    protected double computePrefHeight(double width) {
        double inner =
                width < 0
                        ? computePrefWidth(-1)
                        : Math.max(0, width - snappedLeftInset() - snappedRightInset());
        double menu = navigation.prefHeight(inner), buttons = commands.prefHeight(-1);
        return snappedTopInset()
                + snappedBottomInset()
                + (beside(inner) ? Math.max(menu, buttons) : menu + 4 + buttons);
    }

    @Override
    protected void layoutChildren() {
        double x = snappedLeftInset(),
                y = snappedTopInset(),
                width = Math.max(0, getWidth() - x - snappedRightInset());
        double menuWidth = Math.min(width, navigation.prefWidth(-1)),
                menuHeight = navigation.prefHeight(menuWidth);
        double commandWidth = commands.prefWidth(-1),
                commandHeight = commands.prefHeight(commandWidth);
        boolean oneRow = beside(width);
        double rowHeight = Math.max(menuHeight, commandHeight);
        navigation.resizeRelocate(
                x, y + (oneRow ? (rowHeight - menuHeight) / 2 : 0), menuWidth, menuHeight);
        commands.resizeRelocate(
                x + width - commandWidth,
                y + (oneRow ? (rowHeight - commandHeight) / 2 : menuHeight + 4),
                commandWidth,
                commandHeight);
    }
}
