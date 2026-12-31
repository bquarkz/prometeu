package p.studio.ui.javafx.arenas;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.BehaviourReferenceProperty;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.IntegerProperty;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.GameObjectDocument;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.StudioText;

final class GameObjectInspector extends ScrollPane {
    private static final PseudoClass OVERRIDDEN = PseudoClass.getPseudoClass("overridden");
    private final AppearanceContext context;
    private final TextField name = input("inspected-name");
    private final Label id = value("inspected-id");
    private final Label arena = value("inspected-arena");
    private final TextField x = input("transform-x");
    private final TextField y = input("transform-y");
    private final VBox behaviours = new VBox();
    private final Button attach = new Button();
    private final Map<PropertyKey, IntegerEditor> propertyEditors = new LinkedHashMap<>();
    private final Map<PropertyKey, VectorEditor> vectorEditors = new LinkedHashMap<>();
    private final Map<PropertyKey, ReferenceEditor> referenceEditors = new LinkedHashMap<>();
    private final Map<PropertyKey, BankMemberPicker> bankEditors = new LinkedHashMap<>();
    private final Map<String, List<javafx.scene.Node>> behaviourValidationNodes =
            new LinkedHashMap<>();
    private boolean arenaBanksLoaded;
    private List<GameObject> composition = List.of();
    private final VBox fields;
    private final VBox spatial;
    private final boolean sourceEditor;
    private final Button openPrefab = new Button();
    private Button uiCommit;
    private final Button resetPosition = new Button();
    private final VBox sourceRow;
    private final Button apply = new Button();
    private final StudioText invalid;
    private GameObject current;
    private final Supplier<AppearanceContext> dialogs;
    private final Executor worker;
    private p.studio.api.assets.GlyphBanks glyphBanks;
    private final Consumer<Throwable> report;
    private GameObjectDocument document;
    private Consumer<Supplier<List<GameObject>>> write;
    private BehaviourPicker picker;
    private boolean filling;
    private boolean draftChanged;
    private boolean tileDraftChanged;
    private Runnable draftCleared = () -> {};
    private p.studio.api.project.SceneTilemap inspectedTilemap;
    private TextField inspectedTilemapX, inspectedTilemapY;
    private BiConsumer<String, String> openBehaviourSource = (module, type) -> {};

    private record ExpansionKey(
            boolean ui,
            boolean prefab,
            String owner,
            String object,
            String attachment,
            boolean local) {}

    private final Set<ExpansionKey> collapsedBehaviours = new java.util.HashSet<>();

    private record BehaviourHeader(HBox row, Button toggle, Button source, Label name) {}

    private record BehaviourDrag(Object group, int index, IntConsumer move) {}

    private BehaviourDrag draggedBehaviour;
    private String inspectedObjectKey;
    private String pendingScrollKey;
    private double pendingScrollValue;

    GameObjectInspector(
            AppearanceContext context,
            Supplier<AppearanceContext> dialogs,
            Executor worker,
            Consumer<Throwable> report,
            boolean sourceEditor) {
        this.dialogs = dialogs;
        this.worker = worker;
        this.report = report;
        this.context = context;
        this.sourceEditor = sourceEditor;
        setId("game-object-inspector");
        setMinSize(0, 0);
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setVbarPolicy(ScrollBarPolicy.AS_NEEDED);
        context.bindText(openPrefab, "arenas.openPrefab");
        openPrefab.setGraphic(ArenaIcon.of("prefab", context));
        openPrefab.setId("open-prefab");
        openPrefab.disableProperty().bind(apply.visibleProperty());
        sourceRow = new VBox(openPrefab);
        sourceRow.managedProperty().bind(sourceRow.visibleProperty());
        var identity = new VBox(6, identityRow(name, id, "inspected-copy-id"), sourceRow);
        identity.getStyleClass().add("arena-identity");
        spatial =
                new VBox(
                        property(
                                "arenas.position",
                                vectorPair(x, y, Integer.MIN_VALUE, Integer.MAX_VALUE)),
                        resetPosition);
        resetPosition.setId("transform-position-reset");
        resetPosition.getStyleClass().add("arena-field-reset");
        resetPosition.managedProperty().bind(resetPosition.visibleProperty());
        resetPosition.disableProperty().bind(apply.visibleProperty());
        resetPosition.setOnAction(event -> {
            var object = current;
            if (object == null || object.positionInheritance() == null) return;
            var target = document;
            write.accept(() ->
                    target.movePositions(
                            List.of(
                                    new GameObjectDocument.PositionChange(
                                            object, object.positionInheritance().source(), true))));
        });
        spatial.getStyleClass().add("arena-property-group");
        configureAttach(attach);
        attach.setOnAction(event -> chooseBehaviour());
        context.onClose(() -> {
            if (picker != null) picker.hide();
        });
        attach.disableProperty().bind(apply.visibleProperty());
        behaviours.setId("inspected-behaviours");
        behaviours.getStyleClass().add("arena-behaviour-list");
        invalid = new StudioText(context, "arenas.invalidFields");
        invalid.getStyleClass().add("arena-invalid");
        invalid.managedProperty().bind(invalid.visibleProperty());
        context.bindText(apply, "arenas.apply");
        apply.setId("inspector-apply");
        apply.getStyleClass().add("arena-apply");
        apply.setMaxWidth(Double.MAX_VALUE);
        apply.managedProperty().bind(apply.visibleProperty());
        apply.setOnAction(event -> submit());
        fields =
                new VBox(
                        identity,
                        section("arenas.transform", "transform", spatial),
                        invalid,
                        behaviourSection(behaviours, attach),
                        apply);
        fields.getStyleClass().add("studio-inspector-fields");
        for (var input : List.of(name, x, y)) {
            ArenaMenus.installTextMenu(input, context);
            input.textProperty().addListener((o, before, after) -> validate());
            input.setOnAction(event -> submit());
        }
        context.observe(() -> {
            setAccessibleText(context.text("arenas.inspector"));
            for (var coordinate : List.of(x, y)) {
                coordinate.setAccessibleText(
                        context.text("arenas.position") + (coordinate == x ? " X" : " Y"));
            }
        });
    }

    void glyphBanks(p.studio.api.assets.GlyphBanks banks) {
        this.glyphBanks = banks;
    }

    private void chooseBehaviour() {
        var object = current;
        var target = document;
        if (object == null) return;
        if (picker != null) picker.hide();
        var popup =
                new BehaviourPicker(
                        dialogs.get(),
                        object.name(),
                        type -> {
                            if (current == object)
                                write.accept(() -> target.attach(object.id(), type));
                        });
        picker = popup;
        popup.addEventHandler(
                javafx.stage.WindowEvent.WINDOW_HIDDEN,
                e -> {
                    if (picker == popup) picker = null;
                });
        popup.open(attach);
        CompletableFuture.supplyAsync(target::behaviourCatalog, worker)
                .whenCompleteAsync(
                        (catalog, error) -> {
                            if (!popup.isShowing()) return;
                            if (error == null) popup.populate(catalog, object::hasAttachment);
                            else {
                                popup.hide();
                                report.accept(error);
                            }
                        },
                        Platform::runLater);
    }

    private void confirmRemove(GameObject object, String type, boolean inherited) {
        var target = document;
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        var child =
                ArenaMenus.prepare(
                        dialog, getScene().getWindow(), dialogs.get(), "detach", "detach");
        var pane = dialog.getDialogPane();
        pane.setId("arena-remove-behaviour-dialog");
        String message =
                sourceEditor
                        ? "arenas.confirmRemoveSource"
                        : inherited
                                ? "arenas.confirmRemoveInherited"
                                : "arenas.confirmRemoveBehaviour";
        dialog.setContentText(child.text(message, type, object.name(), arena.getText()));
        ((Button) pane.lookupButton(ButtonType.OK)).setDefaultButton(false);
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        dialog.setOnHidden(event -> {
            child.close();
            if (!context.isClosed() && current == object && dialog.getResult() == ButtonType.OK)
                write.accept(() ->
                        inherited
                                ? target.setInheritedBehaviourRemoved(object, type, true)
                                : target.detach(object.id(), type));
        });
        dialog.show();
    }

    void onOpenPrefab(Runnable open) {
        openPrefab.setOnAction(e -> open.run());
    }

    void onOpenBehaviourSource(BiConsumer<String, String> open) {
        openBehaviourSource = java.util.Objects.requireNonNull(open);
    }

    private TitledPane section(String key, String icon, Region content) {
        var pane = new TitledPane();
        pane.setGraphic(ArenaIcon.of(icon, context));
        pane.setContent(content);
        pane.textProperty().bind(context.settingsProperty().map(settings -> context.text(key)));
        pane.setAnimated(false);
        pane.setMinWidth(0);
        pane.getStyleClass().add("arena-section");
        return pane;
    }

    private void configureAttach(Button button) {
        button.setId("attach-behaviour");
        button.setGraphic(ArenaIcon.of("plus", context));
        button.getStyleClass().add("arena-behaviour-add-action");
        button.setMinWidth(Region.USE_PREF_SIZE);
        var tooltip = new Tooltip();
        tooltip.textProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.attachBehaviour")));
        button.accessibleTextProperty().bind(tooltip.textProperty());
        button.setTooltip(tooltip);
        button.addEventHandler(
                javafx.scene.input.MouseEvent.MOUSE_CLICKED, javafx.event.Event::consume);
    }

    private TitledPane behaviourSection(Region content, Button action) {
        var pane = new TitledPane();
        pane.setId("behaviours-section");
        var title = new Label();
        title.setId("behaviours-section-title");
        title.textProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.behaviours")));
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var header = new HBox(6, ArenaIcon.of("script", context), title, spacer, action);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setMinWidth(0);
        header.prefWidthProperty().bind(Bindings.max(0, pane.widthProperty().subtract(40)));
        pane.setGraphic(header);
        pane.setContent(content);
        pane.setAnimated(false);
        pane.setMinWidth(0);
        pane.getStyleClass().add("arena-section");
        return pane;
    }

    private static TextField input(String id) {
        var field = new TextField();
        field.setId(id);
        field.setMinWidth(0);
        field.setPrefColumnCount(4);
        field.getStyleClass().add("arena-input");
        return field;
    }

    private static Label value(String id) {
        var label = new Label();
        label.setId(id);
        label.setMinWidth(0);
        label.setWrapText(true);
        return label;
    }

    private StudioText caption(String key) {
        var label = new StudioText(context, key);
        label.getStyleClass().add("arena-caption");
        return label;
    }

    private HBox identityRow(TextField field, Label idValue, String buttonId) {
        var copy = new Button("ID");
        copy.setId(buttonId);
        copy.getStyleClass().add("arena-id-copy");
        copy.accessibleTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.copyObjectId")));
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(idValue.textProperty());
        copy.setTooltip(tooltip);
        copy.setOnAction(event -> {
            var contents = new ClipboardContent();
            contents.putString(idValue.getText());
            Clipboard.getSystemClipboard().setContent(contents);
        });
        field.accessibleTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.name")));
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        var row = new HBox(6, ArenaIcon.of("object", context), field, copy);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private VBox property(String key, Region editor) {
        var title = caption(key);
        title.setLabelFor(editor);
        return new VBox(3, title, editor);
    }

    private static HBox axis(String axis, TextField field) {
        var letter = new Label(axis);
        letter.getStyleClass().add("X".equals(axis) ? "arena-axis-x" : "arena-axis-y");
        letter.setLabelFor(field);
        var box = new HBox(3, letter, field);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMinWidth(0);
        box.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(field, Priority.ALWAYS);
        return box;
    }

    private static HBox pair(Region first, Region second) {
        HBox.setHgrow(first, Priority.ALWAYS);
        HBox.setHgrow(second, Priority.ALWAYS);
        return new HBox(6, first, second);
    }

    private HBox vectorPair(TextField first, TextField second, int minimum, int maximum) {
        return pair(
                IntegerStepper.axis("X", first, context, minimum, maximum),
                IntegerStepper.axis("Y", second, context, minimum, maximum));
    }

    void showArena(String name, boolean auto, boolean initial, Consumer<Boolean> change) {
        clear();
        var title = value("inspected-arena-name");
        title.setText(name);
        var mode = new ComboBox<String>();
        mode.setId("arena-entry-mode");
        mode.getItems().setAll(context.text("arenas.auto"), context.text("arenas.manual"));
        mode.getSelectionModel().select(initial || auto ? 0 : 1);
        mode.setDisable(initial);
        mode.setMaxWidth(Double.MAX_VALUE);
        mode.setOnAction(e -> change.accept(mode.getSelectionModel().getSelectedIndex() == 0));
        var details = new VBox(8, title, property("arenas.entryMode", mode));
        if (initial) details.getChildren().add(caption("arenas.initialAuto"));
        setContent(section("arenas.arena", "arena", details));
    }

    void clear() {
        tileDraftChanged = false;
        inspectedTilemap = null;
        show(null, null, null, null, List.of(), Map.of(), null);
    }

    void showTilemap(
            p.studio.api.project.SceneTilemap map,
            Set<Integer> unavailableLayers,
            Consumer<p.studio.api.project.SceneTilemap> change) {
        clear();
        inspectedTilemap = map;
        var name = input("tilemap-name");
        name.setText(map.name());
        var x = input("tilemap-x");
        x.setText(Integer.toString(map.x()));
        var y = input("tilemap-y");
        y.setText(Integer.toString(map.y()));
        inspectedTilemapX = x;
        inspectedTilemapY = y;
        var px = input("tilemap-parallax-x");
        px.setText(Float.toString(map.parallaxX()));
        var py = input("tilemap-parallax-y");
        py.setText(Float.toString(map.parallaxY()));
        var layer = new ComboBox<Integer>();
        layer.setId("tilemap-layer");
        for (int i = 0; i < 8; i++) if (!unavailableLayers.contains(i)) layer.getItems().add(i);
        layer.getSelectionModel().select(Integer.valueOf(map.layer()));
        var message = new StudioText(context, "tilemap.invalidValues");
        message.getStyleClass().add("arena-invalid");
        message.managedProperty().bind(message.visibleProperty());
        var submit = new Button();
        context.bindText(submit, "arenas.apply");
        submit.setId("tilemap-apply");
        submit.getStyleClass().add("arena-apply");
        submit.setMaxWidth(Double.MAX_VALUE);
        submit.managedProperty().bind(submit.visibleProperty());
        Supplier<p.studio.api.project.SceneTilemap> draft =
                () ->
                        new p.studio.api.project.SceneTilemap(
                                map.id(),
                                name.getText().strip(),
                                map.glyphBank(),
                                map.tileSize(),
                                java.util.Objects.requireNonNull(layer.getValue()),
                                Integer.parseInt(x.getText().strip()),
                                Integer.parseInt(y.getText().strip()),
                                Float.parseFloat(px.getText().strip()),
                                Float.parseFloat(py.getText().strip()),
                                inspectedTilemap.cells());
        Runnable changed =
                () -> {
                    boolean valid = true;
                    try {
                        tileDraftChanged = !draft.get().equals(inspectedTilemap);
                    } catch (IllegalArgumentException | NullPointerException invalid) {
                        valid = false;
                        tileDraftChanged = true;
                    }
                    message.setVisible(!valid);
                    submit.setVisible(tileDraftChanged || !valid);
                    submit.setDisable(!valid || !tileDraftChanged);
                };
        for (var field : List.of(name, x, y, px, py)) {
            ArenaMenus.installTextMenu(field, context);
            field.textProperty().addListener((o, a, b) -> changed.run());
            field.setOnAction(event -> {
                if (submit.isVisible() && !submit.isDisabled()) submit.fire();
            });
        }
        layer.valueProperty().addListener((o, a, b) -> changed.run());
        submit.setOnAction(event -> {
            try {
                var value = draft.get();
                tileDraftChanged = false;
                change.accept(value);
            } catch (IllegalArgumentException invalid) {
                changed.run();
            }
        });
        var details =
                new VBox(
                        8,
                        property("tilemap.layer", layer),
                        property("tilemap.parallax", pair(px, py)));
        var identity =
                new VBox(6, identityRow(name, valueForId(map.id().toString()), "tilemap-copy-id"));
        identity.getStyleClass().add("arena-identity");
        var position =
                new VBox(
                        property(
                                "tilemap.position",
                                vectorPair(x, y, Integer.MIN_VALUE, Integer.MAX_VALUE)));
        position.getStyleClass().add("arena-property-group");
        var tileFields =
                new VBox(
                        identity,
                        section("arenas.transform", "transform", position),
                        section("tilemap.title", "arena", details),
                        message,
                        submit);
        tileFields.getStyleClass().add("studio-inspector-fields");
        changed.run();
        setContent(tileFields);
    }

    void updateTilemapContents(p.studio.api.project.SceneTilemap map) {
        if (inspectedTilemap == null || !inspectedTilemap.id().equals(map.id())) return;
        var old = inspectedTilemap;
        boolean updateX = inspectedTilemapX.getText().equals(Integer.toString(old.x()));
        boolean updateY = inspectedTilemapY.getText().equals(Integer.toString(old.y()));
        inspectedTilemap = map;
        if (updateX) inspectedTilemapX.setText(Integer.toString(map.x()));
        if (updateY) inspectedTilemapY.setText(Integer.toString(map.y()));
    }

    private static Label valueForId(String id) {
        var label = new Label(id);
        return label;
    }

    void showUI(
            EditorScene.GameObjectUI component,
            String sceneName,
            List<EditorScene.GameObjectUI> uiRoots,
            List<GameObject> arenaRoots,
            Supplier<List<GameObjectDocument.BankOption>> banks,
            Supplier<Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema>> catalog,
            Consumer<String> attachUI,
            Consumer<String> removeUI,
            BiConsumer<String, Integer> moveUI,
            Consumer<EditorScene.GameObjectUI> save) {
        if (picker != null) picker.hide();
        current = null;
        updateInspectedObject("ui:" + sceneName + ":" + component.id());
        var uiName = input("ui-inspected-name");
        uiName.setText(component.name());
        var uiX = input("ui-transform-x");
        uiX.setText(Integer.toString(component.x()));
        var uiY = input("ui-transform-y");
        uiY.setText(Integer.toString(component.y()));
        var width = input("ui-width");
        width.setText(Integer.toString(component.width()));
        var height = input("ui-height");
        height.setText(Integer.toString(component.height()));
        var anchor = uiPoint("ui-anchor", component.anchor());
        var pivot = uiPoint("ui-pivot", component.pivot());
        var id = value("ui-inspected-id");
        id.setText(component.id());
        var nameError = uiValidation("ui-error-name", "arenas.ui.invalidName");
        var xError = uiValidation("ui-error-x", "arenas.ui.invalidPosition", "X");
        var yError = uiValidation("ui-error-y", "arenas.ui.invalidPosition", "Y");
        var widthError = uiValidation("ui-error-width", "arenas.ui.invalidDimension", "W");
        var heightError = uiValidation("ui-error-height", "arenas.ui.invalidDimension", "H");
        var identity = new VBox(6, identityRow(uiName, id, "ui-inspected-copy-id"), nameError);
        identity.getStyleClass().add("arena-identity");
        var spatial =
                new VBox(
                        property(
                                "arenas.position",
                                vectorPair(uiX, uiY, Integer.MIN_VALUE, Integer.MAX_VALUE)),
                        xError,
                        yError,
                        property("arenas.ui.dimensions", pair(axis("W", width), axis("H", height))),
                        widthError,
                        heightError,
                        property("arenas.ui.anchor", anchor),
                        property("arenas.ui.pivot", pivot));
        spatial.getStyleClass().add("arena-property-group");
        record GlyphFields(
                EditorScene.BehaviourUI original,
                ComboBox<GameObjectDocument.BankOption> bank,
                ComboBox<GameObjectDocument.MemberOption> tile,
                ComboBox<GameObjectDocument.MemberOption> palette) {}
        record GenericFields(
                EditorScene.BehaviourUI original,
                VBox content,
                Map<String, TextField> fields,
                Map<String, BankMemberPicker> banks,
                Map<String, ComboBox<ReferenceOption>> objects,
                Map<String, UIVectorEditor> vectors) {}
        var glyphFields = new java.util.ArrayList<GlyphFields>();
        var genericFields = new java.util.ArrayList<GenericFields>();
        record UIValidation(Label message, java.util.function.BooleanSupplier valid) {
            boolean check() {
                return markUIError(message, valid.getAsBoolean());
            }
        }
        record BehaviourValidation(VBox block, List<UIValidation> checks) {
            boolean check() {
                boolean valid = true;
                for (var check : checks) valid &= check.check();
                block.pseudoClassStateChanged(PseudoClass.getPseudoClass("invalid"), !valid);
                return valid;
            }
        }
        var behaviourValidation = new LinkedHashMap<EditorScene.BehaviourUI, BehaviourValidation>();
        var uiSchemas =
                new LinkedHashMap<String, p.studio.api.project.ArenaBehaviourProvider.Schema>();
        var extensions = new VBox();
        extensions.setId("ui-extensions");
        extensions.getStyleClass().add("arena-behaviour-list");
        var removeButtons = new java.util.ArrayList<Button>();
        var sourceButtons = new LinkedHashMap<EditorScene.BehaviourUI, Button>();
        var moveItems = new java.util.ArrayList<MenuItem>();
        var dragBlocked = new SimpleBooleanProperty(true);
        var dragGroup = new Object();
        for (int i = 0; i < component.behaviours().size(); i++) {
            var behaviour = component.behaviours().get(i);
            var header = behaviourRow(behaviour.type());
            var row = header.row();
            row.setId("behaviour-ui-header-" + behaviour.id());
            var toggle = header.toggle();
            var block = new VBox();
            block.setId("ui-behaviour-block-" + behaviour.id());
            block.getStyleClass().add("arena-behaviour-validation");
            var checks = new java.util.ArrayList<UIValidation>();
            behaviourValidation.put(behaviour, new BehaviourValidation(block, checks));
            extensions.getChildren().add(block);
            var source = header.source();
            source.setId("open-behaviour-ui-source-" + behaviour.id());
            source.setDisable(true);
            sourceButtons.put(behaviour, source);
            configureDrag(
                    row,
                    header.name(),
                    dragGroup,
                    i,
                    dragBlocked::get,
                    delta -> moveUI.accept(behaviour.id(), delta));
            var menu = ArenaMenus.popup();
            menu.getItems()
                    .add(sourceMenuItem(source, "behaviour-ui-source-menu-" + behaviour.id()));
            var up = new MenuItem();
            up.textProperty()
                    .bind(context.settingsProperty().map(s -> context.text("arenas.moveUp")));
            var down = new MenuItem();
            ArenaMenus.style(up, context);
            ArenaMenus.style(down, context);
            up.setGraphic(ArenaIcon.of("moveUp", context));
            down.setGraphic(ArenaIcon.of("moveDown", context));
            down.textProperty()
                    .bind(context.settingsProperty().map(s -> context.text("arenas.moveDown")));
            up.setId("move-behaviour-ui-up-" + behaviour.id());
            down.setId("move-behaviour-ui-down-" + behaviour.id());
            up.setOnAction(event -> moveUI.accept(behaviour.id(), -1));
            down.setOnAction(event -> moveUI.accept(behaviour.id(), 1));
            up.setDisable(i == 0);
            down.setDisable(i == component.behaviours().size() - 1);
            menu.getItems().addAll(up, down);
            row.setOnContextMenuRequested(event -> {
                menu.show(row, event.getScreenX(), event.getScreenY());
                event.consume();
            });
            moveItems.add(up);
            moveItems.add(down);
            var remove = new Button("", ArenaIcon.of("delete", context));
            remove.setId("remove-behaviour-ui-" + behaviour.id());
            remove.getStyleClass().add("arena-behaviour-remove");
            remove.setMinWidth(Region.USE_PREF_SIZE);
            var tooltip = new Tooltip();
            tooltip.textProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(s ->
                                            context.text(
                                                    "arenas.removeBehaviour", behaviour.type())));
            remove.accessibleTextProperty().bind(tooltip.textProperty());
            remove.setTooltip(tooltip);
            remove.setOnAction(event -> {
                var dialog =
                        new Alert(
                                Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
                var child =
                        ArenaMenus.prepare(
                                dialog, getScene().getWindow(), dialogs.get(), "detach", "detach");
                var pane = dialog.getDialogPane();
                pane.setId("arena-remove-behaviour-dialog");
                dialog.setContentText(
                        child.text(
                                "arenas.confirmRemoveBehaviour",
                                behaviour.type(),
                                component.name(),
                                sceneName));
                ((Button) pane.lookupButton(ButtonType.OK)).setDefaultButton(false);
                ((Button) pane.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
                dialog.setOnHidden(hidden -> {
                    child.close();
                    if (!context.isClosed()
                            && getContent() != null
                            && getContent().lookup("#ui-inspected-id") == id
                            && dialog.getResult() == ButtonType.OK) removeUI.accept(behaviour.id());
                });
                dialog.show();
            });
            row.getChildren().add(remove);
            removeButtons.add(remove);
            block.getChildren().add(row);
            var glyph = behaviour.glyph();
            if (glyph == null) {
                var content = new VBox();
                block.getChildren().add(content);
                configureExpansion(
                        toggle,
                        new ExpansionKey(
                                true, false, sceneName, component.id(), behaviour.id(), false),
                        "toggle-behaviour-ui-" + behaviour.id(),
                        behaviour.type(),
                        List.of(content));
                toggle.disableProperty().bind(Bindings.isEmpty(content.getChildren()));
                genericFields.add(
                        new GenericFields(
                                behaviour,
                                content,
                                new LinkedHashMap<>(),
                                new LinkedHashMap<>(),
                                new LinkedHashMap<>(),
                                new LinkedHashMap<>()));
                continue;
            }
            var bank = new ComboBox<GameObjectDocument.BankOption>();
            bank.setId("ui-glyph-" + i + "-bank");
            var tile = new ComboBox<GameObjectDocument.MemberOption>();
            tile.setId("ui-glyph-" + i + "-tile");
            var palette = new ComboBox<GameObjectDocument.MemberOption>();
            palette.setId("ui-glyph-" + i + "-palette");
            for (var selector : List.of(bank, tile, palette)) {
                selector.setMaxWidth(Double.MAX_VALUE);
                selector.setDisable(true);
            }
            glyphFields.add(new GlyphFields(behaviour, bank, tile, palette));
            var bankProperty = property("arenas.uiBank", bank);
            bankProperty.getStyleClass().add("arena-behaviour-property");
            var tileProperty = property("arenas.uiTile", tile);
            tileProperty.getStyleClass().add("arena-behaviour-property");
            var paletteProperty = property("arenas.uiPalette", palette);
            paletteProperty.getStyleClass().add("arena-behaviour-property");
            var bankError =
                    uiValidation(
                            "ui-error-" + behaviour.id() + "-bank", "arenas.ui.invalidGlyphBank");
            var tileError =
                    uiValidation(
                            "ui-error-" + behaviour.id() + "-tile", "arenas.ui.invalidGlyphTile");
            var paletteError =
                    uiValidation(
                            "ui-error-" + behaviour.id() + "-palette",
                            "arenas.ui.invalidGlyphPalette");
            checks.add(new UIValidation(bankError, () -> available(bank)));
            checks.add(new UIValidation(tileError, () -> available(tile)));
            checks.add(new UIValidation(paletteError, () -> available(palette)));
            var info =
                    new VBox(
                            bankProperty,
                            bankError,
                            tileProperty,
                            tileError,
                            paletteProperty,
                            paletteError);
            block.getChildren().add(info);
            configureExpansion(
                    toggle,
                    new ExpansionKey(true, false, sceneName, component.id(), behaviour.id(), false),
                    "toggle-behaviour-ui-" + behaviour.id(),
                    behaviour.type(),
                    List.of(info));
        }
        var commit = new Button();
        uiCommit = commit;
        context.bindText(commit, "arenas.apply");
        commit.setId("inspector-apply");
        commit.getStyleClass().add("arena-apply");
        commit.setMaxWidth(Double.MAX_VALUE);
        commit.managedProperty().bind(commit.visibleProperty());
        removeButtons.forEach(button -> button.disableProperty().bind(commit.visibleProperty()));
        moveItems.forEach(item -> {
            boolean boundary = item.isDisable();
            item.disableProperty()
                    .bind(commit.visibleProperty().or(new SimpleBooleanProperty(boundary)));
        });
        var attachBehaviourUI = new Button();
        configureAttach(attachBehaviourUI);
        var loadingOptions = new javafx.beans.property.SimpleBooleanProperty(true);
        dragBlocked.bind(commit.visibleProperty().or(loadingOptions));
        attachBehaviourUI.disableProperty().bind(commit.visibleProperty().or(loadingOptions));
        var form =
                new VBox(
                        identity,
                        section("arenas.transform", "transform", spatial),
                        behaviourSection(extensions, attachBehaviourUI),
                        commit);
        form.getStyleClass().add("studio-inspector-fields");
        java.util.function.Supplier<EditorScene.GameObjectUI> draft =
                () -> {
                    var next = new LinkedHashMap<String, EditorScene.BehaviourUI>();
                    for (var entry : glyphFields) {
                        var selectedBank = entry.bank().getValue();
                        var selectedTile = entry.tile().getValue();
                        var selectedPalette = entry.palette().getValue();
                        var previous = entry.original();
                        next.put(
                                previous.id(),
                                new EditorScene.BehaviourUI(
                                        previous.id(),
                                        previous.type(),
                                        new EditorScene.GlyphUI(
                                                selectedBank.id(),
                                                selectedTile.id(),
                                                selectedPalette.id()),
                                        previous.properties(),
                                        previous.references(),
                                        previous.vectors()));
                    }
                    for (var entry : genericFields) {
                        var schema = uiSchemas.get(entry.original().type());
                        if (schema == null)
                            throw new IllegalArgumentException(
                                    "Unavailable BehaviourUI " + entry.original().type());
                        var values = new LinkedHashMap<>(entry.original().properties());
                        entry.fields()
                                .forEach((key, field) -> {
                                    var spec = schema.fields().get(key);
                                    int nextValue =
                                            spec.checked(Integer.parseInt(field.getText().strip()));
                                    int previousValue =
                                            entry.original()
                                                    .properties()
                                                    .getOrDefault(key, spec.defaultValue());
                                    if (nextValue != previousValue) {
                                        if (nextValue == spec.defaultValue()) values.remove(key);
                                        else values.put(key, nextValue);
                                    }
                                });
                        var references = new LinkedHashMap<>(entry.original().references());
                        entry.banks()
                                .forEach((key, picker) -> {
                                    var target = picker.value();
                                    var previous =
                                            entry.original()
                                                    .references()
                                                    .getOrDefault(
                                                            key,
                                                            new EditorScene
                                                                    .BehaviourReferenceTarget(
                                                                    null));
                                    if (!target.equals(previous)) {
                                        if (target.bankId() == null) references.remove(key);
                                        else references.put(key, target);
                                    }
                                });
                        entry.objects()
                                .forEach((key, field) -> {
                                    var selected = field.getValue();
                                    var target = selected.target();
                                    var previous =
                                            entry.original()
                                                    .references()
                                                    .getOrDefault(
                                                            key,
                                                            new EditorScene
                                                                    .BehaviourReferenceTarget(
                                                                    null));
                                    if (!target.equals(previous)) {
                                        if (target.objectId() == null) references.remove(key);
                                        else references.put(key, target);
                                    }
                                });
                        var previous = entry.original();
                        var vectors = new LinkedHashMap<>(previous.vectors());
                        entry.vectors()
                                .forEach((key, editor) -> {
                                    var value = editor.value();
                                    var old =
                                            previous.vectors()
                                                    .getOrDefault(
                                                            key, editor.field().defaultValue());
                                    if (!value.equals(old)) {
                                        if (value.equals(editor.field().defaultValue()))
                                            vectors.remove(key);
                                        else vectors.put(key, value);
                                    }
                                });
                        next.put(
                                previous.id(),
                                new EditorScene.BehaviourUI(
                                        previous.id(),
                                        previous.type(),
                                        null,
                                        values,
                                        references,
                                        vectors));
                    }
                    var ordered =
                            component.behaviours().stream()
                                    .map(behaviour -> next.get(behaviour.id()))
                                    .toList();
                    return new EditorScene.GameObjectUI(
                            component.id(),
                            uiName.getText().strip(),
                            Integer.parseInt(uiX.getText().strip()),
                            Integer.parseInt(uiY.getText().strip()),
                            Integer.parseInt(width.getText().strip()),
                            Integer.parseInt(height.getText().strip()),
                            anchor.getValue(),
                            pivot.getValue(),
                            ordered,
                            component.children());
                };
        var initialized = new boolean[] {false};
        Supplier<List<Object>> layoutValues =
                () ->
                        java.util.Arrays.asList(
                                uiName.getText(),
                                uiX.getText(),
                                uiY.getText(),
                                width.getText(),
                                height.getText(),
                                anchor.getValue(),
                                pivot.getValue());
        var originalLayout = layoutValues.get();
        var originalAttachments = new java.util.ArrayList<Object>();
        Supplier<List<Object>> attachmentValues =
                () -> {
                    var result = new java.util.ArrayList<Object>();
                    for (var entry : glyphFields) {
                        result.add(entry.bank().getValue());
                        result.add(entry.tile().getValue());
                        result.add(entry.palette().getValue());
                    }
                    for (var entry : genericFields) {
                        entry.fields().values().forEach(field -> result.add(field.getText()));
                        entry.vectors()
                                .values()
                                .forEach(vector -> {
                                    result.add(vector.x().getText());
                                    result.add(vector.y().getText());
                                });
                        entry.banks()
                                .values()
                                .forEach(picker -> result.add(picker.selectionState()));
                        entry.objects().values().forEach(field -> result.add(field.getValue()));
                    }
                    return result;
                };
        Runnable validateUI =
                () -> {
                    if (!initialized[0]) return;
                    boolean valid = markUIError(nameError, !uiName.getText().isBlank());
                    valid &= markUIError(xError, validInteger(uiX, false));
                    valid &= markUIError(yError, validInteger(uiY, false));
                    valid &= markUIError(widthError, validInteger(width, true));
                    valid &= markUIError(heightError, validInteger(height, true));
                    valid &= anchor.getValue() != null && pivot.getValue() != null;
                    for (var validation : behaviourValidation.values()) valid &= validation.check();
                    boolean changed =
                            !originalLayout.equals(layoutValues.get())
                                    || !originalAttachments.equals(attachmentValues.get());
                    commit.setVisible(changed);
                    commit.setDisable(!valid || !changed);
                };
        Runnable submitUI =
                () -> {
                    if (commit.isVisible() && !commit.isDisabled()) save.accept(draft.get());
                };
        for (var field : List.of(uiName, uiX, uiY, width, height)) {
            ArenaMenus.installTextMenu(field, context);
            field.textProperty().addListener((o, before, after) -> validateUI.run());
            field.setOnAction(event -> submitUI.run());
        }
        for (var selector : List.of(anchor, pivot))
            selector.valueProperty().addListener((o, before, after) -> validateUI.run());
        var loadingBanks = new boolean[] {true};
        for (var entry : glyphFields) {
            entry.bank()
                    .valueProperty()
                    .addListener((o, before, after) -> {
                        if (loadingBanks[0]) return;
                        fillUIMembers(entry.tile(), entry.palette(), after, null, null);
                        validateUI.run();
                    });
            entry.tile()
                    .valueProperty()
                    .addListener((o, before, after) -> {
                        if (!loadingBanks[0]) validateUI.run();
                    });
            entry.palette()
                    .valueProperty()
                    .addListener((o, before, after) -> {
                        if (!loadingBanks[0]) validateUI.run();
                    });
        }
        commit.setOnAction(event -> submitUI.run());
        commit.setVisible(false);
        setContent(form);
        record UIOptions(
                List<GameObjectDocument.BankOption> banks,
                Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> catalog) {}
        CompletableFuture.supplyAsync(() -> new UIOptions(banks.get(), catalog.get()), worker)
                .whenCompleteAsync(
                        (options, failure) -> {
                            if (context.isClosed() || getContent() != form) return;
                            if (failure != null) {
                                report.accept(
                                        failure.getCause() == null ? failure : failure.getCause());
                                return;
                            }
                            uiSchemas.putAll(options.catalog());
                            sourceButtons.forEach((behaviour, source) ->
                                    configureSourceButton(
                                            source,
                                            uiSchemas.get(behaviour.type()),
                                            behaviour.type()));
                            var choices =
                                    options.banks().stream()
                                            .filter(bank -> "glyph_bank".equals(bank.family()))
                                            .toList();
                            for (var entry : glyphFields) {
                                entry.bank().getItems().setAll(choices);
                                var selected =
                                        choices.stream()
                                                .filter(bank ->
                                                        bank.id()
                                                                .equals(
                                                                        entry.original()
                                                                                .glyph()
                                                                                .bank()))
                                                .findFirst()
                                                .orElse(null);
                                entry.bank().setValue(selected);
                                fillUIMembers(
                                        entry.tile(),
                                        entry.palette(),
                                        selected,
                                        entry.original().glyph().tile(),
                                        entry.original().glyph().palette());
                                entry.bank().setDisable(false);
                            }
                            for (var entry : genericFields) {
                                var schema = options.catalog().get(entry.original().type());
                                if (schema == null) {
                                    var error =
                                            uiValidation(
                                                    "ui-error-" + entry.original().id() + "-schema",
                                                    "arenas.ui.invalidSchema");
                                    error.setVisible(true);
                                    behaviourValidation
                                            .get(entry.original())
                                            .checks()
                                            .add(new UIValidation(error, () -> false));
                                    entry.content().getChildren().add(error);
                                    continue;
                                }
                                schema.fields()
                                        .forEach((key, spec) -> {
                                            var input =
                                                    input(
                                                            "ui-behaviour-"
                                                                    + entry.original().id()
                                                                    + "-"
                                                                    + key);
                                            ArenaMenus.installTextMenu(input, context);
                                            input.setText(
                                                    Integer.toString(
                                                            entry.original()
                                                                    .properties()
                                                                    .getOrDefault(
                                                                            key,
                                                                            spec.defaultValue())));
                                            input.textProperty()
                                                    .addListener(
                                                            (o, before, after) -> validateUI.run());
                                            input.setOnAction(event -> submitUI.run());
                                            entry.fields().put(key, input);
                                            var label = new Label();
                                            label.textProperty()
                                                    .bind(
                                                            context.settingsProperty()
                                                                    .map(settings ->
                                                                            spec.label(
                                                                                    settings.language()
                                                                                            .locale(),
                                                                                    key)));
                                            label.setWrapText(true);
                                            label.setLabelFor(input);
                                            label.getStyleClass().add("arena-caption");
                                            if (spec.tipCode() != null || spec.tipText() != null) {
                                                var tooltip = new Tooltip();
                                                tooltip.textProperty()
                                                        .bind(
                                                                context.settingsProperty()
                                                                        .map(settings ->
                                                                                spec.tip(
                                                                                        settings.language()
                                                                                                .locale())));
                                                label.setTooltip(tooltip);
                                                input.setTooltip(tooltip);
                                            }
                                            Region control =
                                                    switch (spec.control()) {
                                                        case INPUT -> input;
                                                        case STEPPER ->
                                                                new IntegerStepper(
                                                                        label,
                                                                        input,
                                                                        spec.minimum(),
                                                                        spec.maximum(),
                                                                        context);
                                                        case SLIDER ->
                                                                new IntegerSlider(
                                                                        label,
                                                                        input,
                                                                        spec.minimum(),
                                                                        spec.maximum(),
                                                                        entry.original()
                                                                                .properties()
                                                                                .getOrDefault(
                                                                                        key,
                                                                                        spec
                                                                                                .defaultValue()));
                                                    };
                                            var error =
                                                    uiValidation(
                                                            "ui-error-"
                                                                    + entry.original().id()
                                                                    + "-"
                                                                    + key,
                                                            "arenas.integerRange",
                                                            spec.minimum(),
                                                            spec.maximum());
                                            behaviourValidation
                                                    .get(entry.original())
                                                    .checks()
                                                    .add(
                                                            new UIValidation(
                                                                    error,
                                                                    () -> {
                                                                        try {
                                                                            spec.checked(
                                                                                    Integer
                                                                                            .parseInt(
                                                                                                    input.getText()
                                                                                                            .strip()));
                                                                            return true;
                                                                        } catch (
                                                                                IllegalArgumentException
                                                                                        invalidValue) {
                                                                            return false;
                                                                        }
                                                                    }));
                                            var group = new VBox(3, label, control, error);
                                            group.getStyleClass().add("arena-behaviour-property");
                                            entry.content().getChildren().add(group);
                                        });
                                schema.vectors()
                                        .forEach((key, spec) -> {
                                            var value =
                                                    entry.original()
                                                            .vectors()
                                                            .getOrDefault(key, spec.defaultValue());
                                            var vx =
                                                    input(
                                                            "ui-behaviour-"
                                                                    + entry.original().id()
                                                                    + "-"
                                                                    + key
                                                                    + "-x");
                                            var vy =
                                                    input(
                                                            "ui-behaviour-"
                                                                    + entry.original().id()
                                                                    + "-"
                                                                    + key
                                                                    + "-y");
                                            vx.setText(Integer.toString(value.x()));
                                            vy.setText(Integer.toString(value.y()));
                                            var editor = new UIVectorEditor(vx, vy, spec);
                                            entry.vectors().put(key, editor);
                                            for (var input : List.of(vx, vy)) {
                                                ArenaMenus.installTextMenu(input, context);
                                                input.textProperty()
                                                        .addListener((o, before, after) ->
                                                                validateUI.run());
                                                input.setOnAction(event -> submitUI.run());
                                            }
                                            var label = new Label();
                                            label.textProperty()
                                                    .bind(
                                                            context.settingsProperty()
                                                                    .map(s ->
                                                                            spec.label(
                                                                                    s.language()
                                                                                            .locale(),
                                                                                    key)));
                                            label.getStyleClass().add("arena-caption");
                                            var pair =
                                                    vectorPair(
                                                            vx, vy, spec.minimum(), spec.maximum());
                                            label.setLabelFor(pair);
                                            var error =
                                                    uiValidation(
                                                            "ui-error-"
                                                                    + entry.original().id()
                                                                    + "-"
                                                                    + key,
                                                            "arenas.integerRange",
                                                            spec.minimum(),
                                                            spec.maximum());
                                            behaviourValidation
                                                    .get(entry.original())
                                                    .checks()
                                                    .add(
                                                            new UIValidation(
                                                                    error,
                                                                    () -> {
                                                                        try {
                                                                            editor.value();
                                                                            return true;
                                                                        } catch (
                                                                                IllegalArgumentException
                                                                                        invalid) {
                                                                            return false;
                                                                        }
                                                                    }));
                                            entry.content()
                                                    .getChildren()
                                                    .add(new VBox(3, label, pair, error));
                                        });
                                schema.references()
                                        .forEach((key, spec) -> {
                                            var value =
                                                    entry.original()
                                                            .references()
                                                            .getOrDefault(
                                                                    key,
                                                                    new EditorScene
                                                                            .BehaviourReferenceTarget(
                                                                            null));
                                            if (spec.bankRoute() != null) {
                                                var property =
                                                        new EditorScene.BehaviourReferenceProperty(
                                                                spec, value);
                                                var picker =
                                                        new BankMemberPicker(
                                                                new PropertyKey(
                                                                        entry.original().type(),
                                                                        key),
                                                                property,
                                                                false,
                                                                context,
                                                                validateUI);
                                                picker.populate(options.banks());
                                                entry.banks().put(key, picker);
                                                var error =
                                                        uiValidation(
                                                                "ui-error-"
                                                                        + entry.original().id()
                                                                        + "-"
                                                                        + key,
                                                                "arenas.ui.invalidBankReference");
                                                behaviourValidation
                                                        .get(entry.original())
                                                        .checks()
                                                        .add(
                                                                new UIValidation(
                                                                        error,
                                                                        () ->
                                                                                picker.available()
                                                                                        && (spec
                                                                                                        .optional()
                                                                                                || picker.value()
                                                                                                                .bankId()
                                                                                                        != null)));
                                                picker.getChildren().add(error);
                                                entry.content().getChildren().add(picker);
                                            } else {
                                                var input = new ComboBox<ReferenceOption>();
                                                input.setId(
                                                        "ui-behaviour-"
                                                                + entry.original().id()
                                                                + "-"
                                                                + key);
                                                input.setMaxWidth(Double.MAX_VALUE);
                                                if (spec.optional())
                                                    input.getItems()
                                                            .add(
                                                                    new ReferenceOption(
                                                                            new BehaviourReferenceTarget(
                                                                                    null),
                                                                            context.text(
                                                                                    "arenas.referenceNone")));
                                                if (options.catalog()
                                                        .containsKey(spec.targetType())) {
                                                    addUIReferenceOptions(
                                                            input, uiRoots, spec.targetType(), "");
                                                } else {
                                                    addReferenceOptions(
                                                            input,
                                                            arenaRoots,
                                                            spec.targetType(),
                                                            "");
                                                }
                                                input.setValue(referenceOption(input, value));
                                                input.valueProperty()
                                                        .addListener((o, before, after) ->
                                                                validateUI.run());
                                                var label =
                                                        new Label(
                                                                spec.labelText() == null
                                                                        ? key
                                                                        : spec.labelText());
                                                label.setWrapText(true);
                                                label.setLabelFor(input);
                                                label.getStyleClass().add("arena-caption");
                                                var error =
                                                        uiValidation(
                                                                "ui-error-"
                                                                        + entry.original().id()
                                                                        + "-"
                                                                        + key,
                                                                "arenas.ui.invalidReference",
                                                                spec.targetType());
                                                behaviourValidation
                                                        .get(entry.original())
                                                        .checks()
                                                        .add(
                                                                new UIValidation(
                                                                        error,
                                                                        () -> {
                                                                            var selected =
                                                                                    input
                                                                                            .getValue();
                                                                            return selected != null
                                                                                    && input.getItems()
                                                                                            .contains(
                                                                                                    selected)
                                                                                    && (spec
                                                                                                    .optional()
                                                                                            || selected.target()
                                                                                                            .objectId()
                                                                                                    != null);
                                                                        }));
                                                var group = new VBox(3, label, input, error);
                                                group.getStyleClass()
                                                        .add("arena-behaviour-property");
                                                entry.objects().put(key, input);
                                                entry.content().getChildren().add(group);
                                            }
                                        });
                            }
                            attachBehaviourUI.setOnAction(event -> {
                                if (picker != null) picker.hide();
                                var popup =
                                        new BehaviourPicker(
                                                dialogs.get(),
                                                component.name(),
                                                type -> {
                                                    if (getContent() == form) attachUI.accept(type);
                                                });
                                picker = popup;
                                popup.addEventHandler(
                                        javafx.stage.WindowEvent.WINDOW_HIDDEN,
                                        e -> {
                                            if (picker == popup) picker = null;
                                        });
                                popup.open(attachBehaviourUI);
                                popup.populate(options.catalog(), ignored -> false);
                            });
                            loadingBanks[0] = false;
                            originalAttachments.addAll(attachmentValues.get());
                            initialized[0] = true;
                            validateUI.run();
                            loadingOptions.set(false);
                        },
                        Platform::runLater);
    }

    private Label uiValidation(String id, String key, Object... arguments) {
        var label = new Label();
        label.setId(id);
        label.textProperty()
                .bind(context.settingsProperty().map(settings -> context.text(key, arguments)));
        label.getStyleClass().add("arena-invalid");
        label.setWrapText(true);
        label.setVisible(false);
        label.managedProperty().bind(label.visibleProperty());
        return label;
    }

    private static boolean markUIError(Label error, boolean valid) {
        error.setVisible(!valid);
        return valid;
    }

    private static boolean validInteger(TextField field, boolean nonnegative) {
        try {
            int value = Integer.parseInt(field.getText().strip());
            return !nonnegative || value >= 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static <T> boolean available(ComboBox<T> field) {
        return field.getValue() != null && field.getItems().contains(field.getValue());
    }

    private static void fillUIMembers(
            ComboBox<GameObjectDocument.MemberOption> tile,
            ComboBox<GameObjectDocument.MemberOption> palette,
            GameObjectDocument.BankOption bank,
            String tileId,
            String paletteId) {
        var members = bank == null ? List.<GameObjectDocument.MemberOption>of() : bank.members();
        tile.getItems()
                .setAll(members.stream().filter(member -> "tile".equals(member.route())).toList());
        palette.getItems()
                .setAll(
                        members.stream()
                                .filter(member -> "palette".equals(member.route()))
                                .toList());
        tile.setValue(
                tile.getItems().stream()
                        .filter(member -> member.id().equals(tileId))
                        .findFirst()
                        .orElse(null));
        palette.setValue(
                palette.getItems().stream()
                        .filter(member -> member.id().equals(paletteId))
                        .findFirst()
                        .orElse(
                                palette.getItems().size() == 1
                                        ? palette.getItems().getFirst()
                                        : null));
        tile.setDisable(bank == null);
        palette.setDisable(bank == null);
    }

    private ComboBox<EditorScene.UIPoint> uiPoint(String id, EditorScene.UIPoint selected) {
        var choice = new ComboBox<EditorScene.UIPoint>();
        choice.setId(id);
        choice.getItems().setAll(EditorScene.UIPoint.values());
        choice.setValue(selected);
        choice.setConverter(
                new javafx.util.StringConverter<>() {
                    @Override
                    public String toString(EditorScene.UIPoint point) {
                        return point == null ? "" : context.text("arenas.ui.point." + point.name());
                    }

                    @Override
                    public EditorScene.UIPoint fromString(String value) {
                        throw new UnsupportedOperationException();
                    }
                });
        choice.setMaxWidth(Double.MAX_VALUE);
        return choice;
    }

    void show(
            GameObject object,
            String arenaId,
            String parentId,
            GameObjectDocument document,
            List<GameObject> composition,
            Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> catalog,
            Consumer<Supplier<List<GameObject>>> write) {
        if (picker != null) picker.hide();
        uiCommit = null;
        this.document = document;
        this.write = write;
        this.composition = composition;
        current = object;
        propertyEditors.clear();
        vectorEditors.clear();
        referenceEditors.clear();
        bankEditors.clear();
        behaviourValidationNodes.clear();
        arenaBanksLoaded = false;
        behaviours.getChildren().clear();
        updateInspectedObject(
                object == null
                        ? null
                        : "arena:" + sourceEditor + ":" + arenaId + ":" + object.id());
        if (object == null) {
            setContent(null);
            return;
        }
        filling = true;
        var link = object.prefab();
        sourceRow.setVisible(link != null);
        boolean placed = link == null || link.root();
        name.setEditable(placed);
        spatial.setDisable(false);
        var rootHint =
                sourceEditor && parentId == null
                        ? new Tooltip(context.text("prefabs.rootPositionHint"))
                        : null;
        x.setTooltip(rootHint);
        y.setTooltip(
                rootHint == null ? null : new Tooltip(context.text("prefabs.rootPositionHint")));
        var positionInheritance = object.positionInheritance();
        resetPosition.setVisible(positionInheritance != null && positionInheritance.overridden());
        if (positionInheritance != null) {
            var source = positionInheritance.source();
            resetPosition.setText(
                    context.text(
                            "arenas.resetField",
                            link.asset().name(),
                            source.x() + ", " + source.y()));
        }
        name.setText(object.name());
        id.setText(object.id());
        arena.setText(arenaId);
        var t = object.transform();
        x.setText(Integer.toString(t.x()));
        y.setText(Integer.toString(t.y()));
        var dragGroup = new Object();
        for (var type : object.declaredBehaviours()) {
            showBehaviour(
                    object,
                    type,
                    false,
                    catalog.get(type),
                    dragGroup,
                    object.declaredBehaviours().indexOf(type),
                    object.prefab() == null);
        }
        for (var type : object.instanceBehaviours()) {
            showBehaviour(
                    object,
                    type,
                    true,
                    catalog.get(type),
                    dragGroup,
                    object.instanceBehaviours().indexOf(type),
                    true);
        }
        if (object.declaredBehaviours().isEmpty() && object.instanceBehaviours().isEmpty()) {
            var label = new Label();
            label.textProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(settings -> context.text("arenas.noBehaviours")));
            label.getStyleClass().add("arena-caption");
            behaviours.getChildren().add(label);
        }
        if (!bankEditors.isEmpty()) {
            var editors = List.copyOf(bankEditors.values());
            CompletableFuture.supplyAsync(document::bankOptions, worker)
                    .whenCompleteAsync(
                            (options, error) -> {
                                if (context.isClosed()
                                        || !editors.equals(List.copyOf(bankEditors.values())))
                                    return;
                                if (error == null) {
                                    editors.forEach(editor -> editor.populate(options));
                                    arenaBanksLoaded = true;
                                    validate();
                                } else report.accept(error);
                            },
                            Platform::runLater);
        }
        filling = false;
        validate();
        setContent(fields);
    }

    void updateObjectPosition(GameObject object) {
        if (current == null || !current.id().equals(object.id())) return;
        var previous = current;
        boolean updateX = x.getText().equals(Integer.toString(previous.transform().x()));
        boolean updateY = y.getText().equals(Integer.toString(previous.transform().y()));
        current = object;
        filling = true;
        if (updateX) x.setText(Integer.toString(object.transform().x()));
        if (updateY) y.setText(Integer.toString(object.transform().y()));
        var inheritance = object.positionInheritance();
        resetPosition.setVisible(inheritance != null && inheritance.overridden());
        if (inheritance != null && object.prefab() != null) {
            var source = inheritance.source();
            resetPosition.setText(
                    context.text(
                            "arenas.resetField",
                            object.prefab().asset().name(),
                            source.x() + ", " + source.y()));
        }
        filling = false;
        validate();
    }

    private BehaviourHeader behaviourRow(String type) {
        var toggle = new Button();
        toggle.getStyleClass().add("arena-behaviour-toggle");
        toggle.setMinWidth(Region.USE_PREF_SIZE);
        var source = new Button("", ArenaIcon.of("script", context));
        source.getStyleClass().add("arena-behaviour-source");
        source.setMinWidth(Region.USE_PREF_SIZE);
        var tooltip = new Tooltip();
        tooltip.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s -> context.text("arenas.openBehaviourSource", type)));
        source.accessibleTextProperty().bind(tooltip.textProperty());
        source.setTooltip(tooltip);
        var label = value(null);
        label.setText(type);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, Priority.ALWAYS);
        var row = new HBox(6, toggle, source, label);
        row.getStyleClass().add("arena-behaviour");
        row.setAlignment(Pos.CENTER_LEFT);
        return new BehaviourHeader(row, toggle, source, label);
    }

    private void updateInspectedObject(String key) {
        if (key == null && pendingScrollKey != null) {
            inspectedObjectKey = null;
            return;
        }
        if (key != null && key.equals(pendingScrollKey)) {
            double saved = pendingScrollValue;
            Platform.runLater(() -> {
                if (key.equals(inspectedObjectKey)) setVvalue(saved);
            });
        } else if (!java.util.Objects.equals(inspectedObjectKey, key)) {
            setVvalue(0);
        }
        pendingScrollKey = null;
        inspectedObjectKey = key;
    }

    private void configureExpansion(
            Button toggle,
            ExpansionKey key,
            String id,
            String type,
            List<? extends javafx.scene.Node> content) {
        toggle.setId(id);
        var tooltip = new Tooltip();
        tooltip.textProperty()
                .bind(
                        Bindings.createStringBinding(
                                () ->
                                        context.text(
                                                collapsedBehaviours.contains(key)
                                                        ? "arenas.expandBehaviour"
                                                        : "arenas.collapseBehaviour",
                                                type),
                                context.settingsProperty(),
                                toggle.textProperty()));
        toggle.accessibleTextProperty().bind(tooltip.textProperty());
        toggle.setTooltip(tooltip);
        Runnable refresh =
                () -> {
                    boolean expanded = !collapsedBehaviours.contains(key);
                    toggle.setText(expanded ? "−" : "+");
                    for (var node : content) {
                        node.setVisible(expanded);
                        node.setManaged(expanded);
                    }
                };
        toggle.setOnAction(event -> {
            if (!collapsedBehaviours.remove(key)) collapsedBehaviours.add(key);
            refresh.run();
        });
        toggle.setDisable(content.isEmpty());
        refresh.run();
    }

    private void configureDrag(
            HBox row,
            Label name,
            Object group,
            int index,
            BooleanSupplier blocked,
            IntConsumer move) {
        name.getStyleClass().add("arena-behaviour-drag-handle");
        name.setId("drag-" + row.getId());
        name.setOnDragDetected(event -> {
            if (blocked.getAsBoolean()) return;
            draggedBehaviour = new BehaviourDrag(group, index, move);
            var content = new ClipboardContent();
            content.putString(name.getText());
            var board = name.startDragAndDrop(TransferMode.MOVE);
            board.setContent(content);
            var parameters = new SnapshotParameters();
            parameters.setFill(Color.TRANSPARENT);
            var preview = row.snapshot(parameters, null);
            var point = row.sceneToLocal(event.getSceneX(), event.getSceneY());
            double x = Math.max(0, Math.min(preview.getWidth(), point.getX()));
            double y = Math.max(0, Math.min(preview.getHeight(), point.getY()));
            board.setDragView(preview, x, y);
            event.consume();
        });
        row.setOnDragOver(event -> {
            clearBehaviourDrop(row);
            if (draggedBehaviour != null
                    && draggedBehaviour.group() == group
                    && !blocked.getAsBoolean()) {
                var point = sceneToLocal(row.localToScene(event.getX(), event.getY()));
                if (point.getY() < 32) setVvalue(Math.max(getVmin(), getVvalue() - .02));
                else if (point.getY() > getHeight() - 32)
                    setVvalue(Math.min(getVmax(), getVvalue() + .02));
                int target = index + (event.getY() >= row.getHeight() / 2 ? 1 : 0);
                if (draggedBehaviour.index() < target) target--;
                if (target != draggedBehaviour.index()) {
                    event.acceptTransferModes(TransferMode.MOVE);
                    row.getStyleClass()
                            .add(
                                    event.getY() >= row.getHeight() / 2
                                            ? "drop-after"
                                            : "drop-before");
                }
            }
            event.consume();
        });
        row.setOnDragExited(event -> clearBehaviourDrop(row));
        row.setOnDragDropped(event -> {
            boolean accepted =
                    draggedBehaviour != null
                            && draggedBehaviour.group() == group
                            && !blocked.getAsBoolean();
            if (accepted) {
                int target = index + (event.getY() >= row.getHeight() / 2 ? 1 : 0);
                if (draggedBehaviour.index() < target) target--;
                int delta = target - draggedBehaviour.index();
                if (delta != 0) {
                    pendingScrollKey = inspectedObjectKey;
                    pendingScrollValue = getVvalue();
                    draggedBehaviour.move().accept(delta);
                }
            }
            event.setDropCompleted(accepted);
            clearBehaviourDrop(row);
            event.consume();
        });
        name.setOnDragDone(event -> {
            draggedBehaviour = null;
            clearBehaviourDrop(row);
        });
    }

    private static void clearBehaviourDrop(HBox row) {
        row.getStyleClass().removeAll("drop-before", "drop-after");
    }

    private void configureSourceButton(
            Button source, p.studio.api.project.ArenaBehaviourProvider.Schema schema, String type) {
        String module = schema == null ? null : schema.module();
        source.setDisable(module == null || module.isBlank());
        source.setOnAction(event -> openBehaviourSource.accept(module, type));
    }

    private MenuItem sourceMenuItem(Button source, String id) {
        var item = new MenuItem();
        item.setId(id);
        ArenaMenus.style(item, context);
        item.setGraphic(ArenaIcon.of("script", context));
        item.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s -> context.text("arenas.goToBehaviourCode")));
        item.disableProperty().bind(source.disableProperty());
        item.setOnAction(event -> source.fire());
        return item;
    }

    private void showBehaviour(
            GameObject object,
            String type,
            boolean addition,
            p.studio.api.project.ArenaBehaviourProvider.Schema schema,
            Object dragGroup,
            int dragIndex,
            boolean movable) {
        int firstNode = behaviours.getChildren().size();
        var link = object.prefab();
        boolean shadowed = addition && object.declaredBehaviours().contains(type);
        boolean removed = !addition && !object.behaviours().contains(type);
        boolean inherited = link != null && !addition;
        var header = behaviourRow(type);
        var row = header.row();
        row.setId("behaviour-header-" + type + (addition ? "-local" : ""));
        var toggle = header.toggle();
        var source = header.source();
        source.setId("open-behaviour-source-" + type + (addition ? "-local" : ""));
        configureSourceButton(source, schema, type);
        var menu = ArenaMenus.popup();
        menu.getItems()
                .add(
                        sourceMenuItem(
                                source,
                                "behaviour-source-menu-" + type + (addition ? "-local" : "")));
        row.setOnContextMenuRequested(event -> {
            menu.show(row, event.getScreenX(), event.getScreenY());
            event.consume();
        });
        var label = header.name();
        var dragDocument = document;
        if (movable)
            configureDrag(
                    row,
                    label,
                    dragGroup,
                    dragIndex,
                    apply::isVisible,
                    delta -> write.accept(() -> dragDocument.moveBehaviour(object, type, delta)));
        if (addition) row.getChildren().add(ArenaIcon.of("plus", context));
        if (addition) row.getStyleClass().add("arena-behaviour-addition");
        if (removed || shadowed) row.getStyleClass().add("arena-behaviour-removed");
        if (addition || removed) {
            var hint = new Tooltip();
            hint.textProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(s -> {
                                        if (shadowed)
                                            return context.text(
                                                    "arenas.shadowedBehaviour",
                                                    type,
                                                    link.asset().name());
                                        return context.text(
                                                removed
                                                        ? "arenas.removedBehaviour"
                                                        : "arenas.localBehaviour",
                                                type);
                                    }));
            Tooltip.install(row, hint);
            label.accessibleTextProperty().bind(hint.textProperty());
        }
        var action = new Button("", ArenaIcon.of(removed ? "undo" : "delete", context));
        String prefix =
                removed
                        ? "restore-behaviour-"
                        : addition ? "remove-local-behaviour-" : "remove-behaviour-";
        action.setId(prefix + type);
        action.getStyleClass().add(removed ? "arena-field-reset" : "arena-behaviour-remove");
        action.setMinWidth(Region.USE_PREF_SIZE);
        var tooltip = new Tooltip();
        tooltip.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s ->
                                        removed
                                                ? context.text(
                                                        "arenas.restoreBehaviour",
                                                        type,
                                                        link.asset().name())
                                                : context.text("arenas.removeBehaviour", type)));
        action.accessibleTextProperty().bind(tooltip.textProperty());
        action.setTooltip(tooltip);
        action.disableProperty().bind(apply.visibleProperty());
        action.setOnAction(event -> {
            var target = document;
            if (removed)
                write.accept(() -> target.setInheritedBehaviourRemoved(object, type, false));
            else confirmRemove(object, type, inherited);
        });
        row.getChildren().add(action);
        behaviours.getChildren().add(row);
        if (!removed && !shadowed) {
            boolean spritePreviewAvailable =
                    object.issues().stream()
                            .noneMatch(issue ->
                                    issue.key().behaviour().equals("SpriteRenderer")
                                            && Set.of("tile", "palette", "pivot")
                                                    .contains(issue.key().field()));
            object.properties()
                    .forEach((key, property) -> {
                        if (key.behaviour().equals(type)
                                && object.issues().stream()
                                        .noneMatch(issue -> issue.key().equals(key)))
                            addIntegerField(key, property, inherited);
                    });
            object.vectors()
                    .forEach((key, property) -> {
                        if (!key.behaviour().equals(type)
                                || object.issues().stream()
                                        .anyMatch(issue -> issue.key().equals(key))) return;
                        var editor = vectorField(key, property, inherited);
                        vectorEditors.put(key, editor);
                        if (!(spritePreviewAvailable
                                && type.equals("SpriteRenderer")
                                && key.field().equals("pivot")
                                && glyphBanks != null
                                && object.references().containsKey(new PropertyKey(type, "tile"))
                                && object.references()
                                        .containsKey(new PropertyKey(type, "palette"))))
                            behaviours.getChildren().add(editor.group());
                    });
            object.references()
                    .forEach((key, property) -> {
                        if (!key.behaviour().equals(type)
                                || object.issues().stream()
                                        .anyMatch(issue -> issue.key().equals(key))) return;
                        if (property.field().bankRoute() == null)
                            addReferenceField(key, property, inherited);
                        else {
                            var editor =
                                    new BankMemberPicker(
                                            key, property, inherited, context, this::validate);
                            bankEditors.put(key, editor);
                            if (glyphBanks == null
                                    && type.equals("SpriteRenderer")
                                    && (key.field().equals("tile")
                                            || key.field().equals("palette")))
                                editor.setDisable(true);
                            if (!spritePreviewAvailable
                                    || glyphBanks == null
                                    || !type.equals("SpriteRenderer")
                                    || !(key.field().equals("tile")
                                            || key.field().equals("palette")))
                                behaviours.getChildren().add(editor);
                        }
                    });
            object.issues().stream()
                    .filter(issue ->
                            issue.key().behaviour().equals(type) && !issue.key().field().isEmpty())
                    .forEach(issue -> {
                        var button = new Button(context.text("arenas.repairField"));
                        button.setId(
                                "repair-"
                                        + issue.key().behaviour()
                                        + "-"
                                        + issue.key().field()
                                        + (issue.override() ? "-override" : "-source"));
                        button.setOnAction(event -> repairField(object, issue));
                        var origin =
                                object.prefab() == null
                                        ? ""
                                        : " "
                                                + context.text(
                                                        issue.override()
                                                                ? "arenas.repairOriginOverride"
                                                                : "arenas.repairOriginSource");
                        behaviours
                                .getChildren()
                                .add(new HBox(8, new Label(issue.key().field() + origin), button));
                    });
            if (type.equals("SpriteRenderer")) addSpritePreview(object, type, inherited);
            var nodes =
                    List.copyOf(
                            behaviours
                                    .getChildren()
                                    .subList(firstNode, behaviours.getChildren().size()));
            nodes.forEach(node -> node.getStyleClass().add("arena-behaviour-validation"));
            behaviourValidationNodes.put(type, nodes);
        }
        var content =
                List.copyOf(
                        behaviours
                                .getChildren()
                                .subList(firstNode + 1, behaviours.getChildren().size()));
        configureExpansion(
                toggle,
                new ExpansionKey(false, sourceEditor, arena.getText(), object.id(), type, addition),
                "toggle-behaviour-" + type + (addition ? "-local" : ""),
                type,
                content);
    }

    private void repairField(GameObject object, EditorScene.FieldIssue issue) {
        if (object.prefab() != null
                && !issue.override()
                && !object.instanceOwns(issue.key().behaviour())) {
            openPrefab.fire();
            return;
        }
        var dialog = new TextInputDialog();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(context.text("arenas.repairField"));
        dialog.setHeaderText(
                context.text(
                        "arenas.repairDescription",
                        issue.key().field(),
                        issue.savedJson(),
                        issue.message(),
                        repairExpected(object, issue.key())));
        dialog.setContentText(context.text("arenas.repairReplacement"));
        ButtonType reset =
                new ButtonType(context.text("arenas.repairReset"), ButtonBar.ButtonData.OTHER);
        if (issue.override()) dialog.getDialogPane().getButtonTypes().add(reset);
        dialog.setResultConverter(button ->
                button == reset
                        ? null
                        : button == ButtonType.OK ? dialog.getEditor().getText() : null);
        var resetRequested = new boolean[1];
        if (issue.override())
            dialog.getDialogPane()
                    .lookupButton(reset)
                    .addEventFilter(javafx.event.ActionEvent.ACTION, e -> resetRequested[0] = true);
        var replacement = dialog.showAndWait();
        if (resetRequested[0]) write.accept(() -> document.repairField(object, issue, "", true));
        else
            replacement.ifPresent(
                    value -> write.accept(() -> document.repairField(object, issue, value, false)));
    }

    private String repairExpected(GameObject object, PropertyKey key) {
        var integer = object.properties().get(key);
        if (integer != null)
            return context.text(
                    "arenas.repairInteger", integer.field().minimum(), integer.field().maximum());
        var vector = object.vectors().get(key);
        if (vector != null)
            return context.text(
                    "arenas.repairVector", vector.field().minimum(), vector.field().maximum());
        var reference = object.references().get(key);
        if (reference != null)
            return context.text(
                    reference.field().bankRoute() == null
                            ? "arenas.repairObjectReference"
                            : "arenas.repairBankReference");
        return "";
    }

    /** Reserves preview height before image loading and while the Inspector is disabled. */
    static Button spritePreviewButton(javafx.scene.image.ImageView image, String text) {
        var choose = new Button(text, image);
        choose.setMinSize(0, 184);
        choose.setPrefSize(184, 184);
        choose.setMaxSize(184, 184);
        choose.getStyleClass().add("sprite-sample");
        image.fitWidthProperty().bind(Bindings.max(0, choose.widthProperty().subtract(20)));
        image.fitHeightProperty().bind(Bindings.max(0, choose.heightProperty().subtract(20)));
        choose.setContentDisplay(ContentDisplay.TOP);
        return choose;
    }

    private void addSpritePreview(GameObject object, String type, boolean inherited) {
        var tile = bankEditors.get(new PropertyKey(type, "tile"));
        var palette = bankEditors.get(new PropertyKey(type, "palette"));
        var pivot = vectorEditors.get(new PropertyKey(type, "pivot"));
        if (glyphBanks == null || tile == null || palette == null || pivot == null) return;
        var pivotFields = pivot.group();
        var image = new javafx.scene.image.ImageView();
        image.setSmooth(false);
        image.setPreserveRatio(true);
        var choose = spritePreviewButton(image, context.text("arenas.spriteChooseEmpty"));
        choose.setId("sprite-choose");
        choose.setDisable(true);
        choose.setAccessibleText(context.text("arenas.spriteChooseTitle"));
        choose.setOnAction(event ->
                SpriteSelectionDialog.show(
                                getScene().getWindow(),
                                dialogs.get(),
                                worker,
                                report,
                                glyphBanks,
                                tile.options(),
                                tile.value(),
                                palette.value())
                        .ifPresent(selection -> {
                            tile.setValue(selection.tile());
                            palette.setValue(selection.palette());
                        }));
        var button = new Button(context.text("arenas.spritePivot"));
        button.setId("sprite-pivot");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setDisable(true);
        var mismatch = new Label(context.text("arenas.spriteBankMismatch"));
        mismatch.setWrapText(true);
        mismatch.getStyleClass().add("arena-invalid");
        mismatch.managedProperty().bind(mismatch.visibleProperty());
        var sample = new StackPane(choose);
        sample.setMaxWidth(Double.MAX_VALUE);
        var box = new VBox(6, sample, pivotFields, button, mismatch);
        if (tile.inherited()) {
            var resets = new HBox(4, tile.takeResetButton(), palette.takeResetButton());
            box.getChildren().add(resets);
        }
        box.setId("sprite-preview");
        behaviours.getChildren().add(box);
        var ticket = new long[1];
        Runnable refresh =
                () -> {
                    long revision = ++ticket[0];
                    choose.setDisable(!tile.loaded());
                    var t = tile.value();
                    var selectedPalette = palette.value();
                    mismatch.setVisible(
                            t.bankId() != null
                                    && selectedPalette.bankId() != null
                                    && !t.bankId().equals(selectedPalette.bankId()));
                    image.setImage(null);
                    choose.setText(context.text("arenas.spriteChooseEmpty"));
                    button.setDisable(true);
                    if (t.bankId() == null
                            || !t.bankId().equals(selectedPalette.bankId())
                            || t.memberId() == null
                            || selectedPalette.memberId() == null) return;
                    var option =
                            tile.options().stream()
                                    .filter(b -> b.id().equals(t.bankId()))
                                    .findFirst()
                                    .orElse(null);
                    if (option == null) return;
                    CompletableFuture.supplyAsync(
                                    () -> {
                                        var bank =
                                                SpriteSelectionDialog.findBank(glyphBanks, option);
                                        if (bank == null) return null;
                                        var ref = bank.reference();
                                        var entries = glyphBanks.entries(ref);
                                        var entry =
                                                entries.stream()
                                                        .filter(e -> e.id().equals(t.memberId()))
                                                        .findFirst()
                                                        .orElse(null);
                                        if (entry == null) return null;
                                        var pixels =
                                                glyphBanks
                                                        .pixels(
                                                                bank,
                                                                List.of(entry),
                                                                Runnable::run,
                                                                () -> {})
                                                        .get(entry.id());
                                        if (pixels == null) return null;
                                        var palettes = glyphBanks.paletteInventory(ref).palettes();
                                        var chosen =
                                                palettes.stream()
                                                        .filter(v ->
                                                                v.id().equals(
                                                                                selectedPalette
                                                                                        .memberId()))
                                                        .findFirst()
                                                        .orElse(null);
                                        if (chosen == null) return null;
                                        var original =
                                                palettes.stream()
                                                        .filter(v ->
                                                                v.original()
                                                                        && v.scheme()
                                                                                .equals(
                                                                                        chosen
                                                                                                .scheme()))
                                                        .findFirst()
                                                        .orElse(null);
                                        var colors = pixels.argb().clone();
                                        if (!chosen.original()
                                                && original != null
                                                && original.artifacts().contains(entry.id())) {
                                            for (int i = 0; i < colors.length; i++) {
                                                for (int j = 0;
                                                        j < original.colors().size()
                                                                && j < chosen.colors().size();
                                                        j++) {
                                                    if (colors[i]
                                                            == Integer.rotateRight(
                                                                    original.colors()
                                                                            .get(j)
                                                                            .intValue(),
                                                                    8)) {
                                                        colors[i] =
                                                                Integer.rotateRight(
                                                                        chosen.colors()
                                                                                .get(j)
                                                                                .intValue(),
                                                                        8);
                                                        break;
                                                    }
                                                }
                                            }
                                        }
                                        return new p.studio.api.assets.GlyphBanks.Tile(
                                                pixels.width(), pixels.height(), colors);
                                    },
                                    worker)
                            .whenCompleteAsync(
                                    (result, error) -> {
                                        if (revision != ticket[0] || context.isClosed()) return;
                                        if (error != null) {
                                            report.accept(error);
                                            return;
                                        }
                                        if (result == null) return;
                                        var rendered =
                                                new javafx.scene.image.WritableImage(
                                                        result.width(), result.height());
                                        rendered.getPixelWriter()
                                                .setPixels(
                                                        0,
                                                        0,
                                                        result.width(),
                                                        result.height(),
                                                        javafx.scene.image.PixelFormat
                                                                .getIntArgbInstance(),
                                                        result.argb(),
                                                        0,
                                                        result.width());
                                        image.setImage(rendered);
                                        choose.setText("");
                                        button.setDisable(false);
                                        button.setOnAction(event -> {
                                            int selectedX, selectedY;
                                            try {
                                                selectedX = Integer.parseInt(pivot.x().getText());
                                                selectedY = Integer.parseInt(pivot.y().getText());
                                            } catch (NumberFormatException ignored) {
                                                selectedX = 0;
                                                selectedY = 0;
                                            }
                                            SpritePivotDialog.show(
                                                            getScene().getWindow(),
                                                            dialogs.get(),
                                                            rendered,
                                                            result.width(),
                                                            result.height(),
                                                            selectedX,
                                                            selectedY)
                                                    .ifPresent(pixel -> {
                                                        pivot.x()
                                                                .setText(
                                                                        Integer.toString(
                                                                                pixel.x()));
                                                        pivot.y()
                                                                .setText(
                                                                        Integer.toString(
                                                                                pixel.y()));
                                                    });
                                        });
                                    },
                                    Platform::runLater);
                };
        tile.onSelection(refresh);
        palette.onSelection(refresh);
        refresh.run();
    }

    private record ReferenceOption(BehaviourReferenceTarget target, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record ReferenceEditor(
            ComboBox<ReferenceOption> input,
            BehaviourReferenceProperty property,
            BooleanProperty local) {
        BehaviourReferenceTarget value() {
            return input.getValue() == null ? property.value() : input.getValue().target();
        }

        boolean changed() {
            return !value().equals(property.value()) || local.get() != property.overridden();
        }
    }

    private void addReferenceField(
            PropertyKey key, BehaviourReferenceProperty property, boolean inherited) {
        var input = new ComboBox<ReferenceOption>();
        input.setId("reference-" + key.behaviour() + "-" + key.field());
        input.setMinWidth(0);
        input.setMaxWidth(Double.MAX_VALUE);
        var field = property.field();
        var label = new Label(field.labelText() == null ? key.field() : field.labelText());
        label.setWrapText(true);
        label.setLabelFor(input);
        label.getStyleClass().add("arena-caption");
        if (field.optional())
            input.getItems()
                    .add(
                            new ReferenceOption(
                                    new BehaviourReferenceTarget(null),
                                    context.text("arenas.referenceNone")));
        addReferenceOptions(input, composition, field.targetType(), "");
        input.setValue(referenceOption(input, property.value()));
        var selected = new Tooltip();
        selected.textProperty().bind(input.valueProperty().map(ReferenceOption::label));
        input.setTooltip(selected);
        var local = new SimpleBooleanProperty(property.overridden());
        var editor = new ReferenceEditor(input, property, local);
        referenceEditors.put(key, editor);
        input.valueProperty()
                .addListener((o, before, after) -> {
                    if (inherited) local.set(true);
                    validate();
                });
        var group = new VBox(3, label);
        group.getStyleClass().add("arena-behaviour-property");
        if (inherited) {
            var reset = new Button("", ArenaIcon.of("undo", context));
            reset.setId(input.getId() + "-reset");
            reset.setMinWidth(Region.USE_PREF_SIZE);
            reset.getStyleClass().add("arena-field-reset");
            var sourceName = current.prefab().asset().name();
            reset.accessibleTextProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(settings ->
                                            context.text(
                                                    "arenas.resetField",
                                                    sourceName,
                                                    referenceOption(
                                                                    input,
                                                                    property.inheritedValue())
                                                            .label())));
            var tooltip = new Tooltip();
            tooltip.textProperty().bind(reset.accessibleTextProperty());
            reset.setTooltip(tooltip);
            reset.disableProperty().bind(local.not());
            reset.setOnAction(event -> {
                input.setValue(referenceOption(input, property.inheritedValue()));
                local.set(false);
                validate();
            });
            group.pseudoClassStateChanged(OVERRIDDEN, local.get());
            local.addListener(
                    (obs, old, active) -> group.pseudoClassStateChanged(OVERRIDDEN, active));
            HBox.setHgrow(input, Priority.ALWAYS);
            var row = new HBox(4, input, reset);
            row.setAlignment(Pos.CENTER_LEFT);
            group.getChildren().add(row);
        } else {
            group.getChildren().add(input);
        }
        behaviours.getChildren().add(group);
    }

    private static void addReferenceOptions(
            ComboBox<ReferenceOption> input,
            List<GameObject> roots,
            String targetType,
            String parent) {
        for (var object : roots) {
            String path = parent + object.name();
            if (object.behaviours().contains(targetType))
                input.getItems()
                        .add(
                                new ReferenceOption(
                                        new BehaviourReferenceTarget(object.id()),
                                        path + " [" + object.id() + "]"));
            addReferenceOptions(input, object.children(), targetType, path + " / ");
        }
    }

    private static void addUIReferenceOptions(
            ComboBox<ReferenceOption> input,
            List<EditorScene.GameObjectUI> roots,
            String targetType,
            String parent) {
        for (var object : roots) {
            String path = parent + object.name();
            if (object.behaviours().stream()
                            .filter(behaviour -> behaviour.type().equals(targetType))
                            .count()
                    == 1)
                input.getItems()
                        .add(
                                new ReferenceOption(
                                        new BehaviourReferenceTarget(object.id()),
                                        path + " [" + object.id() + "]"));
            addUIReferenceOptions(input, object.children(), targetType, path + " / ");
        }
    }

    private ReferenceOption referenceOption(
            ComboBox<ReferenceOption> input, BehaviourReferenceTarget target) {
        for (var option : input.getItems()) {
            if (option.target().equals(target)) return option;
        }
        String id = target.objectId();
        return new ReferenceOption(
                target,
                context.text("arenas.referenceMissing") + (id == null ? "" : " [" + id + "]"));
    }

    private record IntegerEditor(
            TextField input, Label error, IntegerProperty property, BooleanProperty local) {
        int value() {
            return property.field().checked(Integer.parseInt(input.getText().strip()));
        }

        boolean changed() {
            return value() != property.value() || local.get() != property.overridden();
        }
    }

    private record UIVectorEditor(TextField x, TextField y, EditorScene.Vector2Field field) {
        EditorScene.Vector2 value() {
            return field.checked(
                    new EditorScene.Vector2(
                            Integer.parseInt(x.getText().strip()),
                            Integer.parseInt(y.getText().strip())));
        }
    }

    private record VectorEditor(
            TextField x,
            TextField y,
            Label error,
            VBox group,
            EditorScene.Vector2Property property,
            BooleanProperty local) {
        EditorScene.Vector2 value() {
            int vx = Integer.parseInt(x.getText().strip());
            int vy = Integer.parseInt(y.getText().strip());
            var field = property.field();
            if (vx < field.minimum()
                    || vx > field.maximum()
                    || vy < field.minimum()
                    || vy > field.maximum())
                throw new IllegalArgumentException("Vector coordinate outside field range");
            return new EditorScene.Vector2(vx, vy);
        }

        boolean changed() {
            return !value().equals(property.value()) || local.get() != property.overridden();
        }
    }

    private VectorEditor vectorField(
            PropertyKey key, EditorScene.Vector2Property property, boolean inherited) {
        var vx = input("behaviour-" + key.behaviour() + "-" + key.field() + "-x");
        var vy = input("behaviour-" + key.behaviour() + "-" + key.field() + "-y");
        vx.setText(Integer.toString(property.value().x()));
        vy.setText(Integer.toString(property.value().y()));
        ArenaMenus.installTextMenu(vx, context);
        ArenaMenus.installTextMenu(vy, context);
        var title = new Label();
        title.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s ->
                                        property.field()
                                                .label(s.language().locale(), key.field())));
        title.getStyleClass().add("arena-caption");
        var field = property.field();
        var controls = vectorPair(vx, vy, field.minimum(), field.maximum());
        title.setLabelFor(controls);
        var local = new SimpleBooleanProperty(property.overridden());
        var row = new HBox(4, controls);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(controls, Priority.ALWAYS);
        controls.setMinWidth(0);
        if (inherited) {
            var reset = new Button("", ArenaIcon.of("undo", context));
            reset.setId("behaviour-" + key.behaviour() + "-" + key.field() + "-reset");
            reset.getStyleClass().add("arena-field-reset");
            reset.disableProperty().bind(local.not());
            reset.setOnAction(event -> {
                vx.setText(Integer.toString(property.inheritedValue().x()));
                vy.setText(Integer.toString(property.inheritedValue().y()));
                local.set(false);
                validate();
            });
            row.getChildren().add(reset);
        }
        var error = new Label();
        error.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(s ->
                                        context.text(
                                                "arenas.integerRange",
                                                field.minimum(),
                                                field.maximum())));
        error.getStyleClass().add("arena-invalid");
        error.setWrapText(true);
        error.managedProperty().bind(error.visibleProperty());
        error.setVisible(false);
        var group = new VBox(3, title, row, error);
        for (var input : List.of(vx, vy)) {
            input.textProperty()
                    .addListener((o, before, after) -> {
                        if (inherited) local.set(true);
                        validate();
                    });
            input.setOnAction(event -> submit());
        }
        return new VectorEditor(vx, vy, error, group, property, local);
    }

    private void addIntegerField(PropertyKey key, IntegerProperty property, boolean inherited) {
        behaviours.getChildren().add(integerField(key, property, inherited));
    }

    private VBox integerField(PropertyKey key, IntegerProperty property, boolean inherited) {
        var field = input("behaviour-" + key.behaviour() + "-" + key.field());
        ArenaMenus.installTextMenu(field, context);
        field.setText(Integer.toString(property.value()));
        var label = new Label();
        label.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(settings ->
                                        property.field()
                                                .label(settings.language().locale(), key.field())));
        label.setWrapText(true);
        label.setLabelFor(field);
        if (property.field().tipCode() != null || property.field().tipText() != null) {
            var tooltip = new javafx.scene.control.Tooltip();
            tooltip.textProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(settings ->
                                            property.field().tip(settings.language().locale())));
            label.setTooltip(tooltip);
            field.setTooltip(tooltip);
        }
        label.getStyleClass().add("arena-caption");
        var spec = property.field();
        Region control =
                switch (spec.control()) {
                    case INPUT -> field;
                    case STEPPER ->
                            new IntegerStepper(
                                    label, field, spec.minimum(), spec.maximum(), context);
                    case SLIDER ->
                            new IntegerSlider(
                                    label, field, spec.minimum(), spec.maximum(), property.value());
                };
        var error = new Label();
        error.textProperty()
                .bind(
                        context.settingsProperty()
                                .map(settings ->
                                        context.text(
                                                "arenas.integerRange",
                                                spec.minimum(),
                                                spec.maximum())));
        error.getStyleClass().add("arena-invalid");
        error.setWrapText(true);
        error.managedProperty().bind(error.visibleProperty());
        var group = new VBox(3, label);
        var local = new SimpleBooleanProperty(property.overridden());
        var link = current.prefab();
        if (inherited) {
            var reset = new Button("", ArenaIcon.of("undo", context));
            reset.setId(field.getId() + "-reset");
            reset.getStyleClass().add("arena-field-reset");
            reset.setMinWidth(Region.USE_PREF_SIZE);
            reset.accessibleTextProperty()
                    .bind(
                            context.settingsProperty()
                                    .map(settings ->
                                            context.text(
                                                    "arenas.resetField",
                                                    link.asset().name(),
                                                    property.inheritedValue())));
            var tooltip = new Tooltip();
            tooltip.textProperty().bind(reset.accessibleTextProperty());
            reset.setTooltip(tooltip);
            reset.disableProperty().bind(local.not());
            reset.setOnAction(event -> {
                field.setText(Integer.toString(property.inheritedValue()));
                local.set(false);
                validate();
            });
            group.pseudoClassStateChanged(OVERRIDDEN, local.get());
            local.addListener(
                    (obs, old, active) -> group.pseudoClassStateChanged(OVERRIDDEN, active));
            HBox.setHgrow(control, Priority.ALWAYS);
            control.setMinWidth(0);
            var row = new HBox(4, control, reset);
            row.setAlignment(Pos.CENTER_LEFT);
            group.getChildren().add(row);
        } else {
            group.getChildren().add(control);
        }
        group.getChildren().add(error);
        group.getStyleClass().add("arena-behaviour-property");
        propertyEditors.put(key, new IntegerEditor(field, error, property, local));
        field.textProperty()
                .addListener((obs, before, after) -> {
                    if (inherited) local.set(true);
                    validate();
                });
        field.setOnAction(event -> submit());
        return group;
    }

    private Transform draft() {
        return new Transform(
                Integer.parseInt(x.getText().strip()), Integer.parseInt(y.getText().strip()));
    }

    private void validate() {
        if (filling || current == null) return;
        boolean wasChanged = draftChanged;
        var invalidBehaviours = new LinkedHashSet<String>();
        boolean valid = !name.getText().isBlank();
        boolean changed = !name.getText().strip().equals(current.name());
        try {
            changed |= !draft().equals(current.transform());
        } catch (IllegalArgumentException badNumber) {
            valid = false;
            changed = true;
        }
        invalid.setVisible(!valid);
        for (var entry : propertyEditors.entrySet()) {
            var editor = entry.getValue();
            try {
                changed |= editor.changed();
                editor.error().setVisible(false);
            } catch (IllegalArgumentException badInteger) {
                changed = true;
                editor.error().setVisible(true);
                valid = false;
                invalidBehaviours.add(entry.getKey().behaviour());
            }
        }
        for (var entry : vectorEditors.entrySet()) {
            var editor = entry.getValue();
            try {
                changed |= editor.changed();
                editor.error().setVisible(false);
            } catch (IllegalArgumentException badVector) {
                changed = true;
                editor.error().setVisible(true);
                valid = false;
                invalidBehaviours.add(entry.getKey().behaviour());
            }
        }
        referenceEditors.forEach((key, editor) -> {
            var selected = editor.input().getValue();
            if (selected == null
                    || !editor.input().getItems().contains(selected)
                    || !editor.property().field().optional()
                            && selected.target().objectId() == null) {
                invalidBehaviours.add(key.behaviour());
            }
        });
        if (arenaBanksLoaded) {
            bankEditors.forEach((key, editor) -> {
                var property = current.references().get(key);
                if (!editor.available()
                        || !property.field().optional() && editor.value().bankId() == null) {
                    invalidBehaviours.add(key.behaviour());
                }
            });
        }
        var spriteTile = bankEditors.get(new PropertyKey("SpriteRenderer", "tile"));
        var spritePalette = bankEditors.get(new PropertyKey("SpriteRenderer", "palette"));
        if (spriteTile != null
                && spritePalette != null
                && spriteTile.value().bankId() != null
                && spritePalette.value().bankId() != null
                && !spriteTile.value().bankId().equals(spritePalette.value().bankId())) {
            invalidBehaviours.add("SpriteRenderer");
            valid = false;
        }
        var invalidState = PseudoClass.getPseudoClass("invalid");
        behaviourValidationNodes.forEach((type, nodes) ->
                nodes.forEach(node ->
                        node.pseudoClassStateChanged(
                                invalidState, invalidBehaviours.contains(type))));
        changed |= referenceEditors.values().stream().anyMatch(ReferenceEditor::changed);
        changed |= bankEditors.values().stream().anyMatch(BankMemberPicker::changed);
        valid &= bankEditors.values().stream().noneMatch(BankMemberPicker::incomplete);
        draftChanged = changed;
        apply.setVisible(changed || !valid);
        apply.setDisable(!valid || !changed);
        if (wasChanged && !changed) Platform.runLater(draftCleared);
    }

    void onDraftCleared(Runnable action) {
        draftCleared = action;
    }

    boolean hasPendingEdits() {
        return tileDraftChanged
                || (current != null ? draftChanged : uiCommit != null && uiCommit.isVisible());
    }

    private void submit() {
        if (current == null || !apply.isVisible() || apply.isDisabled()) return;
        var changes = new LinkedHashMap<PropertyKey, Integer>();
        var vectors = new LinkedHashMap<PropertyKey, EditorScene.Vector2>();
        var resets = new LinkedHashSet<PropertyKey>();
        propertyEditors.forEach((key, editor) -> {
            if (editor.changed()) {
                if (editor.property().overridden() && !editor.local().get()) resets.add(key);
                else changes.put(key, editor.value());
            }
        });
        vectorEditors.forEach((key, editor) -> {
            if (!editor.changed()) return;
            if (editor.property().overridden() && !editor.local().get()) resets.add(key);
            else vectors.put(key, editor.value());
        });
        var references = new LinkedHashMap<PropertyKey, BehaviourReferenceTarget>();
        bankEditors.forEach((key, editor) -> {
            if (!editor.changed()) return;
            if (editor.resetRequested()) resets.add(key);
            else references.put(key, editor.value());
        });
        referenceEditors.forEach((key, editor) -> {
            if (editor.changed()) {
                if (editor.property().overridden() && !editor.local().get()) resets.add(key);
                else references.put(key, editor.value());
            }
        });
        var target = document;
        var object = current;
        var editedName = name.getText().strip();
        var transform = draft();
        write.accept(() ->
                target.edit(object, editedName, transform, changes, references, vectors, resets));
    }
}
