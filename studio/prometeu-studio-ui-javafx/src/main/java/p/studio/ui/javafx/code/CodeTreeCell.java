package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.skin.TreeCellSkin;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import p.studio.ui.javafx.appearance.AppearanceContext;

abstract class CodeTreeCell<T> extends TreeCell<T> {
    enum Status {
        ERROR(CodeIcon.ERROR_BADGE),
        WARNING(CodeIcon.WARNING_BADGE),
        CONFLICT(CodeIcon.CONFLICT_BADGE),
        MODIFIED(CodeIcon.MODIFIED_BADGE),
        READ_ONLY(CodeIcon.LOCK_BADGE);

        final CodeIcon icon;

        Status(CodeIcon icon) {
            this.icon = icon;
        }
    }

    record Row(String name, CodeIcon icon, Set<Status> statuses, List<String> details) {}

    // Use the native skin's 18-pixel leaf reservation for branches too. A fixed
    // slot avoids the skin's per-tree maximum retaining a previous zoom level.
    private static final double DISCLOSURE_SLOT = 18;

    private final AppearanceContext appearance;
    private final Label name = new Label();
    private final Tooltip hint = new Tooltip();
    private final StackPane disclosure = new StackPane();
    private final StackPane type = new StackPane();
    private final HBox statuses = new HBox();
    private final Map<Status, StackPane> badges = new EnumMap<>(Status.class);
    private final BorderPane graphic = new BorderPane(name, null, statuses, null, type);

    CodeTreeCell(AppearanceContext appearance) {
        this.appearance = appearance;
        setPrefWidth(0);
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        graphic.getStyleClass().add("code-file-row");
        graphic.setMouseTransparent(true);
        graphic.setMinWidth(0);
        type.getStyleClass().add("code-tree-type");
        type.setAlignment(Pos.CENTER);
        name.getStyleClass().add("code-file-name");
        name.textProperty().bind(textProperty());
        name.fontProperty().bind(fontProperty());
        name.setMinWidth(0);
        name.setMaxWidth(Double.MAX_VALUE);
        name.setEllipsisString("…");
        statuses.getStyleClass().add("code-tree-statuses");
        statuses.setAlignment(Pos.CENTER_RIGHT);
        for (final var status : Status.values()) {
            final var badge = new StackPane(new javafx.scene.Group(status.icon.glyph(appearance)));
            badge.getStyleClass().addAll("code-tree-status", "code-tree-" + cssName(status));
            badges.put(status, badge);
            statuses.getChildren().add(badge);
        }
        hint.setWrapText(true);
        hint.setMaxWidth(420);

        final var arrow = CodeIcon.DISCLOSURE.glyph(appearance);
        arrow.getStyleClass().add("code-tree-chevron");
        final var expandedArrow = CodeIcon.DISCLOSURE_EXPANDED.glyph(appearance);
        expandedArrow.getStyleClass().add("code-tree-chevron-expanded");
        disclosure.getStyleClass().add("code-tree-disclosure");
        disclosure.setAlignment(Pos.CENTER);
        disclosure.setMinWidth(DISCLOSURE_SLOT);
        disclosure.setPrefWidth(DISCLOSURE_SLOT);
        disclosure.setMaxWidth(DISCLOSURE_SLOT);
        expandedArrow.setVisible(false);
        treeItemProperty()
                .addListener((observable, before, item) -> {
                    arrow.visibleProperty().unbind();
                    expandedArrow.visibleProperty().unbind();
                    if (item != null) {
                        arrow.visibleProperty().bind(item.expandedProperty().not());
                        expandedArrow.visibleProperty().bind(item.expandedProperty());
                    }
                });
        disclosure
                .getChildren()
                .addAll(new javafx.scene.Group(arrow), new javafx.scene.Group(expandedArrow));
        setDisclosureNode(disclosure);
    }

    @Override
    protected TreeCellSkin<T> createDefaultSkin() {
        final var skin = new TreeCellSkin<>(this);
        skin.setIndent(DISCLOSURE_SLOT);
        return skin;
    }

    protected abstract Row describe(T item);

    @Override
    protected void updateItem(T item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setText(null);
            setGraphic(null);
            setAccessibleText(null);
            setTooltip(null);
            return;
        }

        final var row = describe(item);
        final var scale = appearance.settings().scale();
        final var glyph = row.icon().glyph(appearance);
        glyph.getStyleClass().addAll("code-tree-icon", "code-tree-icon-" + cssName(row.icon()));
        glyph.setScaleX(scale);
        glyph.setScaleY(scale);
        type.getChildren().setAll(new javafx.scene.Group(glyph));
        sizeSlot(type, 16 * scale);
        for (final var entry : badges.entrySet()) {
            final var badge = entry.getValue();
            final boolean shown = row.statuses().contains(entry.getKey());
            badge.setManaged(shown);
            badge.setVisible(shown);
            sizeSlot(badge, 12 * scale);
            badge.getChildren().getFirst().setScaleX(scale);
            badge.getChildren().getFirst().setScaleY(scale);
        }
        statuses.setManaged(!row.statuses().isEmpty());
        statuses.setVisible(!row.statuses().isEmpty());
        statuses.setSpacing(2 * scale);
        BorderPane.setMargin(name, new Insets(0, 0, 0, 4 * scale));
        BorderPane.setMargin(statuses, new Insets(0, 0, 0, 4 * scale));
        disclosure.setMinHeight(16 * scale);
        disclosure.setPrefHeight(16 * scale);
        for (final var arrow : disclosure.getChildren()) {
            arrow.setScaleX(scale);
            arrow.setScaleY(scale);
        }
        setText(row.name());
        final var details = new ArrayList<String>();
        details.add(row.name());
        details.addAll(row.details());
        final var description = String.join("\n", details);
        setAccessibleText(description);
        hint.setText(description);
        setTooltip(hint);
        setGraphic(graphic);
    }

    record Issues(int errors, int warnings) {
        static final Issues NONE = new Issues(0, 0);

        Issues add(Issues other) {
            return new Issues(errors + other.errors, warnings + other.warnings);
        }

        void describe(AppearanceContext appearance, Set<Status> statuses, List<String> details) {
            describe(
                    appearance,
                    statuses,
                    details,
                    "code.tree.descendantErrors",
                    "code.tree.descendantWarnings");
        }

        void describeAnalysis(
                AppearanceContext appearance, Set<Status> statuses, List<String> details) {
            describe(
                    appearance,
                    statuses,
                    details,
                    "code.tree.analysisErrors",
                    "code.tree.analysisWarnings");
        }

        void describeDescendantAnalysis(
                AppearanceContext appearance, Set<Status> statuses, List<String> details) {
            describe(
                    appearance,
                    statuses,
                    details,
                    "code.tree.descendantAnalysisErrors",
                    "code.tree.descendantAnalysisWarnings");
        }

        private void describe(
                AppearanceContext appearance,
                Set<Status> statuses,
                List<String> details,
                String errorKey,
                String warningKey) {
            if (errors > 0) {
                statuses.add(Status.ERROR);
                details.add(appearance.text(errorKey, errors));
            }
            if (warnings > 0) {
                statuses.add(Status.WARNING);
                details.add(appearance.text(warningKey, warnings));
            }
        }
    }

    private static void sizeSlot(StackPane slot, double size) {
        slot.setMinSize(size, size);
        slot.setPrefSize(size, size);
        slot.setMaxSize(size, size);
    }

    private static String cssName(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
