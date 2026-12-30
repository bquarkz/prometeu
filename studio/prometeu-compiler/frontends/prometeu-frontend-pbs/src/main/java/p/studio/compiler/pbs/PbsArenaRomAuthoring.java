package p.studio.compiler.pbs;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.SceneTilemap;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.ArenaBankPlan;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.project.SceneTilemapPacking;
import p.studio.utilities.structures.ReadOnlyList;

/** Projects editor data into nominal PBS records. PbsRomWriter owns their binary representation. */
public final class PbsArenaRomAuthoring {
    private final FESurfaceContext surface;
    private final Map<String, EditorScene> arenas = new LinkedHashMap<>();
    private final List<Addressable> output = new ArrayList<>();
    private final Set<Integer> usedIds = new HashSet<>();
    private final Map<Integer, Map<String, Integer>> membersByAsset = new LinkedHashMap<>();
    private final Map<Integer, Object> tileSizes = new LinkedHashMap<>();

    private record ResolvedMember(FESurfaceContext.AssetTarget bank, int index, String model) {}

    private record ResolvedGlyph(ResolvedMember tile, ResolvedMember palette, int size) {}

    private record ResolvedBehaviourUI(
            EditorScene.BehaviourUI source,
            ArenaBehaviourProvider.Schema schema,
            ResolvedGlyph glyph,
            Map<String, ResolvedMember> members) {}

    private record ResolvedUI(
            EditorScene.GameObjectUI source, int parent, List<ResolvedBehaviourUI> behaviours) {}

    private record GeneratedTilemap(
            SceneTilemap map, FESurfaceContext.AssetTarget asset, int x, int y) {}

    private record ArenaContent(
            EditorScene.Composition composition,
            Map<String, EditorScene.GameObject> objects,
            Map<String, Integer> slots,
            Map<EditorScene.BehaviourReferenceProperty, ResolvedMember> members,
            List<ResolvedUI> ui,
            List<GeneratedTilemap> generatedTilemaps,
            ArenaBankPlan.Requirements requirements) {}

    private int nextId = 1;

    public PbsArenaRomAuthoring(Path projectRoot, FESurfaceContext surface) {
        this(projectRoot, surface, new PbsArenaBehaviours());
    }

    public PbsArenaRomAuthoring(
            Path projectRoot, FESurfaceContext surface, ArenaBehaviourProvider behaviours) {
        this(surface, ProjectSceneFiles.list(projectRoot, behaviours));
    }

    public PbsArenaRomAuthoring(FESurfaceContext surface, List<EditorScene> scenes) {
        this.surface = surface;
        scenes.forEach(arena -> arenas.put(arena.name(), arena));
        surface.assets()
                .forEach(asset -> {
                    usedIds.add(asset.assetId());
                    membersByAsset.put(asset.assetId(), asset.stableMembers());
                    tileSizes.put(asset.assetId(), asset.romValues().get("tile_size"));
                });
        surface.targetsByUuid()
                .values()
                .forEach(list -> list.forEach(target -> usedIds.add(target.assetId())));
    }

    public FESurfaceContext project() {
        var selected = surface.scenePlay() == null ? null : surface.scenePlay().selection();
        var projected = new HashSet<String>();
        var definitions = new ArrayList<Addressable>();
        var excludedIds = new HashSet<Integer>();
        for (var asset : surface.assets()) {
            if (asset.authoring().isEmpty()) {
                if (selected != null && "SceneDef".equals(asset.romModel())) {
                    excludedIds.add(asset.assetId());
                    continue;
                }
                output.add(asset);
                continue;
            }
            try {
                String name = text(asset.authoring(), "scene");
                if (selected != null && !selected.containsKey(name)) {
                    excludedIds.add(asset.assetId());
                    continue;
                }
                if (selected != null && !projected.add(name))
                    throw new IllegalArgumentException("Ambiguous Scene asset " + name);
                definitions.add(asset);
            } catch (IllegalArgumentException | UncheckedIOException failure) {
                throw new IllegalArgumentException(
                        asset.address() + ": " + failure.getMessage(), failure);
            }
        }
        if (selected != null) {
            if (!selected.containsValue(true))
                throw new IllegalArgumentException("Play requires a loaded Scene");
            for (var name : selected.keySet()) {
                if (projected.contains(name)) continue;
                String alias = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
                String address = "assets.scenes.scene_" + alias;
                if (output.stream().anyMatch(a -> a.sourceAddresses().contains(address))
                        || definitions.stream()
                                .anyMatch(a -> a.sourceAddresses().contains(address)))
                    throw new IllegalArgumentException("Conflicting Scene address " + address);
                definitions.add(
                        new Addressable(
                                address,
                                allocateId(),
                                "SceneDef",
                                Map.of(),
                                Map.of("scene", name)));
            }
        }
        var contents = new LinkedHashMap<String, ArenaContent>();
        var initial = new LinkedHashMap<String, ArenaBankPlan.Requirements>();
        var plans = new LinkedHashMap<String, ArenaBankPlan>();
        var preloads = surface.bankDependencies().preloaded();
        for (var definition : definitions) {
            var name = text(definition.authoring(), "scene");
            if (!"SceneDef".equals(definition.romModel()) || definition.authoring().size() != 1)
                throw new IllegalArgumentException(
                        "Authored Scenes require model SceneDef and authoring.scene");
            var content = contents.computeIfAbsent(name, this::readArena);
            if (selected != null && Boolean.TRUE.equals(selected.get(name)))
                initial.put(name, content.requirements());
            else
                plans.putAll(
                        ArenaBankPlan.allocate(Map.of(name, content.requirements()), preloads));
        }
        plans.putAll(ArenaBankPlan.allocate(initial, preloads));
        for (var definition : definitions) {
            var name = text(definition.authoring(), "scene");
            projectArena(definition, name, contents.get(name), plans.get(name));
        }
        if (selected != null) {
            var references = new LinkedHashMap<String, FESurfaceContext.AssetTarget>();
            for (var asset : output)
                if ("SceneDef".equals(asset.romModel())) {
                    references.put(
                            (String) asset.romValues().get("name"),
                            new FESurfaceContext.AssetTarget(asset.assetId(), true, "SceneDef"));
                }
            String address = "assets.generated.scenePlay";
            if (output.stream().anyMatch(asset -> asset.sourceAddresses().contains(address)))
                throw new IllegalArgumentException("Reserved Scene Play address " + address);
            var initialArenas =
                    selected.entrySet().stream()
                            .filter(Map.Entry::getValue)
                            .map(entry -> references.get(entry.getKey()))
                            .toList();
            output.add(
                    new Addressable(
                            address,
                            allocateId(),
                            "ScenePlayDef",
                            Map.of("initial", initialArenas)));
        }
        var targets = new LinkedHashMap<>(surface.targetsByUuid());
        if (!excludedIds.isEmpty())
            targets.replaceAll((uuid, entries) ->
                    entries.stream()
                            .map(entry ->
                                    excludedIds.contains(entry.assetId())
                                            ? new FESurfaceContext.AssetTarget(
                                                    entry.assetId(),
                                                    false,
                                                    entry.romModel(),
                                                    entry.address(),
                                                    entry.bankFamily())
                                            : entry)
                            .toList());
        return new FESurfaceContext(
                ReadOnlyList.wrap(output),
                surface.animations(),
                targets,
                surface.scenePlay(),
                surface.bankDependencies(),
                surface.experimentalNativeScene());
    }

    private static String text(Map<?, ?> data, String key) {
        if (data.get(key) instanceof String value && !value.isBlank()) return value;
        throw new IllegalArgumentException("Expected nonblank " + key);
    }

    private ArenaContent readArena(String arenaName) {
        var arena = arenas.get(arenaName);
        if (arena == null)
            throw new IllegalArgumentException("Missing authored Scene " + arenaName);
        var slots = new LinkedHashMap<String, Integer>();
        var composition = arena.composition();
        var byId = new LinkedHashMap<String, EditorScene.GameObject>();
        for (var root : composition.arena().gameObjects()) index(root, byId, slots);
        for (var object : byId.values()) {
            if (!object.issues().isEmpty()) {
                var issue = object.issues().getFirst();
                throw new IllegalArgumentException(
                        arenaName
                                + " → "
                                + object.name()
                                + " → "
                                + issue.key().behaviour()
                                + "."
                                + issue.key().field()
                                + ": "
                                + issue.message()
                                + " (saved: "
                                + issue.savedJson()
                                + ")");
            }
            for (var type : object.behaviours())
                if (!composition.catalog().containsKey(type))
                    throw new IllegalArgumentException(
                            arenaName
                                    + " → "
                                    + object.name()
                                    + " ("
                                    + object.id()
                                    + "): missing PBS behaviour declaration "
                                    + type);
        }
        var authored = composition.banks().stream().map(bank -> bankLoad(arenaName, bank)).toList();
        for (var binding : composition.tilemaps()) {
            long matches =
                    authored.stream()
                            .filter(bank ->
                                    bank.slot() == binding.slot()
                                            && "scene_bank".equalsIgnoreCase(bank.family()))
                            .count();
            if (matches != 1)
                throw new IllegalArgumentException(
                        arenaName
                                + ": tilemap binding layer "
                                + binding.layer()
                                + " requires one tilemap bank at slot "
                                + binding.slot());
        }
        var needs = new LinkedHashMap<Integer, FESurfaceContext.AssetTarget>();
        for (var bank : surface.bankDependencies().dependencies(arenaName, authored))
            needs.put(bank.assetId(), bank);
        var members = new LinkedHashMap<EditorScene.BehaviourReferenceProperty, ResolvedMember>();
        for (var object : byId.values())
            object.references()
                    .forEach((key, property) -> {
                        var route = property.field().bankRoute();
                        if (route == null
                                || route == EditorScene.BankRoute.DATA
                                || !object.behaviours().contains(key.behaviour())) return;
                        var member =
                                members.computeIfAbsent(
                                        property,
                                        ignored ->
                                                resolveMember(
                                                        arenaName
                                                                + " → "
                                                                + object.name()
                                                                + " → "
                                                                + key.behaviour()
                                                                + "."
                                                                + key.field(),
                                                        route,
                                                        property.value()));
                        needs.put(member.bank().assetId(), member.bank());
                    });
        var generated = new ArrayList<GeneratedTilemap>();
        var usedLayers = new HashSet<Integer>();
        composition.tilemaps().forEach(binding -> usedLayers.add(binding.layer()));
        for (var map : arena.authoredTilemaps()) {
            if (!usedLayers.add(map.layer()))
                throw new IllegalArgumentException(
                        arenaName
                                + " → "
                                + map.name()
                                + ": duplicate tilemap layer "
                                + map.layer());
            if (map.cells().isEmpty()) continue;
            var asset = surface.resolveTilemap(map.id());
            var glyphTargets =
                    surface.targetsByUuid().getOrDefault(map.glyphBank().toString(), List.of());
            if (glyphTargets.size() != 1
                    || !glyphTargets.getFirst().included()
                    || !"glyph_bank".equals(glyphTargets.getFirst().bankFamily()))
                throw new IllegalArgumentException(
                        arenaName + " → " + map.name() + ": glyph bank unavailable");
            var glyph = glyphTargets.getFirst();
            var size = tileSizes.get(glyph.assetId());
            if (!((map.tileSize() + "x" + map.tileSize()).equals(size)))
                throw new IllegalArgumentException(
                        arenaName + " → " + map.name() + ": glyph bank tile size changed");
            for (var cell : map.cells()) {
                var location =
                        arenaName + " → " + map.name() + " (" + cell.x() + ", " + cell.y() + ")";
                resolveMember(
                        location,
                        EditorScene.BankRoute.TILE,
                        EditorScene.BehaviourReferenceTarget.member(map.glyphBank(), cell.tile()));
                resolveMember(
                        location,
                        EditorScene.BankRoute.PALETTE,
                        EditorScene.BehaviourReferenceTarget.member(
                                map.glyphBank(), cell.palette()));
            }
            var packed =
                    SceneTilemapPacking.layout(
                                    map, Math.max(1L, Runtime.getRuntime().maxMemory() / 2048L))
                            .orElseThrow();
            needs.put(asset.assetId(), asset);
            needs.put(glyph.assetId(), glyph);
            generated.add(new GeneratedTilemap(map, asset, packed.x(), packed.y()));
        }
        var ui = new ArrayList<ResolvedUI>();
        var uiCatalog = arena.uiBehaviourCatalog();
        for (var component : composition.ui())
            collectUi(arenaName, component, -1, ui, needs, uiCatalog);
        return new ArenaContent(
                composition,
                byId,
                slots,
                members,
                ui,
                generated,
                new ArenaBankPlan.Requirements(authored, needs.values()));
    }

    private void collectUi(
            String scene,
            EditorScene.GameObjectUI component,
            int parent,
            List<ResolvedUI> ui,
            Map<Integer, FESurfaceContext.AssetTarget> needs,
            Map<String, ArenaBehaviourProvider.Schema> catalog) {
        var resolved = new ArrayList<ResolvedBehaviourUI>();
        for (var behaviour : component.behaviours()) {
            var glyph = behaviour.glyph();
            var location = scene + " → UI → " + component.name() + " → " + behaviour.type();
            if (glyph == null) {
                var schema = catalog.get(behaviour.type());
                if (schema == null)
                    throw new IllegalArgumentException(
                            location + ": missing BehaviourUI declaration");
                for (var field : behaviour.properties().keySet())
                    if (!schema.fields().containsKey(field))
                        throw new IllegalArgumentException(location + ": unknown field " + field);
                for (var field : behaviour.vectors().keySet())
                    if (!schema.vectors().containsKey(field))
                        throw new IllegalArgumentException(location + ": unknown vector " + field);
                for (var field : behaviour.references().keySet())
                    if (!schema.references().containsKey(field))
                        throw new IllegalArgumentException(
                                location + ": unknown reference " + field);
                var members = new LinkedHashMap<String, ResolvedMember>();
                schema.references()
                        .forEach((field, spec) -> {
                            if (spec.bankRoute() == null
                                    || spec.bankRoute() == EditorScene.BankRoute.DATA) return;
                            var target =
                                    behaviour
                                            .references()
                                            .getOrDefault(
                                                    field,
                                                    new EditorScene.BehaviourReferenceTarget(null));
                            var member =
                                    resolveMember(location + "." + field, spec.bankRoute(), target);
                            members.put(field, member);
                            needs.put(member.bank().assetId(), member.bank());
                        });
                resolved.add(new ResolvedBehaviourUI(behaviour, schema, null, members));
                continue;
            }
            var tile =
                    resolveMember(
                            location,
                            EditorScene.BankRoute.TILE,
                            EditorScene.BehaviourReferenceTarget.member(
                                    glyph.bank(), glyph.tile()));
            var palette =
                    resolveMember(
                            location,
                            EditorScene.BankRoute.PALETTE,
                            EditorScene.BehaviourReferenceTarget.member(
                                    glyph.bank(), glyph.palette()));
            var rawSize = tileSizes.get(tile.bank().assetId());
            int size =
                    switch (String.valueOf(rawSize)) {
                        case "8x8" -> 8;
                        case "16x16" -> 16;
                        case "32x32" -> 32;
                        default ->
                                throw new IllegalArgumentException(
                                        location + ": invalid glyph bank tile_size " + rawSize);
                    };
            resolved.add(
                    new ResolvedBehaviourUI(
                            behaviour, null, new ResolvedGlyph(tile, palette, size), Map.of()));
            needs.put(tile.bank().assetId(), tile.bank());
        }
        int index = ui.size();
        ui.add(new ResolvedUI(component, parent, resolved));
        for (var child : component.children()) collectUi(scene, child, index, ui, needs, catalog);
    }

    private void projectArena(
            Addressable asset, String arenaName, ArenaContent content, ArenaBankPlan plan) {
        var composition = content.composition();
        var slots = content.slots();
        var objects = new ArrayList<FESurfaceContext.AssetTarget>();
        for (var root : composition.arena().gameObjects()) append(root, -1, objects, content, plan);
        var banks =
                plan.loads().stream()
                        .map(bank -> bankRecord(bank.assetId(), bank.slot(), bank.family()))
                        .toList();
        var tilemaps =
                new ArrayList<FESurfaceContext.AssetTarget>(
                        composition.tilemaps().stream()
                                .map(binding ->
                                        record(
                                                "SceneTilemapDef",
                                                Map.of(
                                                        "slot",
                                                        binding.slot(),
                                                        "layer",
                                                        binding.layer(),
                                                        "x",
                                                        binding.x(),
                                                        "y",
                                                        binding.y())))
                                .toList());
        for (var generated : content.generatedTilemaps()) {
            tilemaps.add(
                    record(
                            "SceneTilemapDef",
                            Map.of(
                                    "slot",
                                    plan.slots().get(generated.asset().assetId()),
                                    "layer",
                                    generated.map().layer(),
                                    "x",
                                    generated.x(),
                                    "y",
                                    generated.y())));
        }
        var ui = new ArrayList<FESurfaceContext.AssetTarget>();
        for (var component : content.ui()) {
            var attachments =
                    component.behaviours().stream()
                            .map(behaviour ->
                                    projectBehaviourUI(behaviour, component, content, plan))
                            .toList();
            var source = component.source();
            var values = new LinkedHashMap<String, Object>();
            values.put("id", source.id());
            values.put("name", source.name());
            values.put("parent", component.parent());
            values.put("x", source.x());
            values.put("y", source.y());
            values.put("width", source.width());
            values.put("height", source.height());
            values.put("anchor", source.anchor().ordinal());
            values.put("pivot", source.pivot().ordinal());
            values.put("behaviours", attachments);
            ui.add(record("GameObjectUIDef", values));
        }
        output.add(
                new Addressable(
                        asset.address(),
                        asset.assetId(),
                        "SceneDef",
                        Map.of(
                                "name",
                                arenaName,
                                "objects",
                                objects,
                                "slots",
                                slots,
                                "autoEnter",
                                composition.autoEnter() ? 1 : 0,
                                "banks",
                                banks,
                                "tilemaps",
                                tilemaps,
                                "ui",
                                ui),
                        Map.of(),
                        asset.bankFamily(),
                        asset.visibleToSource(),
                        Map.of(),
                        Map.of(),
                        asset.legacyAddress()));
    }

    private FESurfaceContext.AssetTarget projectBehaviourUI(
            ResolvedBehaviourUI behaviour,
            ResolvedUI owner,
            ArenaContent content,
            ArenaBankPlan plan) {
        var source = behaviour.source();
        String model;
        var values = new LinkedHashMap<String, Object>();
        if (behaviour.glyph() != null) {
            model = "GlyphUIDef";
            var glyph = behaviour.glyph();
            values.put("bank", plan.slots().get(glyph.tile().bank().assetId()));
            values.put("glyph", glyph.tile().index());
            values.put("palette", glyph.palette().index());
            values.put("size", glyph.size());
        } else {
            var schema = behaviour.schema();
            model = schema.model();
            schema.fields()
                    .forEach((field, spec) ->
                            values.put(
                                    field,
                                    spec.checked(
                                            source.properties()
                                                    .getOrDefault(field, spec.defaultValue()))));
            schema.vectors()
                    .forEach((field, spec) -> {
                        var vector =
                                spec.checked(
                                        source.vectors().getOrDefault(field, spec.defaultValue()));
                        values.put(
                                field, record("Vec2Def", Map.of("x", vector.x(), "y", vector.y())));
                    });
            schema.references()
                    .forEach((field, spec) -> {
                        var target =
                                source.references()
                                        .getOrDefault(
                                                field,
                                                new EditorScene.BehaviourReferenceTarget(null));
                        String location = owner.source().id() + "." + source.type() + "." + field;
                        if (spec.bankRoute() == EditorScene.BankRoute.DATA) {
                            var candidates =
                                    target.bankId() == null
                                            ? List.<FESurfaceContext.AssetTarget>of()
                                            : surface.targetsByUuid()
                                                    .getOrDefault(
                                                            target.bankId().toString(), List.of());
                            if (candidates.size() != 1
                                    || !candidates.getFirst().included()
                                    || !spec.targetType().equals(candidates.getFirst().romModel())
                                    || !spec.targetType().equals(target.memberId()))
                                throw new IllegalArgumentException(
                                        "Invalid Data reference at " + location);
                            values.put(field, candidates.getFirst());
                        } else if (spec.bankRoute() != null) {
                            var member = behaviour.members().get(field);
                            values.put(
                                    field,
                                    record(
                                            member.model(),
                                            Map.of(
                                                    "slot",
                                                    plan.slots().get(member.bank().assetId()),
                                                    "index",
                                                    member.index())));
                        } else if (target.objectId() == null) {
                            if (!spec.optional())
                                throw new IllegalArgumentException(
                                        "Required behaviour reference missing at " + location);
                            values.put(field, -1);
                        } else {
                            var targetSchema =
                                    content.composition().catalog().get(spec.targetType());
                            if (targetSchema == null) {
                                throw new IllegalArgumentException(
                                        "Unknown behaviour reference type at "
                                                + location
                                                + ": "
                                                + spec.targetType());
                            }
                            int index = -1;
                            if (targetSchema.domain() == ArenaBehaviourProvider.Domain.ARENA) {
                                var targetObject = content.objects().get(target.objectId());
                                if (targetObject != null
                                        && targetObject.behaviours().contains(spec.targetType())) {
                                    index = content.slots().get(target.objectId());
                                }
                            } else {
                                var ui = content.ui();
                                for (int i = 0; i < ui.size(); i++) {
                                    if (!ui.get(i).source().id().equals(target.objectId()))
                                        continue;
                                    long count =
                                            ui.get(i).source().behaviours().stream()
                                                    .filter(candidate ->
                                                            candidate
                                                                    .type()
                                                                    .equals(spec.targetType()))
                                                    .count();
                                    if (count > 1)
                                        throw new IllegalArgumentException(
                                                "Ambiguous behaviour reference at "
                                                        + location
                                                        + ": "
                                                        + target.objectId());
                                    if (count == 1) index = i;
                                    break;
                                }
                            }
                            if (index < 0)
                                throw new IllegalArgumentException(
                                        "Invalid behaviour reference at "
                                                + location
                                                + ": "
                                                + target.objectId());
                            values.put(field, index);
                        }
                    });
        }
        var config = record(model, values);
        return record(
                "BehaviourUIDef",
                Map.of("id", source.id(), "kind", source.type(), "configs", Map.of(model, config)));
    }

    private static void index(
            EditorScene.GameObject object,
            Map<String, EditorScene.GameObject> byId,
            Map<String, Integer> slots) {
        slots.put(object.id(), byId.size());
        byId.put(object.id(), object);
        for (var child : object.children()) index(child, byId, slots);
    }

    private void append(
            EditorScene.GameObject object,
            int parent,
            List<FESurfaceContext.AssetTarget> objects,
            ArenaContent content,
            ArenaBankPlan plan) {
        var slots = content.slots();
        int index = slots.get(object.id());
        var attachments = new LinkedHashMap<String, Integer>();
        var configs = new LinkedHashMap<String, FESurfaceContext.AssetTarget>();
        for (var type : object.behaviours()) {
            attachments.put(type, attachments.size());
            var schema = content.composition().catalog().get(type);
            if (schema == null) {
                throw new IllegalArgumentException(
                        "Missing PBS behaviour declaration for " + object.id() + "." + type);
            }
            var values = new LinkedHashMap<String, Object>();
            schema.fields()
                    .keySet()
                    .forEach(field ->
                            values.put(
                                    field,
                                    object.properties()
                                            .get(new EditorScene.PropertyKey(type, field))
                                            .value()));
            schema.vectors()
                    .forEach((field, spec) -> {
                        var property =
                                object.vectors().get(new EditorScene.PropertyKey(type, field));
                        if (property == null)
                            throw new IllegalArgumentException(
                                    "Missing vector field " + type + "." + field);
                        var vector = spec.checked(property.value());
                        values.put(
                                field, record("Vec2Def", Map.of("x", vector.x(), "y", vector.y())));
                    });
            schema.references()
                    .forEach((field, spec) -> {
                        var property =
                                object.references().get(new EditorScene.PropertyKey(type, field));
                        if (spec.bankRoute() == EditorScene.BankRoute.DATA) {
                            String location = object.id() + "." + type + "." + field;
                            var target = property.value();
                            if (target.bankId() == null)
                                throw new IllegalArgumentException(
                                        "Required Data reference missing at " + location);
                            var candidates =
                                    surface.targetsByUuid()
                                            .getOrDefault(target.bankId().toString(), List.of());
                            if (candidates.size() != 1
                                    || !candidates.getFirst().included()
                                    || !spec.targetType().equals(candidates.getFirst().romModel())
                                    || !spec.targetType().equals(target.memberId()))
                                throw new IllegalArgumentException(
                                        "Invalid Data reference at " + location);
                            values.put(field, candidates.getFirst());
                            return;
                        }
                        if (spec.bankRoute() != null) {
                            var member = content.members().get(property);
                            values.put(
                                    field,
                                    record(
                                            member.model(),
                                            Map.of(
                                                    "slot",
                                                    plan.slots().get(member.bank().assetId()),
                                                    "index",
                                                    member.index())));
                            return;
                        }
                        String targetId = property.value().objectId();
                        String location = object.id() + "." + type + "." + field;
                        if (targetId == null) {
                            if (!spec.optional())
                                throw new IllegalArgumentException(
                                        "Required behaviour reference missing at " + location);
                            values.put(field, -1);
                        } else {
                            var target = content.objects().get(targetId);
                            if (target == null || !target.behaviours().contains(spec.targetType()))
                                throw new IllegalArgumentException(
                                        "Invalid behaviour reference at "
                                                + location
                                                + ": "
                                                + targetId
                                                + " must have "
                                                + spec.targetType());
                            values.put(field, slots.get(targetId));
                        }
                    });
            configs.put(schema.model(), record(schema.model(), values));
        }
        var transform = object.transform();
        objects.add(
                record(
                        "GameObjectDef",
                        Map.of(
                                "id",
                                object.id(),
                                "name",
                                object.name(),
                                "parent",
                                parent,
                                "behaviours",
                                attachments,
                                "configs",
                                configs,
                                "behaviourCount",
                                attachments.size(),
                                "localPosition",
                                record(
                                        "Vec2Def",
                                        Map.of("x", transform.x(), "y", transform.y())))));
        for (var child : object.children()) append(child, index, objects, content, plan);
    }

    private ResolvedMember resolveMember(
            String location,
            EditorScene.BankRoute route,
            EditorScene.BehaviourReferenceTarget target) {
        if (target.bankId() == null)
            throw new IllegalArgumentException(location + ": select a bank and a member");
        var matches = surface.targetsByUuid().getOrDefault(target.bankId().toString(), List.of());
        if (matches.size() != 1)
            throw new IllegalArgumentException(
                    location + ": unknown or ambiguous bank " + target.bankId());
        var bank = matches.getFirst();
        if (!bank.included() || !route.family.equals(bank.bankFamily()))
            throw new IllegalArgumentException(
                    location + ": unavailable " + route.type + " bank " + bank.address());
        var member = membersByAsset.get(bank.assetId()).get(route.route + ":" + target.memberId());
        if (member == null)
            throw new IllegalArgumentException(
                    location
                            + ": missing or excluded "
                            + route.route
                            + " in "
                            + bank.address()
                            + ": "
                            + target.memberId());
        return new ResolvedMember(bank, member, PbsBehaviourFields.model(route));
    }

    private FESurfaceContext.BankLoad bankLoad(String arenaName, EditorScene.Bank bank) {
        try {
            if (bank.bankUuid() != null) {
                var entries =
                        surface.targetsByUuid().getOrDefault(bank.bankUuid().toString(), List.of());
                if (entries.size() != 1
                        || !entries.getFirst().included()
                        || entries.getFirst().bankFamily() == null)
                    throw new IllegalArgumentException(
                            "Unknown, excluded or ambiguous bank " + bank.bankUuid());
                var target = entries.getFirst();
                return new FESurfaceContext.BankLoad(
                        target.assetId(), bank.slot(), target.bankFamily());
            }
            if (bank.tilemapUuid() != null) {
                var target = surface.resolveTilemap(bank.tilemapUuid());
                return new FESurfaceContext.BankLoad(
                        target.assetId(), bank.slot(), target.bankFamily());
            }
            var target =
                    surface.assets().stream()
                            .filter(a ->
                                    a.sourceAddresses().contains(bank.asset())
                                            && a.romModel() == null)
                            .findFirst()
                            .orElseThrow(() ->
                                    new IllegalArgumentException(
                                            "Missing Arena bank " + bank.asset()));
            return new FESurfaceContext.BankLoad(
                    target.assetId(), bank.slot(), target.bankFamily());
        } catch (IllegalArgumentException unavailable) {
            throw new IllegalArgumentException(
                    "Arena "
                            + arenaName
                            + ", slot "
                            + bank.slot()
                            + ": "
                            + unavailable.getMessage(),
                    unavailable);
        }
    }

    private FESurfaceContext.AssetTarget bankRecord(int assetId, int slot, String family) {
        return record("SceneBankDef", Map.of("assetId", assetId, "slot", slot, "family", family));
    }

    private int allocateId() {
        while (usedIds.contains(nextId)) nextId = Math.incrementExact(nextId);
        int id = nextId;
        usedIds.add(id);
        return id;
    }

    private FESurfaceContext.AssetTarget record(String model, Map<String, Object> values) {
        int id = allocateId();
        output.add(
                new Addressable("#" + id + "/" + model, id, model, values, Map.of(), null, false));
        return new FESurfaceContext.AssetTarget(id, true, model);
    }
}
