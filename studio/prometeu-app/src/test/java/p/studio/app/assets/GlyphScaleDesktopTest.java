package p.studio.app.assets;

import javafx.application.Platform;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.app.StudioUiFactory;
import p.studio.ui.javafx.assets.AssetsTab;
import p.studio.ui.javafx.assets.BanksTab;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.assets.GlyphBanksDesktopTest.*;

@Tag("integration")
class GlyphScaleDesktopTest {
    @TempDir Path temp;

    @FunctionalInterface interface Action { void run() throws Exception; }

    private Map<String, Long> measure(String name, int expectedRecords, int expectedPngs, Action action) throws Exception {
        return measure(name, expectedRecords, expectedPngs, null, action);
    }

    private Map<String, Long> measure(String name, int expectedRecords, int expectedPngs, Path pngBank, Action action) throws Exception {
        return measure(name, expectedRecords, expectedPngs, pngBank, null, action);
    }

    private Map<String, Long> measure(String name, int expectedRecords, int expectedPngs, Path pngBank,
                                      Integer expectedManifests, Action action) throws Exception {
        try (var recording = new Recording()) {
            recording.enable("jdk.FileRead").withThreshold(Duration.ZERO).withoutStackTrace();
            recording.start();
            long start = System.nanoTime();
            action.run();
            double elapsed = (System.nanoTime() - start) / 1e6;
            recording.stop();
            var file = temp.resolve("reads.jfr");
            recording.dump(file);
            var sources = new HashMap<String, Long>();
            var pngs = new HashSet<String>();
            var manifests = new HashSet<String>();
            var atlases = new HashSet<String>();
            long unvisitedBankBytes = 0;
            int reads = 0;
            try (var events = new RecordingFile(file)) {
                while (events.hasMoreEvents()) {
                    var event = events.readEvent();
                    String path = event.getString("path");
                    if (path != null && Path.of(path).endsWith("asset.json")) {
                        manifests.add(path);
                        if (Path.of(path).endsWith("lab/terrain/atlas_00/asset.json"))
                            unvisitedBankBytes += Math.max(0, event.getLong("bytesRead"));
                    }
                    if (path != null && path.endsWith(".atlas")) atlases.add(path);
                    if (path != null && path.endsWith(".png")) pngs.add(path);
                    if (path != null && path.replace('\\','/').contains("/assets/.library/") && path.endsWith(".json")) {
                        sources.merge(path, event.getLong("bytesRead"), Long::sum);
                        reads++;
                    }
                }
            }
            System.out.printf(Locale.ROOT, "%s: %.1f ms, %d distinct library records, %d read events, %d bytes%n",
                    name, elapsed, sources.size(), reads, sources.values().stream().mapToLong(Long::longValue).sum());
            System.out.printf("%s: %d distinct PNGs read%n", name, pngs.size());
            if (name.endsWith("from disk cache")) {
                assertEquals(1, atlases.size());
                if ("apfs".equalsIgnoreCase(Files.getFileStore(temp).type())) assertTrue(pngs.isEmpty());
                else assertTrue(pngs.isEmpty() || pngs.size() == expectedPngs, "Unexpected source validation count");
            } else {
                assertEquals(expectedPngs, pngs.size(), name + " distinct PNGs");
            }
            if (pngBank != null) {
                for (String png : pngs) {
                    var bank = Path.of(png).getParent();
                    assertEquals(pngBank, bank.getParent().toRealPath().resolve(bank.getFileName()), png);
                }
            }
            if (name.equals("Banks first page")) assertTrue(unvisitedBankBytes <= 16384, "Read past the unvisited bank header");
            if (expectedManifests != null) assertEquals(expectedManifests.intValue(), manifests.size(), name + " distinct bank manifests");
            assertEquals(expectedRecords, sources.size(), name + " distinct library records");
            return sources;
        }
    }

    private static ScrollBar verticalBar(Control control) {
        control.applyCss();
        control.layout();
        return control.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                .map(ScrollBar.class::cast).filter(bar -> bar.getOrientation() == javafx.geometry.Orientation.VERTICAL)
                .findFirst().orElseThrow();
    }

    private static double thumbHeight(Control control) {
        var bar = verticalBar(control);
        assertTrue(bar.isVisible());
        double cellSize = control instanceof TreeView<?> tree ? tree.getFixedCellSize() : ((ListView<?>) control).getFixedCellSize();
        double visibleRows = control.getHeight() / cellSize;
        assertEquals(visibleRows / 61, bar.getVisibleAmount(), 2.0 / 61, "Scrollbar must represent all 61 rows");
        return bar.lookup(".thumb").getBoundsInParent().getHeight();
    }

    private static void assertAssetNameFits(ListView<?> sources, int index) {
        sources.applyCss();
        sources.layout();
        var cell = sources.lookupAll(".list-cell").stream()
                .filter(node -> node instanceof ListCell<?> row && row.getIndex() == index)
                .map(node -> (ListCell<?>)node).findFirst().orElseThrow();
        assertEquals(sources.getItems().get(index).toString(), cell.getText());
        var text = (javafx.scene.text.Text)cell.lookup(".text");
        double available = cell.getHeight() - cell.getInsets().getTop() - cell.getInsets().getBottom();
        assertTrue(text.getLayoutBounds().getHeight() <= available,
                () -> "Asset row " + index + " has " + available + "px for " + text.getLayoutBounds().getHeight() + "px of text");
    }

    private void editLinkedSheet(TabPane tabs, ListView<?> sources, Path root) throws Exception {
        String sheet = "sources/actors/sheet_16.png";
        var bank = root.resolve("assets/lab/actors/atlas_16");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var links = mapper.readTree(bank.resolve("library-glyphs.studio.json").toFile());
        var ids = new HashSet<String>();
        links.forEach(link -> ids.add(link.path("cropId").asText()));
        var record = root.resolve("assets/.library").resolve(links.get(0).path("sourceId").asText() + ".json");
        var manifest = Files.readAllBytes(bank.resolve("asset.json"));

        fx(() -> {
            int index = sources.getItems().stream().map(Object::toString).toList().indexOf(sheet);
            assertTrue(index >= 0);
            sources.getSelectionModel().select(index);
            return null;
        });
        await(() -> fx(() -> tabs.getScene().lookup("#studio-footer") instanceof Label label && label.getText().startsWith(sheet)));
        await(() -> fx(() -> tabs.lookup("#assets-uses").lookupAll(".list-cell").stream().anyMatch(cell -> cell instanceof ListCell<?> row && "assets.glyph.lab.actors.atlas_16".equals(row.getText()))));
        fx(() -> { ((Button)tabs.lookup("#assets-edit-import")).fire(); return null; });
        await(() -> fx(() -> javafx.stage.Window.getWindows().stream().anyMatch(window ->
                window.isShowing() && window.getScene().lookup("#image-import-dialog") != null)));
        var dialog = fx(() -> openDialog("image-import-dialog"));
        fx(() -> {
            assertTrue(((Label)dialog.lookup("#import-used-crops")).getText().contains("glyph.lab.actors.atlas_16"));
            ((ComboBox<?>)dialog.lookup("#import-mode")).getSelectionModel().selectFirst();
            ((Button)dialog.lookup("#import-clear")).fire();
            return null;
        });
        var canvas = fx(() -> (Canvas) dialog.lookup("#import-preview"));
        var expectedPosition = fx(() -> {
            var sizes = (ComboBox<?>)dialog.lookup("#import-tile-size");
            assertEquals(java.util.stream.IntStream.rangeClosed(1,32).map(i->i*8).boxed().toList(), sizes.getItems());
            var previousZoom = ((Label)dialog.lookup("#import-zoom")).getText();
            var scroll = new javafx.scene.input.ScrollEvent(javafx.scene.input.ScrollEvent.SCROLL,100,100,100,100,
                    false,false,false,false,false,false,0,40,0,40,javafx.scene.input.ScrollEvent.HorizontalTextScrollUnits.NONE,0,
                    javafx.scene.input.ScrollEvent.VerticalTextScrollUnits.NONE,0,0,null);
            // Zoom until both axes have room to pan.
            for (int i=0;i<4;i++) canvas.fireEvent(scroll.copyFor(canvas,canvas));
            assertNotEquals(previousZoom, ((Label)dialog.lookup("#import-zoom")).getText());
            assertEquals(16, sizes.getValue());
            var viewport = (ScrollPane)dialog.lookup("#import-viewport");
            viewport.setHvalue(0); viewport.setVvalue(0);
            canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED,200,200,MouseButton.MIDDLE,false,true));
            canvas.getOnMouseDragged().handle(mouse(MouseEvent.MOUSE_DRAGGED,120,110,MouseButton.MIDDLE,false,true));
            canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED,120,110,MouseButton.MIDDLE,false,false));
            assertTrue(viewport.getHvalue()>0 && viewport.getVvalue()>0);
            viewport.setHvalue(0); viewport.setVvalue(0);
            dialog.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                    javafx.scene.input.KeyCode.DIGIT1,false,false,false,false));
            assertEquals(8, sizes.getValue());
            canvas.getOnMouseClicked().handle(mouse(MouseEvent.MOUSE_CLICKED,30,30,MouseButton.PRIMARY,false,false));
            assertFalse(((Label)dialog.lookup("#import-status")).getText().startsWith("97"));
            viewport.setVvalue(1);
            canvas.getOnMouseClicked().handle(mouse(MouseEvent.MOUSE_CLICKED,100,200,MouseButton.PRIMARY,false,false));
            assertTrue(((Label)dialog.lookup("#import-status")).getText().startsWith("97"));
            canvas.getOnMouseClicked().handle(mouse(MouseEvent.MOUSE_CLICKED,102,202,MouseButton.PRIMARY,false,false));
            assertFalse(((Label)dialog.lookup("#import-status")).getText().startsWith("98"));
            var zoomLabel = ((Label)dialog.lookup("#import-zoom")).getText();
            int zoom = Integer.parseInt(zoomLabel.replace("×", ""));
            return new javafx.geometry.Point2D((int)((canvas.getLayoutX()+100)/zoom)-4,
                    (int)((canvas.getLayoutY()+200)/zoom)-4);
        });
        long start = System.nanoTime();
        fx(() -> { confirmDialog(dialog); return null; });
        await(() -> fx(() -> tabs.getScene().lookup("#studio-footer") instanceof Label label
                && label.getText().startsWith(sheet) && label.getText().contains("97") && tabs.lookup("#assets-edit-import") instanceof Button edit && !edit.isDisabled()));
        System.out.printf(Locale.ROOT, "Edit linked sheet_16 from confirmation: %.1f ms%n", (System.nanoTime() - start) / 1e6);

        var saved = mapper.readTree(record.toFile());
        assertEquals("free", saved.at("/recipe/mode").asText());
        var crops = saved.path("crops");
        assertEquals(ids.size() + 1, crops.size());
        var placed = crops.get(crops.size()-1);
        assertEquals((int)expectedPosition.getX(), placed.path("column").asInt());
        assertEquals((int)expectedPosition.getY(), placed.path("row").asInt());
        assertEquals(8, placed.path("width").asInt());
        assertEquals(8, placed.path("height").asInt());
        for (var crop : crops) ids.remove(crop.path("id").asText());
        assertTrue(ids.isEmpty());
        assertArrayEquals(manifest, Files.readAllBytes(bank.resolve("asset.json")));
        assertFalse(Files.exists(root.resolve(".studio/asset-batches")));
    }

    private static void selectTab(TabPane tabs, Class<? extends Tab> type) throws Exception {
        fx(() -> {
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(type::isInstance).findFirst().orElseThrow());
            return null;
        });
    }

    private static boolean choicesReady(TabPane tabs) throws Exception {
        return fx(() -> tabs.lookup("#assets-create-bank") instanceof Button button && !button.isDisabled()
                && tabs.lookup("#assets-grid") instanceof Canvas grid && grid.getWidth() > 0);
    }

    private void saveSheet(TabPane tabs, String description, String newName, String... toggles) throws Exception {
        var clicked = new java.util.concurrent.atomic.AtomicLong();
        fx(() -> {
            Platform.runLater(() -> {
                var dialog = openDialog("banks-details-dialog");
                ((TextArea)dialog.lookup("#banks-details-description")).setText(description);
                if (newName != null) ((TextField)dialog.lookup("#banks-details-name")).setText(newName);
                for (String toggle : toggles) ((ToggleButton)dialog.lookup("#banks-details-" + toggle)).fire();
                clicked.set(System.nanoTime());
                confirmDialog(dialog);
            });
            ((Button)tabs.lookup("#banks-edit-details")).fire();
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!fx(() -> tabs.lookup("#banks-description") instanceof Label label
                && description.equals(label.getText()) && !tabs.lookup("#banks-edit-details").isDisabled())) {
            assertTrue(System.nanoTime() < deadline, "Bank sheet save timed out");
            Thread.sleep(20);
        }
        System.out.printf(Locale.ROOT, "%s from confirmation: %.1f ms%n", description, (System.nanoTime() - clicked.get()) / 1e6);
    }

    private static void saveAtlas(TabPane tabs) throws Exception {
        fx(() -> {
            var save = (Button) tabs.lookup("#banks-save-atlas");
            assertFalse(save.isDisabled());
            save.fire();
            return null;
        });
        await(() -> fx(() -> !tabs.lookup("#banks-tree").isDisabled() && tabs.lookup("#banks-save-atlas").isDisabled()));
    }

    private static BanksTab openTerrain(TabPane tabs) throws Exception {
        selectTab(tabs, BanksTab.class);
        String address = "glyph.lab.terrain.terrain_sprites";
        fx(() -> { ((TextField)tabs.lookup("#banks-search")).setText(address); return null; });
        await(() -> fx(() -> tabs.lookup("#banks-tree") instanceof TreeView<?> tree && tree.getRoot() != null
                && findTreeItem(tree.getRoot(), address) != null));
        selectBank(tabs, address);
        await(() -> fx(() -> tabs.lookup("#banks-address") instanceof Label label && address.equals(label.getText())
                && tabs.lookup("#banks-atlas") instanceof Canvas && !tabs.lookup("#banks-tree").isDisabled()));
        return fx(() -> (BanksTab) tabs.getSelectionModel().getSelectedItem());
    }

    private static void clickPixel(TabPane tabs, Canvas canvas, p.studio.api.assets.GlyphBanks.Point point, int offset) throws Exception {
        fx(() -> {var scroll=(ScrollPane)tabs.lookup("#banks-atlas-scroll");var surface=(javafx.scene.layout.Region)canvas.getParent();double zoom=((Slider)tabs.lookup("#banks-zoom-slider")).getValue();double x=(point.x()+offset)*zoom,y=(point.y()+offset)*zoom;double width=Math.max(0,surface.getWidth()-scroll.getViewportBounds().getWidth()),height=Math.max(0,surface.getHeight()-scroll.getViewportBounds().getHeight());if(width>0)scroll.setHvalue(Math.max(0,Math.min(1,(x-scroll.getViewportBounds().getWidth()/2)/width)));if(height>0)scroll.setVvalue(Math.max(0,Math.min(1,(y-scroll.getViewportBounds().getHeight()/2)/height)));return null;});
        fx(() -> {double zoom=((Slider)tabs.lookup("#banks-zoom-slider")).getValue();double x=(point.x()+offset)*zoom-canvas.getLayoutX(),y=(point.y()+offset)*zoom-canvas.getLayoutY();canvas.getOnMousePressed().handle(mouse(javafx.scene.input.MouseEvent.MOUSE_PRESSED,x,y,javafx.scene.input.MouseButton.PRIMARY,true,false));canvas.getOnMouseReleased().handle(mouse(javafx.scene.input.MouseEvent.MOUSE_RELEASED,x,y,javafx.scene.input.MouseButton.PRIMARY,false,false));return null;});
    }

    private Map<String,p.studio.api.assets.GlyphBanks.Point> exerciseAtlasCopy(TabPane tabs, Path bank) throws Exception {
        var tab = openTerrain(tabs);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var atlas = fx(() -> (Canvas)tabs.lookup("#banks-atlas"));
        double cell = 8;
        var manifest = bank.resolve("asset.json");
        var before = mapper.readTree(manifest.toFile());
        var material = bank.resolve("glyph-material.json");
        var groups = mapper.readTree(material.toFile());
        click(atlas, cell / 2, cell / 2);
        drag(atlas, cell / 2, cell / 2, 1.5 * cell, cell / 2);
        var moved = fx(() -> draftPixelPositions(tab));
        measure("Save tile movement", 0, 0, () -> saveAtlas(tabs));
        assertEquals(before, mapper.readTree(manifest.toFile()));
        assertEquals(mapper.valueToTree(moved), mapper.readTree(bank.resolve(StudioGlyphLayout.FILE).toFile()).get("positions"));

        selectTab(tabs, AssetsTab.class);
        fx(() -> { tab.invalidate(); return null; });
        measure("Open moved tiles from disk cache", 8, 768, () -> {
            var reloaded = openTerrain(tabs);
            assertEquals(moved, fx(() -> draftPixelPositions(reloaded)));
        });

        var empty = java.util.stream.IntStream.range(0, 66*33).mapToObj(i -> new p.studio.api.assets.GlyphBanks.Point((i%66)*8,(i/66)*8)).filter(point -> !moved.containsValue(point)).findFirst().orElseThrow();
        click(atlas, 1.5 * cell, cell / 2);
        fx(() -> { ((Button)tabs.lookup("#atlas-copy")).fire(); return null; });
        clickPixel(tabs, atlas, empty, 0);
        fx(() -> { ((Button)tabs.lookup("#atlas-paste")).fire(); return null; });
        var pasted = fx(() -> draftPixelPositions(tab));
        assertEquals(769, pasted.size());
        assertTrue(pasted.entrySet().containsAll(moved.entrySet()));
        measure("Save copy in empty slot", 0, 1, bank.toRealPath(), () -> saveAtlas(tabs));
        var after = mapper.readTree(manifest.toFile());
        assertEquals(769, after.path("artifacts").size());
        for (int i = 0; i < 768; i++) {
            assertEquals(before.path("glyph_slots").get(i), after.path("glyph_slots").get(i));
            assertEquals(before.path("artifacts").get(i), after.path("artifacts").get(i));
        }
        var copy = after.path("artifacts").get(768);
        String id = copy.path("artifact_id").asText();
        assertEquals(768, copy.path("index").asInt());
        assertEquals(id, after.path("glyph_slots").get(768).asText());
        assertEquals(empty, pasted.get(id));
        assertEquals(-1L, Files.mismatch(bank.resolve(before.path("artifacts").get(0).path("file").asText()),
                bank.resolve(copy.path("file").asText())));
        assertEquals(before.path("palette_slots"), after.path("palette_slots"));
        assertEquals(before.path("output"), after.path("output"));

        var savedGroups = mapper.readTree(material.toFile());
        assertEquals(groups.path("palettes"), savedGroups.path("palettes"));
        var newBindings = (com.fasterxml.jackson.databind.node.ArrayNode)savedGroups.at("/schemas/0/artifact_bindings");
        assertEquals(id, newBindings.remove(newBindings.size() - 1).path("artifact_id").asText());
        assertEquals(groups, savedGroups);
        return pasted;
    }

    private void editIncludedVariant(TabPane tabs, String id) throws Exception {
        var clicked = new java.util.concurrent.atomic.AtomicLong();
        fx(() -> {
            Platform.runLater(() -> {
                var dialog = openDialog("palette-variant-edit-dialog");
                ((TextField)dialog.lookup("#palette-variant-name")).setText("Dusk");
                ((ColorPicker)dialog.lookup("#palette-variant-colors .color-picker")).setValue(javafx.scene.paint.Color.CORAL);
                clicked.set(System.nanoTime());
                confirmDialog(dialog);
            });
            ((Button)paletteCard(tabs, id).lookup("#palette-edit")).fire();
            return null;
        });
        System.out.printf(Locale.ROOT, "Variant OK returned: %.1f ms%n", (System.nanoTime() - clicked.get()) / 1e6);
        long deadline = clicked.get() + TimeUnit.SECONDS.toNanos(120);
        while (fx(() -> tabs.lookup("#palette-pending").isVisible())) {
            assertTrue(System.nanoTime() < deadline, "Variant save timed out");
            Thread.sleep(5);
        }
        System.out.printf(Locale.ROOT, "Variant synchronized after OK: %.1f ms%n", (System.nanoTime() - clicked.get()) / 1e6);
    }

    private void deleteVariant(TabPane tabs, String id) throws Exception {
        var confirmed = new java.util.concurrent.atomic.AtomicLong();
        fx(() -> {
            Platform.runLater(() -> {
                var dialog = openDialog("palette-variant-delete-confirm");
                confirmed.set(System.nanoTime());
                confirmDialog(dialog);
            });
            ((Button)paletteCard(tabs, id).lookup("#palette-variant-remove")).fire();
            return null;
        });
        long deadline = confirmed.get() + TimeUnit.SECONDS.toNanos(120);
        while (fx(() -> tabs.lookup("#palette-pending").isVisible())) {
            assertTrue(System.nanoTime() < deadline, "Variant deletion timed out");
            Thread.sleep(5);
        }
        System.out.printf(Locale.ROOT, "Variant deletion synchronized after confirmation: %.1f ms%n",
                (System.nanoTime() - confirmed.get()) / 1e6);
    }

    private void createGroup(TabPane tabs, Canvas atlas, Path bank) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var material = bank.resolve("glyph-material.json");
        var before = mapper.readTree(material.toFile());
        var manifest = bank.resolve("asset.json");
        var oldManifest = mapper.readTree(manifest.toFile());
        String name = "scale-selection";
        fx(() -> {
            ((Button)tabs.lookup("#palette-group-add")).fire();
            ((TextField)tabs.lookup("#palette-group-name")).setText(name);
            return null;
        });
        double cell = 8;
        click(atlas, cell / 2, cell / 2);
        long start = System.nanoTime();
        fx(() -> {
            var ok = (Button)tabs.lookup("#palette-group-ok");
            assertFalse(ok.isDisabled());
            ok.fire();
            assertNotNull(paletteCard(tabs, "original:" + name));
            return null;
        });
        System.out.printf(Locale.ROOT, "New group visible: %.1f ms%n", (System.nanoTime()-start)/1e6);
        long deadline = start + TimeUnit.SECONDS.toNanos(90);
        while (fx(() -> tabs.lookup("#palette-pending").isVisible())) {
            assertTrue(System.nanoTime() < deadline, "Group save timed out");
            Thread.sleep(10);
        }
        System.out.printf(Locale.ROOT, "New group synchronized: %.1f ms%n", (System.nanoTime()-start)/1e6);
        var saved = mapper.readTree(material.toFile());
        assertEquals(before.path("schemas").size()+1, saved.path("schemas").size());
        var group = saved.path("schemas").get(before.path("schemas").size());
        assertEquals(name, group.path("schema_id").asText());
        assertEquals(1, group.path("artifact_bindings").size());
        assertEquals(before.path("palettes"), saved.path("palettes"));
        var updated = mapper.readTree(manifest.toFile());
        assertEquals(oldManifest.path("glyph_slots"), updated.path("glyph_slots"));
        var oldSlots = oldManifest.path("palette_slots");
        var newSlots = updated.path("palette_slots");
        for (int i = 0; i < oldSlots.size(); i++)
            if (!oldSlots.get(i).isNull()) assertEquals(oldSlots.get(i), newSlots.get(i));
        assertTrue(java.util.stream.StreamSupport.stream(newSlots.spliterator(), false).anyMatch(slot -> ("original:" + name).equals(slot.asText())));

    }

    private void exerciseSignals(TabPane tabs, Path root) throws Exception {
        selectTab(tabs, AssetsTab.class);
        var sources = fx(() -> (ListView<?>)tabs.lookup("#assets-sources"));
        fx(() -> {
            int row = sources.getItems().stream().map(Object::toString).toList().indexOf("sources/interface/sheet_02.png");
            assertTrue(row >= 0);
            sources.getSelectionModel().select(row);
            return null;
        });
        await(() -> fx(() -> tabs.lookup("#assets-grid") instanceof Canvas));
        var grid = fx(() -> (Canvas)tabs.lookup("#assets-grid"));
        fx(() -> { ((Button)tabs.lookup("#assets-select-none")).fire(); return null; });
        double scale = fx(grid::getWidth) / 256;
        drag(grid, scale, 225 * scale, 63 * scale, 239 * scale);
        var manifest = root.resolve("assets/signals/asset.json");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var original = mapper.readTree(manifest.toFile()).path("artifacts");
        await(() -> fx(() -> !tabs.lookup("#assets-destinations").isDisabled()));
        long start = System.nanoTime();
        fx(() -> {
            var picker = (MenuButton)tabs.lookup("#assets-destinations");
            picker.getItems().stream().filter(item -> item.getText().equals("assets.glyph.signals") || item.getText().startsWith("assets.glyph.signals · "))
                    .findFirst().orElseThrow().fire();
            assertFalse(sources.isDisabled());
            assertTrue(tabs.lookup("#assets-operation-progress").isVisible());
            return null;
        });
        await(() -> fx(() -> !tabs.lookup("#assets-destinations").isDisabled() && tabs.lookup("#assets-uses")
                .lookupAll(".list-cell").stream().anyMatch(node -> node instanceof ListCell<?> row && "assets.glyph.signals".equals(row.getText()))));
        System.out.printf(Locale.ROOT, "Append four crops to signals: %.1f ms%n", (System.nanoTime()-start)/1e6);
        assertEquals(original.size()+4, mapper.readTree(manifest.toFile()).path("artifacts").size());
        fx(() -> {
            var row = (ListCell<?>)tabs.lookup("#assets-uses").lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> cell && "assets.glyph.signals".equals(cell.getText())).findFirst().orElseThrow();
            row.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 2, 2, 2, 2, MouseButton.PRIMARY, 2,
                    false,false,false,false,false,false,false,false,false,true,null));
            return null;
        });
        await(() -> fx(() -> tabs.getSelectionModel().getSelectedItem() instanceof BanksTab &&
                tabs.lookup("#banks-address") instanceof Label label && "glyph.signals".equals(label.getText())));
        var atlas = fx(() -> (Canvas)tabs.lookup("#banks-atlas"));
        var positions = fx(() -> draftPixelPositions((BanksTab)tabs.getSelectionModel().getSelectedItem()));
        var artifacts = mapper.readTree(manifest.toFile()).path("artifacts");
        for (int i = original.size(); i < artifacts.size(); i++) {
            var point = positions.get(artifacts.get(i).path("artifact_id").asText());
            clickPixel(tabs, atlas, point, 4);
            fx(() -> { ((Button)tabs.lookup("#atlas-delete")).fire(); return null; });
        }
        start = System.nanoTime();
        saveAtlas(tabs);
        System.out.printf(Locale.ROOT, "Save removal of four crops from signals: %.1f ms%n", (System.nanoTime()-start)/1e6);
        assertEquals(original, mapper.readTree(manifest.toFile()).path("artifacts"));
    }

    private void prepareInterfaceCrops(Path root) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var links = mapper.readTree(root.resolve("assets/lab/interface/atlas_02/library-glyphs.studio.json").toFile());
        var record = root.resolve("assets/.library").resolve(links.get(0).path("sourceId").asText()+".json");
        var source = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(record.toFile());
        var crops = source.withArray("crops");
        while (crops.size() > 48) crops.remove(crops.size()-1);
        for (int i=0; i<4; i++) crops.addObject().put("id", java.util.UUID.randomUUID().toString())
                .put("column", 16*i).put("row",224).put("width",16).put("height",16);
        ((com.fasterxml.jackson.databind.node.ObjectNode)source.get("recipe")).put("mode","free");
        mapper.writeValue(record.toFile(), source);
    }

    @Test void exerciseLargeProjectInStudio() throws Exception {
        var root = temp.resolve("pong-large-assets");
        var seed = temp.resolve("pong-seed");
        PongAssetFixture.withGlyphs(seed, true);
        var generator = new ProcessBuilder("python3", System.getProperty("studio.test.scaleGenerator"),
                "--seed", seed.toString(), "--output", root.toString()).inheritIO().start();
        assertEquals(0, generator.waitFor());
        prepareInterfaceCrops(root);
        var previousHome = System.setProperty("user.home", Files.createDirectory(temp.resolve("home")).toString());
        start();
        try (var app = new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                .web(WebApplicationType.NONE).headless(false).run()) {
            var factory = app.getBean(StudioUiFactory.class);
            factory.prepareInteractive();
            Map<String,p.studio.api.assets.GlyphBanks.Point> savedLayout;
            var stage = fx(Stage::new);
            var window = fx(() -> factory.createInteractive(stage));
            try {
                fx(() -> { window.showLauncher(); window.openProject(root); return null; });
                await(() -> fx(() -> window.projectSession() != null && stage.getScene().lookup("#project-tabs") != null));
                var tabs = fx(() -> (TabPane) stage.getScene().lookup("#project-tabs"));
                String dense = "glyph.lab.terrain.atlas_00";
                // The scroll range excludes the arena and scene manifests from the initial layout.
                measure("Banks first page", 0, 0, null, 63, () -> {
                    selectTab(tabs, BanksTab.class);
                    await(() -> fx(() -> tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                            && tree.getRoot() != null && tree.getRoot().getChildren().size() == 61));
                    assertTrue(fx(() -> tabs.lookup("#banks-workarea") == null));
                });
                var bankTree = fx(() -> (TreeView<?>)tabs.lookup("#banks-tree"));
                double initialBankThumb = fx(() -> thumbHeight(bankTree));
                var search = fx(() -> (TextField)tabs.lookup("#banks-search"));
                measure("Search unvisited bank", 0, 0, null, 1, () -> {
                    fx(() -> { search.setText("assets." + dense); return null; });
                    await(() -> fx(() -> bankTree.getRoot().getChildren().size() == 1 && findTreeItem(bankTree.getRoot(), dense) != null
                            && !tabs.lookup("#banks-list-loading").isVisible()));
                });
                measure("Clear bank search", 0, 0, null, 0, () -> {
                    fx(() -> { search.clear(); return null; });
                    await(() -> fx(() -> bankTree.getRoot().getChildren().size() == 61 && !tabs.lookup("#banks-list-loading").isVisible()));
                });
                measure("Scroll to second bank page", 0, 0, null, 28, () -> {
                    assertEquals(initialBankThumb, fx(() -> thumbHeight(bankTree)), 1.0);
                    fx(() -> { var bar = verticalBar(bankTree); bar.setValue(bar.getMax()); return null; });
                    await(() -> fx(() -> bankTree.lookupAll(".bank-tree-name").stream()
                            .anyMatch(node -> node instanceof Label label && "glyph.signals".equals(label.getText()))));
                    assertEquals(initialBankThumb, fx(() -> thumbHeight(bankTree)), 1.0);
                    assertEquals(61L, fx(() -> bankTree.getRoot().getChildren().stream().map(item -> item.getValue().toString()).distinct().count()));
                    assertTrue(fx(() -> bankTree.getSelectionModel().isEmpty() && tabs.lookup("#banks-workarea") == null));
                });
                var openingReads = measure("Assets first page", 32, 0, () -> {
                    selectTab(tabs, AssetsTab.class);
                    await(() -> fx(() -> tabs.lookup("#assets-sources") instanceof ListView<?> list
                            && list.getItems().size() == 61 && !list.isDisabled() && !tabs.lookup("#assets-list-loading").isVisible()));
                    assertTrue(fx(() -> tabs.lookup("#assets-grid") == null && tabs.lookup("#assets-image-workarea") == null));
                });
                openingReads.forEach((path, bytes) -> assertTrue(bytes <= 16384, () -> "Read past the header of " + path));
                var sources = fx(() -> (ListView<?>)tabs.lookup("#assets-sources"));
                measure("Scroll to second page", 29, 0, () -> {
                    double before = fx(() -> {
                        assertAssetNameFits(sources, 0);
                        assertAlternatingRows(sources);
                        return thumbHeight(sources);
                    });
                    fx(() -> { var bar = verticalBar(sources); bar.setValue(bar.getMax()); return null; });
                    await(() -> fx(() -> sources.lookupAll(".list-cell").stream().anyMatch(node -> node instanceof ListCell<?> cell
                            && cell.getIndex() == 60 && cell.getText() != null)));
                    assertEquals(before, fx(() -> {
                        assertAssetNameFits(sources, 60);
                        return thumbHeight(sources);
                    }), 1.0);
                });
                assertEquals(61, fx(() -> sources.getItems().stream().map(Object::toString).distinct().count()));
                measure("Select source", 1, 0, () -> {
                    fx(() -> {
                        sources.getSelectionModel().select(32);
                        assertNotNull(tabs.lookup("#assets-workspace-loading"));
                        assertFalse(sources.isDisabled());
                        return null;
                    });
                    await(() -> choicesReady(tabs));
                });
                measure("Select crop", 0, 0, () -> {
                    var grid = fx(() -> (Canvas)tabs.lookup("#assets-grid"));
                    click(grid, 5, 5);
                    await(() -> choicesReady(tabs));
                });
                measure("Rapid source selection", 2, 0, () -> {
                    String lastPath = fx(() -> {
                        var selection = sources.getSelectionModel();
                        int start = selection.getSelectedIndex();
                        for (int step = 1; step <= 3; step++) {
                            assertFalse(sources.isDisabled());
                            selection.select((start + step) % sources.getItems().size());
                        }
                        return selection.getSelectedItem().toString();
                    });
                    await(() -> choicesReady(tabs));
                    assertTrue(fx(() -> ((Label)tabs.getScene().lookup("#studio-footer")).getText().startsWith(lastPath + " · ")));
                });
                editLinkedSheet(tabs, sources, root);
                selectTab(tabs, BanksTab.class);
                var atlasSourceReads = measure("Open 768-tile atlas", 8, 768, () -> {
                    selectBank(tabs, dense);
                    await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
                });
                // In these eight generated sheets the bitmap occupies over half of each record.
                for (var read : atlasSourceReads.entrySet()) {
                    assertTrue(read.getValue() < Files.size(Path.of(read.getKey())) / 2,
                            () -> "Atlas labels read into the source bitmap: " + read.getKey());
                }
                var cacheDir = root.resolve(".cache/glyph-atlases/v1");
                await(() -> {
                    if (!Files.isDirectory(cacheDir)) return false;
                    try (var files = Files.list(cacheDir)) {
                        return files.anyMatch(file -> file.toString().endsWith(".atlas"));
                    }
                });
                var bankTab = fx(() -> (BanksTab)tabs.getSelectionModel().getSelectedItem());
                selectTab(tabs, AssetsTab.class);
                fx(() -> { bankTab.invalidate(); return null; });
                selectTab(tabs, BanksTab.class);
                await(() -> fx(() -> tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                        && !tree.isDisabled() && findTreeItem(tree.getRoot(), dense) != null));
                measure("Open 768-tile atlas from disk cache", 8, 768, () -> {
                    selectBank(tabs, dense);
                    await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
                });
                var atlas = fx(() -> (Canvas)tabs.lookup("#banks-atlas"));
                Path terrainBank = root.resolve("assets/lab/terrain/atlas_00");
                var variantJson = new com.fasterxml.jackson.databind.ObjectMapper();
                var materialFile = terrainBank.resolve("glyph-material.json").toFile();
                var id = variantJson.readTree(materialFile).at("/palettes/0/palette_id").textValue();
                measure("Save included variant in 768-tile atlas", 0, 0, () -> editIncludedVariant(tabs, id));
                var materialAfter = variantJson.readTree(materialFile);
                var variant = java.util.stream.StreamSupport.stream(materialAfter.path("palettes").spliterator(), false)
                        .filter(row -> id.equals(row.path("palette_id").textValue())).findFirst().orElseThrow();
                assertEquals("Dusk", variant.path("name").textValue());
                assertEquals("#FF7F50FF", variant.at("/colors/0").asText());
                var manifestAfter = variantJson.readTree(terrainBank.resolve("asset.json").toFile());
                var published = java.util.stream.StreamSupport.stream(manifestAfter.at("/output/pipeline/palettes").spliterator(), false)
                        .filter(row -> id.equals(row.path("palette_id").textValue())).findFirst().orElseThrow();
                assertEquals(0xFF7F50FF, published.at("/palette/rgba8888/0").intValue());
                measure("Delete included variant in 768-tile atlas", 0, 0, () -> deleteVariant(tabs, id));
                var afterDelete = variantJson.readTree(terrainBank.resolve("asset.json").toFile());
                int retired = published.path("index").intValue();
                assertTrue(afterDelete.path("palette_slots").get(retired).isNull());
                assertEquals(manifestAfter.path("artifacts"), afterDelete.path("artifacts"));
                assertFalse(java.util.stream.StreamSupport.stream(afterDelete.at("/output/pipeline/palettes").spliterator(), false)
                        .anyMatch(row -> id.equals(row.path("palette_id").textValue())));
                assertFalse(java.util.stream.StreamSupport.stream(variantJson.readTree(materialFile).path("palettes").spliterator(), false)
                        .anyMatch(row -> id.equals(row.path("palette_id").textValue())));
                measure("Create group in 768-tile atlas", 0, 768, terrainBank.toRealPath(),
                        () -> createGroup(tabs, atlas, terrainBank));
                double cell = 8;
                measure("Move and cancel", 0, 0, () -> {
                    click(atlas, cell/2, cell/2);
                    drag(atlas, cell/2, cell/2, 1.5*cell, cell/2);
                    fx(() -> {
                        var cancel = (Button)tabs.lookup("#banks-cancel-atlas");
                        assertFalse(cancel.isDisabled());
                        cancel.fire();
                        assertTrue(tabs.lookup("#banks-save-atlas").isDisabled());
                        return null;
                    });
                });
                selectTab(tabs, AssetsTab.class);
                selectTab(tabs, BanksTab.class);
                measure("Reopen atlas", 0, 0, () -> {
                    selectBank(tabs, dense);
                    await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
                });
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                var manifest = root.resolve("assets/lab/terrain/atlas_00/asset.json");
                var original = mapper.readTree(manifest.toFile());
                measure("Save description", 0, 0, () -> saveSheet(tabs, "Scale description", null));
                measure("Save preload and description", 0, 0, () -> saveSheet(tabs, "Scale preload", null, "preload-on"));
                var updated = mapper.readTree(manifest.toFile());
                assertTrue(updated.at("/preload/enabled").booleanValue());
                for (String field : java.util.List.of("artifacts", "glyph_slots", "palette_slots", "output"))
                    assertEquals(original.get(field), updated.get(field), field);
                measure("Rename 768-tile atlas", 0, 0, () -> {
                    saveSheet(tabs, "Renamed atlas", "terrain_tiles");
                    var address = "glyph.lab.terrain.terrain_tiles";
                    await(() -> fx(() -> tabs.lookup("#banks-tree") instanceof TreeView<?> tree && !tree.isDisabled()
                            && findTreeItem(tree.getRoot(), address) != null && findTreeItem(tree.getRoot(), dense) == null
                            && address.equals(((Label)tabs.lookup("#banks-address")).getText())));
                });
                assertFalse(Files.exists(manifest));
                assertEquals(updated, mapper.readTree(root.resolve("assets/lab/terrain/terrain_tiles/asset.json").toFile()));
                var subtypeDisabled = new java.util.concurrent.atomic.AtomicBoolean();
                fx(() -> { Platform.runLater(() -> { var dialog=openDialog("banks-details-dialog");subtypeDisabled.set(dialog.lookup("#banks-details-subtype-sprites").isDisabled());((Button)dialog.lookupButton(ButtonType.CANCEL)).fire(); });((Button)tabs.lookup("#banks-edit-details")).fire();return null; });
                assertTrue(subtypeDisabled.get(), "A selected specialization cannot be changed");
                measure("Rename a second time without changing subtype", 0, 0,
                        () -> saveSheet(tabs, "Mixed terrain", "terrain_sprites"));
                var terrain = root.resolve("assets/lab/terrain/terrain_sprites");
                assertEquals(updated, mapper.readTree(terrain.resolve("asset.json").toFile()));
                assertEquals("tileset", mapper.readTree(terrain.resolve("studio.asset.json").toFile()).path("glyph_bank_specialization").asText());
                selectBank(tabs, "glyph.lab.actors.atlas_00");
                await(() -> fx(() -> tabs.lookup("#banks-address") instanceof Label label
                        && label.getText().equals("glyph.lab.actors.atlas_00") && !tabs.lookup("#banks-edit-details").isDisabled()));
                var actors = root.resolve("assets/lab/actors/atlas_00");
                Files.writeString(actors.resolve("unused.png"), "Outside the bank selection");
                var canonicalActors = actors.toRealPath();
                var actorsManifest = mapper.readTree(actors.resolve("asset.json").toFile());
                var material = Files.readAllBytes(actors.resolve("glyph-material.json"));
                measure("Rename, preload and include 48-tile bank", 0, 48, canonicalActors,
                        () -> saveSheet(tabs, "Mixed actors", "actors_test", "preload-on", "build-included"));
                var movedActors = actors.resolveSibling("actors_test");
                assertFalse(Files.exists(actors));
                var movedManifest = mapper.readTree(movedActors.resolve("asset.json").toFile());
                for (String key : java.util.List.of("asset_uuid", "glyph_slots", "palette_slots", "artifacts", "output"))
                    assertEquals(actorsManifest.get(key), movedManifest.get(key), key);
                assertTrue(movedManifest.at("/preload/enabled").booleanValue());
                assertArrayEquals(material, Files.readAllBytes(movedActors.resolve("glyph-material.json")));
                assertEquals("actors_test", mapper.readTree(movedActors.resolve("asset-details.studio.json").toFile()).path("name").asText());
                var registry = mapper.readTree(root.resolve("assets/.prometeu/index.json").toFile()).path("assets");
                var entry = java.util.stream.StreamSupport.stream(registry.spliterator(), false).filter(row -> row.path("asset_uuid").equals(actorsManifest.get("asset_uuid"))).findFirst().orElseThrow();
                assertEquals("lab/actors/actors_test", entry.path("root").asText());
                assertTrue(entry.path("included_in_build").booleanValue());
                selectBank(tabs, "glyph.lab.actors.atlas_01");
                await(() -> fx(() -> tabs.lookup("#banks-address") instanceof Label label
                        && label.getText().equals("glyph.lab.actors.atlas_01") && !tabs.lookup("#banks-edit-details").isDisabled()));
                measure("Save included bank", 0, 96, () -> saveSheet(tabs, "Included preload", null, "preload-on"));
                assertTrue(mapper.readTree(root.resolve("assets/lab/actors/atlas_01/asset.json").toFile())
                        .at("/preload/enabled").booleanValue());
                savedLayout = exerciseAtlasCopy(tabs, terrain);
                assertFalse(Files.exists(root.resolve(".studio/asset-batches")), "A metadata save staged the project");

                exerciseSignals(tabs, root);
                assertFalse(Files.exists(root.resolve(".studio/asset-batches")), "Editing signals staged the whole project");
            } finally { fx(window::closeAsync).toCompletableFuture().get(30, TimeUnit.SECONDS); }
            var reopenedStage = fx(Stage::new);
            var reopened = fx(() -> factory.createInteractive(reopenedStage));
            try {
                fx(() -> { reopened.showLauncher(); reopened.openProject(root); return null; });
                await(() -> fx(() -> reopened.projectSession() != null && reopenedStage.getScene().lookup("#project-tabs") != null));
                var tabs = fx(() -> (TabPane)reopenedStage.getScene().lookup("#project-tabs"));
                var bank = openTerrain(tabs);
                assertEquals(savedLayout, fx(() -> draftPixelPositions(bank)));
            } finally { fx(reopened::closeAsync).toCompletableFuture().get(30, TimeUnit.SECONDS); }

            var terrain = root.resolve("assets/lab/terrain/terrain_sprites");
            var changed = new com.fasterxml.jackson.databind.ObjectMapper().readTree(terrain.resolve("asset.json").toFile())
                    .path("artifacts").get(0);
            var tile = terrain.resolve(changed.path("file").asText());
            var external = new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) external.setRGB(x, y, 0xffff00ff);
            assertTrue(javax.imageio.ImageIO.write(external, "png", tile.toFile()));
            var point = savedLayout.get(changed.path("artifact_id").asText());
            var changedStage = fx(Stage::new);
            var changedWindow = fx(() -> factory.createInteractive(changedStage));
            try {
                fx(() -> { changedWindow.showLauncher(); changedWindow.openProject(root); return null; });
                await(() -> fx(() -> changedWindow.projectSession() != null && changedStage.getScene().lookup("#project-tabs") != null));
                var tabs = fx(() -> (TabPane)changedStage.getScene().lookup("#project-tabs"));
                openTerrain(tabs);
                var canvas = fx(() -> (Canvas)tabs.lookup("#banks-atlas"));
                clickPixel(tabs, canvas, point, 4);
                click(canvas, canvas.getWidth()-2, canvas.getHeight()-2);
                int displayed = fx(() -> canvas.snapshot(null, null).getPixelReader().getArgb(
                        (int)(point.x()+4-canvas.getLayoutX()), (int)(point.y()+4-canvas.getLayoutY())));
                assertEquals(0xffff00ff, displayed);
            } finally { fx(changedWindow::closeAsync).toCompletableFuture().get(30, TimeUnit.SECONDS); }
        } finally {
            Platform.exit();
            System.setProperty("user.home", previousHome);
        }
    }
}
