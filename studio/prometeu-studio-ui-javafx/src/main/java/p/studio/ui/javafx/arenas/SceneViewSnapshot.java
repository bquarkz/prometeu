package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.api.project.ScenePlayCompositions;
import p.studio.api.session.ProjectSession;

/** Resolves authored scenes into immutable pixel data off the JavaFX thread. */
record SceneViewSnapshot(
        List<Scene> scenes, List<SceneViewGeometry.Sprite> sprites, List<String> errors) {
    record Scene(EditorScene document, EditorScene.Composition composition) {}

    private record BankData(GlyphBanks.Bank bank, Map<List<String>, GlyphBanks.Tile> tiles) {}

    private static final String RENDERER = "SpriteRenderer";
    private static final PropertyKey TILE = new PropertyKey(RENDERER, "tile");
    private static final PropertyKey PALETTE = new PropertyKey(RENDERER, "palette");
    private static final PropertyKey PIVOT = new PropertyKey(RENDERER, "pivot");
    private static final PropertyKey LAYER = new PropertyKey(RENDERER, "layer");
    private static final PropertyKey PRIORITY = new PropertyKey(RENDERER, "priority");

    SceneViewSnapshot {
        scenes = List.copyOf(scenes);
        sprites = List.copyOf(sprites);
        errors = List.copyOf(errors);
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
        var errors = new ArrayList<String>();
        var glyphs = project.glyphBanks().orElse(null);
        var banks = new HashMap<UUID, BankData>();
        for (var entry : composition.scenes()) {
            if (!entry.loaded()) continue;
            var document = docs.get(entry.name());
            if (document == null) {
                errors.add(entry.name() + ": Scene unavailable");
                continue;
            }
            try {
                var scene = document.composition();
                scenes.add(new Scene(document, scene));
                var options = document.bankOptions();
                for (var root : scene.arena().gameObjects())
                    append(entry.name(), root, 0, 0, options, glyphs, banks, sprites, errors);
            } catch (RuntimeException failure) {
                if (scenes.stream()
                        .noneMatch(scene -> scene.document().name().equals(entry.name())))
                    scenes.add(new Scene(document, null));
                errors.add(entry.name() + ": " + failure.getMessage());
            }
        }
        return new SceneViewSnapshot(scenes, SceneViewGeometry.ordered(sprites), errors);
    }

    record PrefabProjection(List<SceneViewGeometry.Sprite> sprites, List<String> errors) {
        PrefabProjection {
            sprites = List.copyOf(sprites);
            errors = List.copyOf(errors);
        }
    }

    static PrefabProjection prefab(
            String id, GameObject root, List<BankOption> options, GlyphBanks glyphs) {
        var sprites = new ArrayList<SceneViewGeometry.Sprite>();
        var errors = new ArrayList<String>();
        append(id, root, 0, 0, options, glyphs, new HashMap<>(), sprites, errors);
        return new PrefabProjection(SceneViewGeometry.ordered(sprites), errors);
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
            List<String> errors) {
        long x = parentX + object.transform().x();
        long y = parentY + object.transform().y();
        if (object.behaviours().contains(RENDERER)) {
            try {
                if (object.issues().stream()
                        .anyMatch(issue -> issue.key().behaviour().equals(RENDERER)))
                    throw new IllegalArgumentException(
                            "SpriteRenderer has incompatible saved properties");
                var tile = object.references().get(TILE);
                var palette = object.references().get(PALETTE);
                var pivot = object.vectors().get(PIVOT);
                var layer = object.properties().get(LAYER);
                var priority = object.properties().get(PRIORITY);
                if (glyphs == null
                        || tile == null
                        || palette == null
                        || pivot == null
                        || layer == null
                        || priority == null
                        || tile.value().bankId() == null
                        || !tile.value().bankId().equals(palette.value().bankId()))
                    throw new IllegalArgumentException("SpriteRenderer resources unavailable");
                var bankId = tile.value().bankId();
                var option =
                        options.stream()
                                .filter(value -> value.id().equals(bankId))
                                .findFirst()
                                .orElseThrow();
                var data = cache.computeIfAbsent(bankId, ignored -> readBank(glyphs, option));
                var memberId = tile.value().memberId();
                var imageKey = List.of(memberId, palette.value().memberId());
                var image = data.tiles().get(imageKey);
                if (image == null) {
                    image =
                            glyphs.publishedPixels(
                                    data.bank(), memberId, palette.value().memberId());
                    if (image != null) data.tiles().put(imageKey, image);
                }
                if (image == null) throw new IllegalArgumentException("Sprite tile unavailable");
                var position = pivot.value();
                int left = Math.toIntExact(x - position.x());
                int top = Math.toIntExact(y - position.y());
                var pixels = image.argb();
                sprites.add(
                        new SceneViewGeometry.Sprite(
                                new SceneViewGeometry.Key(scene, object.id()),
                                left,
                                top,
                                image.width(),
                                image.height(),
                                pixels,
                                layer.value(),
                                priority.value(),
                                sprites.size()));
            } catch (RuntimeException failure) {
                errors.add(scene + " → " + object.name() + ": " + failure.getMessage());
            }
        }
        for (var child : object.children())
            append(scene, child, x, y, options, glyphs, cache, sprites, errors);
    }

    private static BankData readBank(GlyphBanks glyphs, BankOption option) {
        var bank = SpriteSelectionDialog.findBank(glyphs, option);
        if (bank == null) throw new IllegalArgumentException("Sprite bank unavailable");
        return new BankData(bank, new HashMap<>());
    }
}
