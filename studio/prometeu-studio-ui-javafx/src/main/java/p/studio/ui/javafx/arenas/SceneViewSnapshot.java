package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.UUID;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.api.project.ScenePlayCompositions;
import p.studio.api.project.SceneTilemap;
import p.studio.api.session.ProjectSession;
import p.studio.core.project.SceneTilemapPacking;

/** Resolves authored scenes into immutable pixel data off the JavaFX thread. */
record SceneViewSnapshot(
        List<Scene> scenes,
        List<SceneViewGeometry.Sprite> sprites,
        List<AuthoringIssue> errors,
        Map<String, Throwable> failures,
        List<SceneViewGeometry.MapTile> tilemaps) {
    record Scene(EditorScene document, EditorScene.Composition composition) {}

    private record BankData(GlyphBanks.Bank bank, Map<List<String>, GlyphBanks.Tile> tiles) {}

    private static final String RENDERER = "SpriteRenderer";
    private static final PropertyKey TILE = new PropertyKey(RENDERER, "tile");
    private static final PropertyKey PALETTE = new PropertyKey(RENDERER, "palette");
    private static final PropertyKey PIVOT = new PropertyKey(RENDERER, "pivot");
    private static final PropertyKey LAYER = new PropertyKey(RENDERER, "layer");
    private static final PropertyKey PRIORITY = new PropertyKey(RENDERER, "priority");

    SceneViewSnapshot(
            List<Scene> scenes,
            List<SceneViewGeometry.Sprite> sprites,
            List<AuthoringIssue> errors) {
        this(scenes, sprites, errors, Map.of(), List.of());
    }

    SceneViewSnapshot {
        scenes = List.copyOf(scenes);
        sprites = List.copyOf(sprites);
        errors = List.copyOf(errors);
        failures = Map.copyOf(failures);
        tilemaps = List.copyOf(tilemaps);
    }

    static SceneViewSnapshot load(ProjectSession project) {
        var catalog = project.listScenes();
        var composition =
                project.configuredScenePlay()
                        .orElseGet(() -> ScenePlayCompositions.fromCatalog(catalog));
        var docs = new HashMap<String, EditorScene>();
        catalog.forEach(scene -> docs.put(scene.name(), scene));
        var scenes = new ArrayList<Scene>();
        var sprites = new ArrayList<SceneViewGeometry.Sprite>();
        var errors = new ArrayList<AuthoringIssue>();
        var tiles = new ArrayList<SceneViewGeometry.MapTile>();
        var failures = new HashMap<String, Throwable>();
        var glyphs = project.glyphBanks().orElse(null);
        var banks = new HashMap<UUID, BankData>();
        var occupiedLayers = new HashMap<Integer, List<Entry<String, SceneTilemap>>>();
        for (var entry : composition.scenes()) {
            if (!entry.loaded()) continue;
            var document = docs.get(entry.name());
            if (document == null) {
                errors.add(
                        new AuthoringIssue(
                                entry.name(), null, null, "sceneMissing", null, null, null, ""));
                continue;
            }
            int spriteStart = sprites.size();
            int tileStart = tiles.size();
            EditorScene.Composition scene;
            try {
                scene = document.composition();
            } catch (RuntimeException failure) {
                scenes.add(new Scene(document, null));
                var code = AuthoringIssue.documentFailure(failure);
                if (code == null) failures.put(entry.name(), failure);
                else
                    errors.add(
                            new AuthoringIssue(
                                    entry.name(), null, null, code, null, null, null, ""));
                continue;
            }
            try {
                var localErrors = new ArrayList<AuthoringIssue>();
                var options = document.bankOptions();
                for (var root : scene.arena().gameObjects())
                    append(
                            entry.name(),
                            root,
                            0,
                            0,
                            options,
                            glyphs,
                            banks,
                            sprites,
                            localErrors,
                            scene.catalog());
                appendTilemaps(entry.name(), document, options, glyphs, tiles, localErrors);
                for (var map : document.authoredTilemaps())
                    if (!map.cells().isEmpty())
                        occupiedLayers
                                .computeIfAbsent(map.layer(), ignored -> new ArrayList<>())
                                .add(Map.entry(entry.name(), map));
                scenes.add(new Scene(document, scene));
                errors.addAll(localErrors);
            } catch (RuntimeException failure) {
                sprites.subList(spriteStart, sprites.size()).clear();
                tiles.subList(tileStart, tiles.size()).clear();
                scenes.add(new Scene(document, null));
                failures.put(entry.name(), failure);
            }
        }
        for (var layers : occupiedLayers.values()) {
            if (layers.stream().map(Entry::getKey).distinct().count() < 2) continue;
            for (var item : layers)
                errors.add(
                        new AuthoringIssue(
                                item.getKey(),
                                item.getValue().id().toString(),
                                item.getValue().name(),
                                "tilemapLayerConflict",
                                "Tilemap",
                                "layer",
                                "local",
                                Integer.toString(item.getValue().layer())));
        }
        return new SceneViewSnapshot(
                scenes, SceneViewGeometry.ordered(sprites), errors, failures, tiles);
    }

    private static void appendTilemaps(
            String scene,
            EditorScene document,
            List<BankOption> options,
            GlyphBanks glyphs,
            List<SceneViewGeometry.MapTile> out,
            List<AuthoringIssue> errors) {
        var pictures = new HashMap<List<String>, SceneViewGeometry.TilePixels>();
        for (var map : document.authoredTilemaps()) {
            try {
                SceneTilemapPacking.layout(
                        map, Math.max(1L, Runtime.getRuntime().maxMemory() / 2048L));
            } catch (IllegalArgumentException invalid) {
                errors.add(
                        new AuthoringIssue(
                                scene,
                                map.id().toString(),
                                map.name(),
                                "tilemapExtentInvalid",
                                "Tilemap",
                                "",
                                "local",
                                invalid.getMessage()));
            }
            var option =
                    options.stream()
                            .filter(value -> value.id().equals(map.glyphBank()))
                            .findFirst()
                            .orElse(null);
            var bank =
                    option == null || glyphs == null
                            ? null
                            : SpriteSelectionDialog.findBank(glyphs, option);
            if (bank == null) {
                errors.add(
                        new AuthoringIssue(
                                scene,
                                map.id().toString(),
                                map.name(),
                                "tilemapBankMissing",
                                "Tilemap",
                                "",
                                "local",
                                ""));
                continue;
            }
            if (bank.tileSize() != map.tileSize()) {
                errors.add(
                        new AuthoringIssue(
                                scene,
                                map.id().toString(),
                                map.name(),
                                "tilemapBankSize",
                                "Tilemap",
                                "",
                                "local",
                                ""));
                continue;
            }
            for (var cell : map.cells()) {
                var key =
                        List.of(
                                map.glyphBank().toString(),
                                cell.tile(),
                                cell.palette(),
                                Boolean.toString(cell.flipX()),
                                Boolean.toString(cell.flipY()));
                var image = pictures.get(key);
                if (image == null) {
                    GlyphBanks.Tile tile;
                    try {
                        tile = glyphs.publishedPixels(bank, cell.tile(), cell.palette());
                    } catch (GlyphBanks.PublishedResourceMissing missing) {
                        errors.add(
                                new AuthoringIssue(
                                        scene,
                                        map.id().toString(),
                                        map.name(),
                                        "tilemapResourceMissing",
                                        "Tilemap",
                                        "",
                                        "local",
                                        cell.x() + ", " + cell.y()));
                        continue;
                    }
                    if (tile == null) {
                        errors.add(
                                new AuthoringIssue(
                                        scene,
                                        map.id().toString(),
                                        map.name(),
                                        "tilemapResourceMissing",
                                        "Tilemap",
                                        "",
                                        "local",
                                        cell.x() + ", " + cell.y()));
                        continue;
                    }
                    var pixels = new int[tile.width() * tile.height()];
                    for (int y = 0; y < tile.height(); y++)
                        for (int x = 0; x < tile.width(); x++) {
                            int sx = cell.flipX() ? tile.width() - 1 - x : x;
                            int sy = cell.flipY() ? tile.height() - 1 - y : y;
                            pixels[y * tile.width() + x] = tile.argb()[sy * tile.width() + sx];
                        }
                    image = new SceneViewGeometry.TilePixels(tile.width(), tile.height(), pixels);
                    pictures.put(key, image);
                }
                out.add(
                        new SceneViewGeometry.MapTile(
                                scene,
                                map.id(),
                                ((long) map.x() + cell.x()) * map.tileSize(),
                                ((long) map.y() + cell.y()) * map.tileSize(),
                                map.layer(),
                                image));
            }
        }
    }

    record PrefabProjection(List<SceneViewGeometry.Sprite> sprites, List<AuthoringIssue> errors) {
        PrefabProjection {
            sprites = List.copyOf(sprites);
            errors = List.copyOf(errors);
        }
    }

    static PrefabProjection prefab(
            String id, GameObject root, List<BankOption> options, GlyphBanks glyphs) {
        return prefab(id, root, options, glyphs, null);
    }

    static PrefabProjection prefab(
            String id,
            GameObject root,
            List<BankOption> options,
            GlyphBanks glyphs,
            Map<String, ArenaBehaviourProvider.Schema> catalog) {
        var sprites = new ArrayList<SceneViewGeometry.Sprite>();
        var errors = new ArrayList<AuthoringIssue>();
        append(id, root, 0, 0, options, glyphs, new HashMap<>(), sprites, errors, catalog);
        return new PrefabProjection(SceneViewGeometry.ordered(sprites), errors);
    }

    private static void problem(
            List<AuthoringIssue> errors,
            String scene,
            GameObject object,
            String code,
            String behaviour,
            String field,
            String origin,
            String detail) {
        errors.add(
                new AuthoringIssue(
                        scene,
                        object.id(),
                        object.name(),
                        code,
                        behaviour,
                        field,
                        origin,
                        detail,
                        object.prefab()));
    }

    private static String origin(
            GameObject object, EditorScene.BehaviourReferenceProperty property) {
        return object.prefab() == null || object.instanceBehaviours().contains(RENDERER)
                ? "local"
                : property.overridden() ? "override" : "source";
    }

    private static void append(
            String scene,
            GameObject object,
            long parentX,
            long parentY,
            List<BankOption> options,
            GlyphBanks glyphs,
            Map<UUID, BankData> cache,
            List<SceneViewGeometry.Sprite> sprites,
            List<AuthoringIssue> errors,
            Map<String, ArenaBehaviourProvider.Schema> catalog) {
        long x = parentX + object.transform().x(), y = parentY + object.transform().y();
        for (var issue : object.issues()) {
            String origin =
                    object.prefab() == null ? "local" : issue.override() ? "override" : "source";
            problem(
                    errors,
                    scene,
                    object,
                    issue.key().field().isEmpty() ? "schemaUnavailable" : "fieldInvalid",
                    issue.key().behaviour(),
                    issue.key().field(),
                    origin,
                    issue.message());
        }
        if (catalog != null)
            for (var type : object.behaviours()) {
                boolean discoveryFailed =
                        object.issues().stream()
                                .anyMatch(issue ->
                                        issue.key().behaviour().equals(type)
                                                && issue.key().field().isEmpty());
                if (!discoveryFailed && !catalog.containsKey(type))
                    problem(errors, scene, object, "behaviourMissing", type, "", "local", "");
            }
        boolean schemaFailed =
                object.issues().stream()
                        .anyMatch(issue ->
                                issue.key().behaviour().equals(RENDERER)
                                        && issue.key().field().isEmpty());
        if (object.behaviours().contains(RENDERER)
                && !schemaFailed
                && (catalog == null || catalog.containsKey(RENDERER)))
            appendSprite(scene, object, x, y, options, glyphs, cache, sprites, errors);
        for (var child : object.children())
            append(scene, child, x, y, options, glyphs, cache, sprites, errors, catalog);
    }

    private static void appendSprite(
            String scene,
            GameObject object,
            long x,
            long y,
            List<BankOption> options,
            GlyphBanks glyphs,
            Map<UUID, BankData> cache,
            List<SceneViewGeometry.Sprite> sprites,
            List<AuthoringIssue> errors) {
        var tile = object.references().get(TILE);
        var palette = object.references().get(PALETTE);
        var pivot = object.vectors().get(PIVOT);
        var layer = object.properties().get(LAYER);
        var priority = object.properties().get(PRIORITY);
        if (tile == null || palette == null || pivot == null || layer == null || priority == null) {
            problem(errors, scene, object, "schemaUnavailable", RENDERER, "", "local", "");
            return;
        }
        boolean tileBad = object.issues().stream().anyMatch(issue -> issue.key().equals(TILE));
        boolean paletteBad =
                object.issues().stream().anyMatch(issue -> issue.key().equals(PALETTE));
        boolean tileMissing = tile.value().bankId() == null || tile.value().memberId() == null;
        boolean paletteMissing =
                palette.value().bankId() == null || palette.value().memberId() == null;
        if (tileMissing && !tileBad)
            problem(
                    errors,
                    scene,
                    object,
                    "tileMissing",
                    RENDERER,
                    "tile",
                    origin(object, tile),
                    "");
        if (paletteMissing && !paletteBad)
            problem(
                    errors,
                    scene,
                    object,
                    "paletteMissing",
                    RENDERER,
                    "palette",
                    origin(object, palette),
                    "");
        if (tileBad || paletteBad || tileMissing || paletteMissing) return;
        if (!tile.value().bankId().equals(palette.value().bankId())) {
            problem(
                    errors,
                    scene,
                    object,
                    "bankMismatch",
                    RENDERER,
                    "palette",
                    origin(object, palette),
                    "");
            return;
        }
        var bankId = tile.value().bankId();
        var option =
                options.stream()
                        .filter(value -> value.id().equals(bankId))
                        .findFirst()
                        .orElse(null);
        if (option == null) {
            problem(
                    errors,
                    scene,
                    object,
                    "bankMissing",
                    RENDERER,
                    "tile",
                    origin(object, tile),
                    "");
            return;
        }
        boolean tileInvalid =
                option.members().stream()
                        .noneMatch(member ->
                                member.route().equals("tile")
                                        && member.id().equals(tile.value().memberId()));
        boolean paletteInvalid =
                option.members().stream()
                        .noneMatch(member ->
                                member.route().equals("palette")
                                        && member.id().equals(palette.value().memberId()));
        if (tileInvalid)
            problem(
                    errors,
                    scene,
                    object,
                    "tileInvalid",
                    RENDERER,
                    "tile",
                    origin(object, tile),
                    "");
        if (paletteInvalid)
            problem(
                    errors,
                    scene,
                    object,
                    "paletteInvalid",
                    RENDERER,
                    "palette",
                    origin(object, palette),
                    "");
        if (tileInvalid
                || paletteInvalid
                || object.issues().stream()
                        .anyMatch(issue -> issue.key().behaviour().equals(RENDERER))) return;
        if (glyphs == null) throw new IllegalStateException("Glyph bank service unavailable");
        var data = cache.get(bankId);
        if (data == null) {
            var bank = SpriteSelectionDialog.findBank(glyphs, option);
            if (bank != null) {
                data = new BankData(bank, new HashMap<>());
                cache.put(bankId, data);
            }
        }
        if (data == null) {
            problem(
                    errors,
                    scene,
                    object,
                    "bankMissing",
                    RENDERER,
                    "tile",
                    origin(object, tile),
                    "");
            return;
        }
        var memberId = tile.value().memberId();
        var paletteId = palette.value().memberId();
        var imageKey = List.of(memberId, paletteId);
        var image = data.tiles().get(imageKey);
        if (image == null) {
            try {
                image = glyphs.publishedPixels(data.bank(), memberId, paletteId);
            } catch (GlyphBanks.PublishedResourceMissing missing) {
                boolean tileResource =
                        missing.route() == GlyphBanks.PublishedResourceMissing.Route.TILE;
                problem(
                        errors,
                        scene,
                        object,
                        tileResource ? "tileInvalid" : "paletteInvalid",
                        RENDERER,
                        tileResource ? "tile" : "palette",
                        origin(object, tileResource ? tile : palette),
                        "");
                return;
            }
            if (image != null) data.tiles().put(imageKey, image);
        }
        if (image == null) {
            problem(
                    errors,
                    scene,
                    object,
                    "spriteMissing",
                    RENDERER,
                    "tile",
                    origin(object, tile),
                    "");
            return;
        }
        var position = pivot.value();
        sprites.add(
                new SceneViewGeometry.Sprite(
                        new SceneViewGeometry.Key(scene, object.id()),
                        Math.toIntExact(x - position.x()),
                        Math.toIntExact(y - position.y()),
                        image.width(),
                        image.height(),
                        image.argb(),
                        layer.value(),
                        priority.value(),
                        sprites.size()));
    }
}
