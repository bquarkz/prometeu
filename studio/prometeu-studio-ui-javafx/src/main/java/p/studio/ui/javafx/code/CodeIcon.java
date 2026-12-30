package p.studio.ui.javafx.code;

import javafx.beans.binding.Bindings;
import javafx.scene.Group;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Scale;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.PixelIcons;

public enum CodeIcon {
    OPEN,
    NEW,
    SAVE,
    FILE_SYMBOLS,
    PROJECT_SYMBOLS,
    SEARCH,
    LEARN,
    RENAME_SYMBOL,
    SAVE_ALL,
    BACK,
    FORWARD,
    HISTORY,
    BOOKMARK,
    BOOKMARK_FILLED,
    COPY,
    CUT,
    DELETE,
    EDIT,
    TILE_ERASER,
    TILE_FILL,
    TILE_FLIP_X,
    TILE_FLIP_Y,
    TILE_GRID,
    CHECK,
    UNDO,
    REDO,
    MOVE_UP,
    MOVE_DOWN,
    MOVE,
    LOCK,
    UNLOCK,
    MINIMAP,
    PASTE,
    CLIPBOARD,
    FORMAT,
    DEBUG,
    CAMERA,
    FILES,
    FILE,
    ENTRY,
    MOVE_TAB_LEFT,
    MOVE_TAB_RIGHT,
    PIN_TAB,
    UNPIN_TAB,
    CLOSE_TAB,
    EXPAND_ALL,
    COLLAPSE_ALL,
    DISCLOSURE,
    DISCLOSURE_EXPANDED,
    DEPENDENCY_SDK,
    DEPENDENCY_CORE,
    SURFACE_FILE,
    SUPPORT_FILE,
    ENTRYPOINT_FILE,
    LOCK_BADGE,
    ERROR_BADGE,
    WARNING_BADGE,
    INFO_BADGE,
    CONFLICT_BADGE,
    MODIFIED_BADGE,
    MODULE,
    SURFACE_BADGE,
    SUPPORT_BADGE,
    ENTRYPOINT_BADGE,
    ADD,
    REMOVE,
    PLAY,
    PAUSE,
    STOP,
    LOOP,
    SELECT_ALL,
    SELECT_NONE,
    SELECT_USED,
    REFRESH,
    REFRESH_CIRCLE,
    SOLUTION,
    DEPENDENCIES,
    RIGHT_TOP,
    RIGHT_BOTTOM,
    ANALYSIS,
    PROBLEMS,
    LOGS,
    FILTER,
    REVEAL;

    public StackPane graphic(AppearanceContext appearance) {
        var symbol = new SVGPath();
        applyTo(symbol, appearance);
        symbol.getStyleClass().addAll("studio-icon-glyph", "studio-icon-" + colorRole());
        var glyphScale =
                Bindings.createDoubleBinding(
                        () -> 20.0 * appearance.settings().scale() / 24.0,
                        appearance.settingsProperty());
        symbol.scaleXProperty().bind(glyphScale);
        symbol.scaleYProperty().bind(glyphScale);
        var graphic = new StackPane(new Group(symbol));
        graphic.getStyleClass().add("code-icon");
        graphic.setMouseTransparent(true);
        var scale =
                Bindings.createDoubleBinding(
                        () -> appearance.settings().scale(), appearance.settingsProperty());
        graphic.minWidthProperty().bind(scale.multiply(22));
        graphic.minHeightProperty().bind(scale.multiply(22));
        graphic.prefWidthProperty().bind(scale.multiply(22));
        graphic.prefHeightProperty().bind(scale.multiply(22));
        graphic.maxWidthProperty().bind(scale.multiply(22));
        graphic.maxHeightProperty().bind(scale.multiply(22));
        return graphic;
    }

    private String colorRole() {
        return switch (this) {
            case NEW, ADD, PLAY, CHECK, SELECT_USED, SELECT_ALL -> "create";
            case DELETE, REMOVE, STOP, ERROR_BADGE, CONFLICT_BADGE -> "danger";
            case OPEN,
                    FILES,
                    FILE,
                    FILE_SYMBOLS,
                    SURFACE_FILE,
                    SUPPORT_FILE,
                    ENTRYPOINT_FILE,
                    ENTRY,
                    SAVE,
                    SAVE_ALL ->
                    "file";
            case EDIT, RENAME_SYMBOL, FORMAT, CUT, COPY, PASTE, CLIPBOARD, UNDO, REDO -> "edit";
            case DEBUG, DEPENDENCIES, DEPENDENCY_SDK, DEPENDENCY_CORE, MODULE, SOLUTION, ANALYSIS ->
                    "analysis";
            case WARNING_BADGE, PROBLEMS, PAUSE, LOCK, LOCK_BADGE, UNLOCK -> "warning";
            case BACK,
                    FORWARD,
                    MOVE_UP,
                    MOVE_DOWN,
                    MOVE,
                    MOVE_TAB_LEFT,
                    MOVE_TAB_RIGHT,
                    REVEAL,
                    REFRESH,
                    REFRESH_CIRCLE,
                    LOOP,
                    LOGS,
                    FILTER,
                    PROJECT_SYMBOLS,
                    SEARCH,
                    MINIMAP,
                    HISTORY,
                    BOOKMARK,
                    BOOKMARK_FILLED ->
                    "navigation";
            default -> "neutral";
        };
    }

    SVGPath glyph(AppearanceContext appearance) {
        var shape = new SVGPath();
        applyTo(shape, appearance);
        double size =
                switch (this) {
                    case DISCLOSURE, DISCLOSURE_EXPANDED -> 13.0;
                    case LOCK_BADGE,
                            ERROR_BADGE,
                            WARNING_BADGE,
                            INFO_BADGE,
                            CONFLICT_BADGE,
                            MODIFIED_BADGE,
                            SURFACE_BADGE,
                            SUPPORT_BADGE,
                            ENTRYPOINT_BADGE ->
                            10.0;
                    default -> 16.0;
                };
        shape.getTransforms().add(new Scale(size / 24.0, size / 24.0, 0, 0));
        shape.getStyleClass().add("code-glyph");
        return shape;
    }

    void applyTo(SVGPath shape, AppearanceContext appearance) {
        shape.contentProperty().unbind();
        shape.contentProperty()
                .bind(
                        Bindings.createStringBinding(
                                () -> PixelIcons.path(name(), appearance.settings().iconSet()),
                                appearance.settingsProperty()));
    }
}
