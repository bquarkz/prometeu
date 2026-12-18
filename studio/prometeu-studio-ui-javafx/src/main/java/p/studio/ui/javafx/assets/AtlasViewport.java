package p.studio.ui.javafx.assets;

import java.util.Locale;
import java.util.Map;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import p.studio.api.assets.GlyphBanks;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Shared atlas viewport. Editing and selection policies belong to its callers. */
public final class AtlasViewport {
    private final Canvas canvas;
    private final Pane surface;
    private final StackPane area;
    private final ScrollPane scroll;
    private final AtlasMinimap minimap;
    private final Slider slider;
    private final Label zoomLabel = new Label();
    private final HBox controls;
    private final StackPane viewport;
    private final SimpleBooleanProperty hasContent = new SimpleBooleanProperty(false);
    private final Runnable redraw;
    private final Runnable zoomChanged;
    private boolean panning, minimapScheduled;
    private double panX, panY, panH, panV;
    private int width = 528, height = 528;
    private Map<GlyphBanks.Point, Image> images = Map.of();

    public AtlasViewport(
            AppearanceContext context,
            Canvas canvas,
            Pane surface,
            Runnable redraw,
            Runnable zoomChanged) {
        this.canvas = canvas;
        this.surface = surface;
        this.redraw = redraw;
        this.zoomChanged = zoomChanged;
        canvas.setManaged(false);
        surface.getChildren().add(canvas);
        area = new StackPane(surface);
        area.getStyleClass().add("bank-atlas-surface");
        area.setAlignment(Pos.TOP_CENTER);
        area.setPadding(Insets.EMPTY);
        scroll = new ScrollPane(area);
        scroll.getStyleClass().add("bank-atlas-surface");
        scroll.setId("banks-atlas-scroll");
        scroll.setFitToWidth(true);
        scroll.setPannable(false);
        scroll.setMinWidth(0);
        slider = new Slider(1, 16, 1);
        slider.setId("banks-zoom-slider");
        slider.getStyleClass().add("bank-zoom-slider");
        slider.setPrefWidth(160);
        slider.setMinWidth(80);
        slider.setBlockIncrement(.25);
        zoomLabel.setId("banks-zoom-label");
        zoomLabel.setMinWidth(55);
        updateZoomLabel();
        context.observe(() -> slider.setAccessibleText(context.text("play.zoom")));
        slider.valueProperty()
                .addListener((o, old, value) -> {
                    updateZoomLabel();
                    zoomChanged.run();
                });
        scroll.addEventFilter(
                ScrollEvent.SCROLL,
                e -> {
                    if (e.getDeltaY() != 0) {
                        slider.setValue(
                                Math.max(
                                        slider.getMin(),
                                        Math.min(
                                                slider.getMax(),
                                                zoom() + (e.getDeltaY() > 0 ? .25 : -.25))));
                        e.consume();
                    }
                });
        scroll.addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                e -> {
                    if (e.getButton() == MouseButton.MIDDLE) {
                        panning = true;
                        panX = e.getScreenX();
                        panY = e.getScreenY();
                        panH = scroll.getHvalue();
                        panV = scroll.getVvalue();
                        scroll.setCursor(Cursor.CLOSED_HAND);
                        e.consume();
                    }
                });
        scroll.addEventFilter(
                MouseEvent.MOUSE_DRAGGED,
                e -> {
                    if (panning) {
                        double w =
                                Math.max(
                                        0,
                                        area.getLayoutBounds().getWidth()
                                                - scroll.getViewportBounds().getWidth());
                        double h =
                                Math.max(
                                        0,
                                        area.getLayoutBounds().getHeight()
                                                - scroll.getViewportBounds().getHeight());
                        if (w > 0)
                            scroll.setHvalue(
                                    Math.max(0, Math.min(1, panH - (e.getScreenX() - panX) / w)));
                        if (h > 0)
                            scroll.setVvalue(
                                    Math.max(0, Math.min(1, panV - (e.getScreenY() - panY) / h)));
                        e.consume();
                    }
                });
        scroll.addEventFilter(
                MouseEvent.MOUSE_RELEASED,
                e -> {
                    if (panning && e.getButton() == MouseButton.MIDDLE) {
                        panning = false;
                        scroll.setCursor(Cursor.DEFAULT);
                        e.consume();
                    }
                });
        minimap = new AtlasMinimap();
        minimap.onNavigate(this::navigateMinimap);
        var toggle = new ToggleButton();
        toggle.setId("banks-minimap-toggle");
        StudioIconButton.configure(toggle, CodeIcon.MINIMAP, context, "banks.minimap");
        var overflow =
                Bindings.createBooleanBinding(
                        () -> {
                            var v = scroll.getViewportBounds();
                            var c = area.getLayoutBounds();
                            return v.getWidth() > 0
                                    && v.getHeight() > 0
                                    && (c.getWidth() > v.getWidth() + .5
                                            || c.getHeight() > v.getHeight() + .5);
                        },
                        scroll.viewportBoundsProperty(),
                        area.layoutBoundsProperty());
        toggle.disableProperty().bind(overflow.not().or(hasContent.not()));
        minimap.visibleProperty()
                .bind(toggle.selectedProperty().and(toggle.disableProperty().not()));
        minimap.managedProperty().bind(minimap.visibleProperty());
        minimap.visibleProperty().addListener((o, a, b) -> scheduleMinimap());
        scroll.hvalueProperty().addListener((o, a, b) -> redraw.run());
        scroll.vvalueProperty().addListener((o, a, b) -> redraw.run());
        scroll.viewportBoundsProperty().addListener((o, a, b) -> redraw.run());
        area.layoutBoundsProperty().addListener((o, a, b) -> scheduleMinimap());
        StackPane.setAlignment(minimap, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(minimap, new Insets(0, 18, 18, 0));
        viewport = new StackPane(scroll, minimap);
        viewport.setMinWidth(0);
        controls = new HBox(6, slider, zoomLabel, toggle);
        controls.setAlignment(Pos.CENTER_RIGHT);
    }

    private void updateZoomLabel() {
        zoomLabel.setText(String.format(Locale.ROOT, "%.2f×", zoom()));
    }

    public double zoom() {
        return slider.getValue();
    }

    public Canvas canvas() {
        return canvas;
    }

    public ScrollPane scroll() {
        return scroll;
    }

    public StackPane viewport() {
        return viewport;
    }

    public HBox controls() {
        return controls;
    }

    public void setDimensions(int width, int height) {
        this.width = width;
        this.height = height;
        surface.setMinSize(width * zoom(), height * zoom());
        surface.setPrefSize(width * zoom(), height * zoom());
        surface.setMaxSize(width * zoom(), height * zoom());
    }

    public void setContent(boolean present) {
        hasContent.set(present);
    }

    public void setImages(Map<GlyphBanks.Point, Image> images) {
        this.images = images;
        scheduleMinimap();
    }

    public void layoutCanvas() {
        double w = Math.min(width * zoom(), Math.ceil(scroll.getViewportBounds().getWidth()));
        double h = Math.min(height * zoom(), Math.ceil(scroll.getViewportBounds().getHeight()));
        if (w <= 0 || h <= 0) return;
        canvas.relocate(
                Math.round(scroll.getHvalue() * (width * zoom() - w)),
                Math.round(scroll.getVvalue() * (height * zoom() - h)));
        if (canvas.getWidth() != w) canvas.setWidth(w);
        if (canvas.getHeight() != h) canvas.setHeight(h);
    }

    public GlyphBanks.Point pointAt(double x, double y) {
        if (x < 0 || y < 0 || x >= canvas.getWidth() || y >= canvas.getHeight()) return null;
        return new GlyphBanks.Point(
                (int) ((x + canvas.getLayoutX()) / zoom()),
                (int) ((y + canvas.getLayoutY()) / zoom()));
    }

    private void scheduleMinimap() {
        if (!minimap.isVisible() || minimapScheduled) return;
        minimapScheduled = true;
        Platform.runLater(() -> {
            minimapScheduled = false;
            drawMinimap();
        });
    }

    private void drawMinimap() {
        if (!minimap.isVisible() || canvas.getScene() == null) return;
        var node = scroll.lookup(".viewport");
        if (node == null) return;
        var visible = node.localToScene(node.getBoundsInLocal());
        var bounds = surface.localToScene(surface.getBoundsInLocal());
        if (bounds == null || visible == null || bounds.getWidth() <= 0 || bounds.getHeight() <= 0)
            return;
        double x =
                Math.max(
                        0, Math.min(1, (visible.getMinX() - bounds.getMinX()) / bounds.getWidth()));
        double y =
                Math.max(
                        0,
                        Math.min(1, (visible.getMinY() - bounds.getMinY()) / bounds.getHeight()));
        double right =
                Math.max(
                        0, Math.min(1, (visible.getMaxX() - bounds.getMinX()) / bounds.getWidth()));
        double bottom =
                Math.max(
                        0,
                        Math.min(1, (visible.getMaxY() - bounds.getMinY()) / bounds.getHeight()));
        minimap.render(
                width, height, images, x, y, Math.max(0, right - x), Math.max(0, bottom - y));
    }

    private void navigateMinimap(double x, double y) {
        var node = scroll.lookup(".viewport");
        if (node == null || canvas.getScene() == null) return;
        var visible = node.localToScene(node.getBoundsInLocal());
        var bounds = surface.localToScene(surface.getBoundsInLocal());
        if (visible == null || bounds == null) return;
        var content = scroll.getContent().getLayoutBounds();
        double w = Math.max(0, content.getWidth() - scroll.getViewportBounds().getWidth());
        double h = Math.max(0, content.getHeight() - scroll.getViewportBounds().getHeight());
        if (w > 0)
            scroll.setHvalue(
                    Math.max(
                            scroll.getHmin(),
                            Math.min(
                                    scroll.getHmax(),
                                    scroll.getHvalue()
                                            + (bounds.getMinX()
                                                            + x * bounds.getWidth()
                                                            - (visible.getMinX()
                                                                    + visible.getWidth() / 2))
                                                    / w
                                                    * (scroll.getHmax() - scroll.getHmin()))));
        if (h > 0)
            scroll.setVvalue(
                    Math.max(
                            scroll.getVmin(),
                            Math.min(
                                    scroll.getVmax(),
                                    scroll.getVvalue()
                                            + (bounds.getMinY()
                                                            + y * bounds.getHeight()
                                                            - (visible.getMinY()
                                                                    + visible.getHeight() / 2))
                                                    / h
                                                    * (scroll.getVmax() - scroll.getVmin()))));
        scheduleMinimap();
    }
}
