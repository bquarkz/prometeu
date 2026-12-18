package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.messages.*;
import p.studio.app.assets.SmallAssetProject;

class TypedRomAssetTest {
    @TempDir Path project;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void publishedTypedRomWalkthroughCompiles() throws Exception {
        var cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (cursor != null
                && !Files.isRegularFile(cursor.resolve("docs/guides/typed-rom-assets.md"))) {
            cursor = cursor.getParent();
        }
        assertNotNull(cursor, "typed ROM guide not found");
        var guide = Files.readString(cursor.resolve("docs/guides/typed-rom-assets.md"));
        var pbs = codeBlocks(guide, "pbs");
        var json = codeBlocks(guide, "json");
        assertEquals(7, pbs.size());
        assertEquals(5, json.size());

        try (var fixture = new SmallAssetProject(project)) {
            var wolf = (ObjectNode) mapper.readTree(json.get(0));
            var bandit =
                    wolf.deepCopy()
                            .put("name", "bandit")
                            .put("asset_uuid", "12345678-1234-4234-8234-0123456789ab");
            ((ObjectNode) bandit.get("values")).put("hp", 30);
            writeGuideAsset(fixture.root, "enemies/wolf", wolf);
            writeGuideAsset(fixture.root, "enemies/bandit", bandit);
            registerGuideAsset(fixture, "enemies/wolf");
            registerGuideAsset(fixture, "enemies/bandit");
            buildGuide(fixture, pbs.get(0) + "\n" + pbs.get(1));

            ((ObjectNode) wolf.get("values")).putArray("damageByLevel").add(3).add(8).add(13);
            ((ObjectNode) bandit.get("values")).putArray("damageByLevel");
            writeGuideAsset("enemies/wolf", wolf);
            writeGuideAsset("enemies/bandit", bandit);
            buildGuide(
                    fixture,
                    pbs.get(0).replace("name: str", "name: str; damageByLevel: rom_array<int>")
                            + "\n"
                            + pbs.get(2));

            ((ObjectNode) wolf.get("values"))
                    .removeAll()
                    .setAll((ObjectNode) mapper.readTree(json.get(1)));
            ((ObjectNode) bandit.get("values")).removeAll().putObject("resistances");
            writeGuideAsset("enemies/wolf", wolf);
            writeGuideAsset("enemies/bandit", bandit);
            buildGuide(fixture, pbs.get(3));
        }
        try (var fixture = new SmallAssetProject(project.resolve("encounters"))) {
            var enemy =
                    mapper.createObjectNode()
                            .put("schema_version", 1)
                            .put("asset_uuid", "dc145932-f096-4b26-8d22-753e62498521")
                            .put("name", "wolf")
                            .put("type", "rom")
                            .put("model", "Enemy");
            enemy.putObject("values").put("hp", 12);
            var boss =
                    enemy.deepCopy()
                            .put("name", "boss")
                            .put("asset_uuid", "3ad5f15f-b952-4aa0-9652-9ae89f1d7716");
            var encounter =
                    mapper.createObjectNode()
                            .put("schema_version", 1)
                            .put("asset_uuid", "12345678-1234-4234-8234-0123456789ab")
                            .put("name", "forest_ambush")
                            .put("type", "rom")
                            .put("model", "Encounter");
            encounter.set("values", mapper.readTree(json.get(2)));
            writeGuideAsset(fixture.root, "enemies/wolf", enemy);
            writeGuideAsset(fixture.root, "enemies/boss", boss);
            writeGuideAsset(fixture.root, "encounters/forest_ambush", encounter);
            registerGuideAsset(fixture, "enemies/wolf");
            registerGuideAsset(fixture, "enemies/boss");
            registerGuideAsset(fixture, "encounters/forest_ambush");
            buildGuide(fixture, pbs.get(4));
            encounter.set("values", mapper.readTree(json.get(3)));
            writeGuideAsset(fixture.root, "encounters/forest_ambush", encounter);
            buildGuide(
                    fixture,
                    "rom Enemy { hp: int }\nrom Encounter { enemies: rom_array<Enemy> }\n"
                            + pbs.get(5));
            encounter.set("values", mapper.readTree(json.get(4)));
            writeGuideAsset(fixture.root, "encounters/forest_ambush", encounter);
            buildGuide(fixture, "rom Enemy { hp: int }\n" + pbs.get(6));
        }
    }

    private static List<String> codeBlocks(String text, String language) {
        var matcher = Pattern.compile("(?s)```" + language + "\\n(.*?)\\n```").matcher(text);
        var blocks = new ArrayList<String>();
        while (matcher.find()) blocks.add(matcher.group(1));
        return blocks;
    }

    private void registerGuideAsset(SmallAssetProject fixture, String root) throws Exception {
        var workspace = fixture.packer.workspaceService();
        var context = new PackerProjectContext("main", fixture.root);
        var reference = AssetReference.forRelativeAssetRoot(root);
        var registration = workspace.registerAsset(new RegisterAssetRequest(context, reference));
        assertEquals(
                PackerOperationStatus.SUCCESS,
                registration.status(),
                root + ": " + registration.summary());
        var participation =
                workspace.updateAssetBuildParticipation(
                        new UpdateAssetBuildParticipationRequest(context, reference, true));
        assertEquals(
                PackerOperationStatus.SUCCESS, participation.status(), participation.summary());
    }

    private void writeGuideAsset(String root, JsonNode doc) throws Exception {
        writeGuideAsset(project, root, doc);
    }

    private void writeGuideAsset(Path projectRoot, String root, JsonNode doc) throws Exception {
        mapper.writeValue(
                Files.createDirectories(projectRoot.resolve("assets").resolve(root))
                        .resolve("asset.json")
                        .toFile(),
                doc);
    }

    private void buildGuide(SmallAssetProject fixture, String source) throws Exception {
        Files.writeString(
                fixture.root.resolve("src/main.pbs"), source + "\n[Frame] fn frame() -> void {}\n");
        var result = fixture.build();
        assertTrue(result.success(), result::toString);
    }

    @Test
    void compileTwoInstancesAndRebuildAfterEditingOne() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            verifyCartridge(fixture);
        }
    }

    @Test
    void resolvesIntegerDefaultsAndStableSerializedKeys() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            var source = project.resolve("src/main.pbs");
            Files.writeString(
                    source,
                    """
                    [Behaviour(name="Lamp")]
                    rom LampDef { [Stepper] [Range(min=-2,max=60)] [Field(name="ticks")] period: int = 30; }
                    [Frame] fn frame() -> void { let current = @@assets.data.lamp.period; }
                    """);
            String uuid = UUID.randomUUID().toString();
            writeRomManifest("lamp", uuid, "LampDef", mapper.createObjectNode());
            var workspace = fixture.packer.workspaceService();
            var context = new PackerProjectContext("main", project);
            var asset = AssetReference.forRelativeAssetRoot("lamp");
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    workspace.registerAsset(new RegisterAssetRequest(context, asset)).status());
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    workspace
                            .updateAssetBuildParticipation(
                                    new UpdateAssetBuildParticipationRequest(context, asset, true))
                            .status());
            var initial = buildRomBytes(fixture);
            writeRomManifest("lamp", uuid, "LampDef", mapper.createObjectNode().put("ticks", 30));
            assertArrayEquals(initial, buildRomBytes(fixture));
            writeRomManifest("lamp", uuid, "LampDef", mapper.createObjectNode().put("ticks", 0));
            assertFalse(Arrays.equals(initial, buildRomBytes(fixture)));
            writeRomManifest("lamp", uuid, "LampDef", mapper.createObjectNode().put("ticks", 61));
            assertFalse(fixture.build().success());
            writeRomManifest("lamp", uuid, "LampDef", mapper.createObjectNode().put("period", 30));
            assertFalse(fixture.build().success());
            Files.writeString(source, Files.readString(source).replace("= 30", "= -3"));
            var invalid = fixture.build();
            assertFalse(invalid.success());
            assertTrue(invalid.toString().contains("LampDef.period"), invalid::toString);
        }
    }

    @Test
    void romTableValidatesTargetModelsAndResolvesLookupAliases() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            var models = Files.createDirectories(project.resolve("src/models"));
            Files.writeString(models.resolve("mod.barrel"), "pub rom Shield; pub rom Pulse;");
            Files.writeString(
                    models.resolve("defs.pbs"), "rom Shield { hp: int } rom Pulse { ticks: int }");
            Files.writeString(
                    project.resolve("src/main.pbs"),
                    """
                    import { Shield as Guard, Pulse } from @capacityfixture:models;
                    rom Owner { configs: rom_table }
                    [Frame] fn frame() -> void {
                        if let shield = assets.owner.configs[Guard] { let hp = shield.hp; }
                        if let pulse = assets.owner.configs[Pulse] { let ticks = pulse.ticks; }
                    }
                    """);
            var shield = UUID.randomUUID().toString();
            var pulse = UUID.randomUUID().toString();
            var owner = UUID.randomUUID().toString();
            writeRomManifest("shield", shield, "Shield", mapper.createObjectNode().put("hp", 12));
            writeRomManifest("pulse", pulse, "Pulse", mapper.createObjectNode().put("ticks", 4));
            var fields = mapper.createObjectNode();
            var entries = fields.putObject("configs");
            entries.putObject("Shield").put("asset_uuid", shield);
            entries.putObject("Pulse").put("asset_uuid", pulse);
            writeRomManifest("owner", owner, "Owner", fields);
            var workspace = fixture.packer.workspaceService();
            var context = new PackerProjectContext("main", project);
            for (var name : List.of("owner", "shield", "pulse")) {
                var asset = AssetReference.forRelativeAssetRoot(name);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        workspace.registerAsset(new RegisterAssetRequest(context, asset)).status());
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        workspace
                                .updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, asset, true))
                                .status());
            }
            var valid = fixture.build();
            assertTrue(valid.success(), valid.toString());
            entries.putObject("Shield").put("asset_uuid", pulse);
            writeRomManifest("owner", owner, "Owner", fields);
            var invalid = fixture.build();
            assertFalse(invalid.success());
            assertTrue(
                    invalid.toString().contains("expected ROM Shield, found Pulse"),
                    invalid.toString());
        }
    }

    @Test
    void compileRomReferenceMapCartridges() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            var models = Files.createDirectories(project.resolve("src/models"));
            Files.writeString(models.resolve("mod.barrel"), "pub rom Enemy; pub rom NPC;");
            Files.writeString(
                    models.resolve("enemy.pbs"), "rom Enemy { hp: int } rom NPC { mood: int }");
            var encounters = Files.createDirectories(project.resolve("src/encounters"));
            Files.writeString(encounters.resolve("mod.barrel"), "pub rom Encounter;");
            Files.writeString(
                    encounters.resolve("encounter.pbs"),
                    """
                    import { Enemy as Beast } from @capacityfixture:models;
                    rom Encounter { enemies: rom_map<str, Beast>; reward: int }
                    """);
            String program =
                    """
                    import { Enemy, NPC as Beast } from @capacityfixture:models;
                    import { Encounter } from @capacityfixture:encounters;
                    declare global table: rom_map<str, Enemy> = assets.encounters.forest.enemies;
                    declare global held: Enemy = assets.enemies.boss;
                    declare global ramKey: str = "";
                    fn makeKey(prefix: str) -> str { return prefix + "try"; }
                    fn entries(e: Encounter) -> rom_map<str, Enemy> { return e.enemies; }
                    fn lookup(t: rom_map<str, Enemy>, key: str) -> optional Enemy { return t[key]; }
                    fn sentry() -> Enemy { return lookup(entries(assets.encounters.forest), ramKey) else assets.enemies.boss; }
                    fn direct() -> optional Enemy { return assets.encounters.forest.enemies["backup"]; }
                    fn backup() -> Enemy { return direct() else assets.enemies.boss; }
                    fn boss() -> Enemy { return table["boss"] else held; }
                    fn sentryHp() -> int { return sentry().hp; }
                    fn backupHp() -> int { return backup().hp; }
                    fn bossHp() -> int { return boss().hp; }
                    fn heldHp() -> int { return held.hp; }
                    fn missing() -> bool { return table["missing"].hasNone(); }
                    fn empty() -> bool { return assets.encounters.empty.enemies["sentry"].hasNone(); }
                    fn present() -> bool { return lookup(table, ramKey).hasSome(); }
                    fn reward() -> int { return assets.encounters.forest.reward; }
                    [Frame] fn frame() -> void { ramKey = makeKey("sen"); held = sentry(); }
                    """;
            var main = project.resolve("src/main.pbs");
            Files.writeString(main, program);
            String wolfId = UUID.randomUUID().toString();
            String bossId = UUID.randomUUID().toString();
            String forestId = UUID.randomUUID().toString();
            var group = mapper.createObjectNode().put("reward", 9);
            var entries = group.putObject("enemies");
            entries.putObject("sentry").put("asset_uuid", wolfId);
            entries.putObject("backup").put("asset_uuid", wolfId);
            entries.putObject("boss").put("asset_uuid", bossId);
            writeRomManifest("encounters/forest", forestId, "Encounter", group);
            var emptyGroup = mapper.createObjectNode().put("reward", 0);
            emptyGroup.putObject("enemies");
            writeRomManifest(
                    "encounters/empty", UUID.randomUUID().toString(), "Encounter", emptyGroup);
            var unused =
                    writeRomManifest(
                            "encounters/unused",
                            UUID.randomUUID().toString(),
                            "Encounter",
                            emptyGroup);
            writeRomManifest(
                    "enemies/wolf", wolfId, "Enemy", mapper.createObjectNode().put("hp", 12));
            writeRomManifest(
                    "enemies/boss", bossId, "Enemy", mapper.createObjectNode().put("hp", 53));
            var context = new PackerProjectContext("main", project);
            var packer = fixture.packer.workspaceService();
            for (var root :
                    List.of(
                            "encounters/forest",
                            "encounters/empty",
                            "encounters/unused",
                            "enemies/wolf",
                            "enemies/boss")) {
                var ref = AssetReference.forRelativeAssetRoot(root);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.registerAsset(new RegisterAssetRequest(context, ref)).status());
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, ref, true))
                                .status());
            }
            var fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            var original = buildRomBytes(fixture);
            Files.write(fixtures.resolve("roles-12.pbx"), original);
            entries.removeAll();
            entries.putObject("boss").put("asset_uuid", bossId);
            entries.putObject("backup").put("asset_uuid", wolfId);
            entries.putObject("sentry").put("asset_uuid", wolfId);
            writeRomManifest("encounters/forest", forestId, "Encounter", group);
            assertArrayEquals(original, buildRomBytes(fixture));
            var moved =
                    packer.moveAsset(
                            new MoveAssetRequest(
                                    context,
                                    AssetReference.forRelativeAssetRoot("enemies/wolf"),
                                    "enemies/grey_wolf"));
            assertEquals(PackerOperationStatus.SUCCESS, moved.status(), moved::toString);
            assertArrayEquals(original, buildRomBytes(fixture));
            var wolf = project.resolve("assets/enemies/grey_wolf/asset.json").toFile();
            var edited = mapper.readTree(wolf);
            ((ObjectNode) edited.path("values")).put("hp", 17);
            mapper.writeValue(wolf, edited);
            Files.write(fixtures.resolve("roles-17.pbx"), buildRomBytes(fixture));

            String consumers =
                    "fn numbers(v: rom_map<str, int>) -> void {} fn npcs(v: rom_map<str, Beast>) -> void {}";
            Files.writeString(main, program + consumers);
            assertTrue(fixture.build().success());
            for (var statement :
                    List.of(
                            "numbers(table);",
                            "npcs(table);",
                            "table[\"backup\"] = held;",
                            "let value = table[1];",
                            "let t = new rom_map<str, Enemy>();")) {
                Files.writeString(
                        main, program + consumers + "fn invalid() -> void { " + statement + " }");
                assertFalse(fixture.build().success(), statement);
            }
            for (var type :
                    List.of("rom_map<str, bool>", "rom_map<str, Missing>", "rom_map<int, Enemy>")) {
                Files.writeString(main, program + "fn invalid(v: " + type + ") -> void {}");
                assertFalse(fixture.build().success(), type);
            }
            Files.writeString(main, program);
            var saved = Files.readString(unused);
            var bad = mapper.readTree(saved);
            var bindings = (ObjectNode) bad.path("values").path("enemies");
            for (String reason :
                    List.of(
                            "requires an object",
                            "invalid UUID",
                            "unknown target",
                            "expected ROM Enemy")) {
                if (reason.equals("requires an object")) bindings.putNull("scout");
                else
                    bindings.putObject("scout")
                            .put(
                                    "asset_uuid",
                                    switch (reason) {
                                        case "invalid UUID" -> "invalid";
                                        case "unknown target" -> UUID.randomUUID().toString();
                                        default -> forestId;
                                    });
                mapper.writeValue(unused.toFile(), bad);
                var rejected = fixture.build();
                assertFalse(rejected.success());
                assertTrue(
                        rejected.issues().stream()
                                .anyMatch(i ->
                                        i.message()
                                                        .contains(
                                                                "assets.data.encounters.unused.enemies[scout]")
                                                && i.message().contains(reason)),
                        rejected::toString);
            }
            bindings.putObject("scout").put("asset_uuid", wolfId);
            String literal = mapper.writeValueAsString(bad);
            String duplicate =
                    literal.replace("\"scout\":", "\"scout\":{},\"sc" + "\\" + "u006fut\":");
            Files.writeString(unused, duplicate);
            var repeated = fixture.build();
            assertFalse(repeated.success());
            assertTrue(
                    repeated.issues().stream()
                            .anyMatch(i ->
                                    i.message().contains("unused")
                                            && i.message().contains("scout")
                                            && i.message().contains("enemies")),
                    repeated::toString);
            Files.writeString(unused, saved);
            var index = project.resolve("assets/.prometeu/index.json");
            var savedIndex = Files.readString(index);
            var ambiguousIndex = mapper.readTree(savedIndex);
            for (var row : ambiguousIndex.path("assets"))
                if (row.path("root").asText().equals("encounters/unused"))
                    ((ObjectNode) row).put("asset_uuid", bossId);
            mapper.writeValue(index.toFile(), ambiguousIndex);
            var ambiguous = fixture.build();
            assertTrue(
                    ambiguous.issues().stream()
                            .anyMatch(i ->
                                    i.message()
                                                    .contains(
                                                            "assets.data.encounters.forest.enemies[boss]")
                                            && i.message().contains("ambiguous target")),
                    ambiguous::toString);
            Files.writeString(index, savedIndex);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    packer.updateAssetBuildParticipation(
                                    new UpdateAssetBuildParticipationRequest(
                                            context,
                                            AssetReference.forRelativeAssetRoot(
                                                    "enemies/grey_wolf"),
                                            false))
                            .status());
            var excluded = fixture.build();
            assertTrue(
                    excluded.issues().stream()
                            .anyMatch(i ->
                                    i.message()
                                                    .contains(
                                                            "assets.data.encounters.forest.enemies[backup]")
                                            && i.message().contains("excluded")),
                    excluded::toString);
        }
    }

    @Test
    void compileRomReferenceArrayCartridges() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            var models = Files.createDirectories(project.resolve("src/models"));
            Files.writeString(models.resolve("mod.barrel"), "pub rom Enemy; pub rom NPC;");
            Files.writeString(
                    models.resolve("enemy.pbs"), "rom Enemy { hp: int } rom NPC { mood: int }");
            var encounters = Files.createDirectories(project.resolve("src/encounters"));
            Files.writeString(encounters.resolve("mod.barrel"), "pub rom Encounter;");
            Files.writeString(
                    encounters.resolve("encounter.pbs"),
                    """
                    import { Enemy as Beast } from @capacityfixture:models;
                    rom Encounter { enemies: rom_array<Beast>; reward: int }
                    """);
            String program =
                    """
                    import { Enemy, NPC as Beast } from @capacityfixture:models;
                    import { Encounter } from @capacityfixture:encounters;
                    declare global troop: rom_array<Enemy> = assets.encounters.forest.enemies;
                    declare global held: Enemy = assets.enemies.boss;
                    fn members(e: Encounter) -> rom_array<Enemy> { return e.enemies; }
                    fn pick(list: rom_array<Enemy>, i: int) -> Enemy { return list[i]; }
                    fn firstEnemy() -> Enemy { return troop[0]; }
                    fn secondEnemy() -> Enemy { return troop[1]; }
                    fn lastEnemy() -> Enemy { return troop[2]; }
                    fn first() -> int { return assets.encounters.forest.enemies[0].hp; }
                    fn second() -> int { return pick(members(assets.encounters.forest), 1).hp; }
                    fn last() -> int { return troop[troop.length - (1 as long)].hp; }
                    fn retained() -> int { return held.hp; }
                    fn count() -> long { return troop.length; }
                    fn emptyLength() -> long { return assets.encounters.empty.enemies.length; }
                    fn emptyRead() -> int { return assets.encounters.empty.enemies[0].hp; }
                    fn beforeStart() -> int { return troop[-1].hp; }
                    fn pastEnd() -> int { return troop[troop.length].hp; }
                    fn reward() -> int { return assets.encounters.forest.reward; }
                    [Frame] fn frame() -> void { held = troop[1]; }
                    """;
            var main = project.resolve("src/main.pbs");
            Files.writeString(main, program);
            String wolfId = UUID.randomUUID().toString();
            String bossId = UUID.randomUUID().toString();
            var group = mapper.createObjectNode().put("reward", 9);
            var entries = group.putArray("enemies");
            for (String id : List.of(wolfId, wolfId, bossId))
                entries.addObject().put("asset_uuid", id);
            var empty = mapper.createObjectNode().put("reward", 0);
            empty.putArray("enemies");
            var forestId = UUID.randomUUID().toString();
            writeRomManifest("encounters/forest", forestId, "Encounter", group);
            writeRomManifest("encounters/empty", UUID.randomUUID().toString(), "Encounter", empty);
            var unused =
                    writeRomManifest(
                            "encounters/unused", UUID.randomUUID().toString(), "Encounter", empty);
            writeRomManifest(
                    "enemies/wolf", wolfId, "Enemy", mapper.createObjectNode().put("hp", 12));
            writeRomManifest(
                    "enemies/boss", bossId, "Enemy", mapper.createObjectNode().put("hp", 53));
            var context = new PackerProjectContext("main", project);
            var packer = fixture.packer.workspaceService();
            for (var root :
                    List.of(
                            "encounters/forest",
                            "encounters/empty",
                            "encounters/unused",
                            "enemies/wolf",
                            "enemies/boss")) {
                var ref = AssetReference.forRelativeAssetRoot(root);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.registerAsset(new RegisterAssetRequest(context, ref)).status());
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, ref, true))
                                .status());
            }
            var fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            var original = buildRomBytes(fixture);
            Files.write(fixtures.resolve("troop-12.pbx"), original);
            var moved =
                    packer.moveAsset(
                            new MoveAssetRequest(
                                    context,
                                    AssetReference.forRelativeAssetRoot("enemies/wolf"),
                                    "enemies/grey_wolf"));
            assertEquals(PackerOperationStatus.SUCCESS, moved.status(), moved::toString);
            assertArrayEquals(original, buildRomBytes(fixture));
            var wolf = project.resolve("assets/enemies/grey_wolf/asset.json").toFile();
            var edited = mapper.readTree(wolf);
            ((ObjectNode) edited.path("values")).put("hp", 17);
            mapper.writeValue(wolf, edited);
            Files.write(fixtures.resolve("troop-17.pbx"), buildRomBytes(fixture));

            var consumers =
                    "fn takeInts(v: rom_array<int>) -> void {} "
                            + "fn takeNpcs(v: rom_array<Beast>) -> void {} fn takeRam(v: array<Enemy>) -> void {} ";
            Files.writeString(main, program + consumers);
            var control = fixture.build();
            assertTrue(control.success(), control::toString);
            for (String statement :
                    new String[] {
                        "troop[0] = held;",
                        "takeInts(troop);",
                        "takeNpcs(troop);",
                        "let xs = new rom_array<Enemy>(1);",
                        "takeRam(troop);"
                    }) {
                Files.writeString(
                        main, program + consumers + "fn invalid() -> void { " + statement + " }");
                assertFalse(fixture.build().success(), statement);
            }
            for (String unsupported : List.of("bool", "str", "Missing", "rom_array<int>")) {
                Files.writeString(
                        main, program + "fn invalid(v: rom_array<" + unsupported + ">) -> void {}");
                var rejected = fixture.build();
                assertFalse(rejected.success(), unsupported);
                assertTrue(
                        rejected.issues().stream()
                                .anyMatch(i -> i.message().contains("ROM array elements")),
                        rejected::toString);
            }
            Files.writeString(main, program);
            var invalid = mapper.readTree(unused.toFile());
            var list = ((ObjectNode) invalid.path("values")).putArray("enemies");
            list.addObject().put("asset_uuid", wolfId);
            list.addNull();
            for (String cause :
                    List.of(
                            "requires an object",
                            "invalid UUID",
                            "unknown target",
                            "expected ROM Enemy")) {
                if (!cause.equals("requires an object"))
                    list.set(
                            1,
                            mapper.createObjectNode()
                                    .put(
                                            "asset_uuid",
                                            switch (cause) {
                                                case "invalid UUID" -> "invalid";
                                                case "unknown target" ->
                                                        UUID.randomUUID().toString();
                                                default -> forestId;
                                            }));
                mapper.writeValue(unused.toFile(), invalid);
                var rejected = fixture.build();
                assertFalse(rejected.success());
                assertTrue(
                        rejected.issues().stream()
                                .anyMatch(i ->
                                        i.message()
                                                        .contains(
                                                                "assets.data.encounters.unused.enemies[1]")
                                                && i.message().contains(cause)),
                        rejected::toString);
            }
            list.removeAll();
            mapper.writeValue(unused.toFile(), invalid);
            var index = project.resolve("assets/.prometeu/index.json");
            var savedIndex = Files.readString(index);
            var duplicate = mapper.readTree(savedIndex);
            for (var row : duplicate.path("assets"))
                if (row.path("root").asText().equals("encounters/unused"))
                    ((ObjectNode) row).put("asset_uuid", bossId);
            mapper.writeValue(index.toFile(), duplicate);
            var ambiguous = fixture.build();
            assertTrue(
                    ambiguous.issues().stream()
                            .anyMatch(i ->
                                    i.message().contains("assets.data.encounters.forest.enemies[2]")
                                            && i.message().contains("ambiguous target")),
                    ambiguous::toString);
            Files.writeString(index, savedIndex);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    packer.updateAssetBuildParticipation(
                                    new UpdateAssetBuildParticipationRequest(
                                            context,
                                            AssetReference.forRelativeAssetRoot(
                                                    "enemies/grey_wolf"),
                                            false))
                            .status());
            var excluded = fixture.build();
            assertTrue(
                    excluded.issues().stream()
                            .anyMatch(i ->
                                    i.message().contains("assets.data.encounters.forest.enemies[0]")
                                            && i.message().contains("excluded")),
                    excluded::toString);
        }
    }

    private Path writeRomManifest(String root, String uuid, String model, JsonNode values)
            throws Exception {
        var doc =
                mapper.createObjectNode()
                        .put("schema_version", 1)
                        .put("asset_uuid", uuid)
                        .put("name", root.substring(root.lastIndexOf('/') + 1))
                        .put("type", "rom")
                        .put("model", model);
        doc.set("values", values);
        var file = Files.createDirectories(project.resolve("assets/" + root)).resolve("asset.json");
        mapper.writeValue(file.toFile(), doc);
        return file;
    }

    private byte[] buildRomBytes(SmallAssetProject fixture) throws Exception {
        var result = fixture.build();
        assertTrue(result.success(), result::toString);
        return Files.readAllBytes(result.manifestPath().resolveSibling("program.pbx"));
    }

    @Test
    void compileRomReferenceCartridges() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            var enemies = Files.createDirectories(project.resolve("src/enemies"));
            Files.writeString(enemies.resolve("mod.barrel"), "pub rom Enemy; pub rom Decoy;");
            Files.writeString(
                    enemies.resolve("enemy.pbs"), "rom Enemy { hp: int } rom Decoy { other: int }");
            var encounters = Files.createDirectories(project.resolve("src/encounters"));
            Files.writeString(encounters.resolve("mod.barrel"), "pub rom Encounter;");
            Files.writeString(
                    encounters.resolve("encounter.pbs"),
                    """
                    import { Enemy as Beast } from @capacityfixture:enemies;
                    rom Encounter { difficulty: int; enemy: Beast }
                    """);
            Files.writeString(
                    project.resolve("src/main.pbs"),
                    """
                    import { Encounter } from @capacityfixture:encounters;
                    import { Enemy, Decoy as Beast } from @capacityfixture:enemies;
                    declare global held: Enemy = assets.encounters.forest.enemy;
                    fn enemyOf(encounter: Encounter) -> Enemy { return encounter.enemy; }
                    fn decoyValue(other: Beast) -> int { return other.other; }
                    fn forestHp() -> int { return assets.encounters.forest.enemy.hp; }
                    fn caveHp() -> int { return enemyOf(assets.encounters.cave).hp; }
                    fn heldHp() -> int { return held.hp; }
                    [Frame] fn frame() -> void {}
                    """);
            String wolfId = UUID.randomUUID().toString();
            var roots =
                    List.of(
                            "encounters/forest",
                            "encounters/cave",
                            "encounters/unused",
                            "enemies/wolf");
            var docs = new ArrayList<ObjectNode>();
            for (var root : roots) {
                boolean wolf = root.equals("enemies/wolf");
                var doc =
                        mapper.createObjectNode()
                                .put("schema_version", 1)
                                .put("asset_uuid", wolf ? wolfId : UUID.randomUUID().toString())
                                .put("name", root.substring(root.indexOf('/') + 1))
                                .put("type", "rom")
                                .put("model", wolf ? "Enemy" : "Encounter");
                var values = doc.putObject("values");
                if (wolf) values.put("hp", 12);
                else values.put("difficulty", 1).putObject("enemy").put("asset_uuid", wolfId);
                docs.add(doc);
                mapper.writeValue(
                        Files.createDirectories(project.resolve("assets/" + root))
                                .resolve("asset.json")
                                .toFile(),
                        doc);
            }
            var context = new PackerProjectContext("main", project);
            var packer = fixture.packer.workspaceService();
            for (var root : roots) {
                var ref = AssetReference.forRelativeAssetRoot(root);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.registerAsset(new RegisterAssetRequest(context, ref)).status());
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, ref, true))
                                .status());
            }
            var fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            var source = project.resolve("assets/encounters/forest/asset.json");
            var original = Files.readString(source);
            for (int hp : new int[] {12, 17}) {
                if (hp == 17) {
                    var moved =
                            packer.moveAsset(
                                    new MoveAssetRequest(
                                            context,
                                            AssetReference.forRelativeAssetRoot("enemies/wolf"),
                                            "enemies/grey_wolf"));
                    assertEquals(PackerOperationStatus.SUCCESS, moved.status(), moved::toString);
                    var afterMove = fixture.build();
                    assertTrue(afterMove.success(), afterMove::toString);
                    assertArrayEquals(
                            Files.readAllBytes(fixtures.resolve("encounter-12.pbx")),
                            Files.readAllBytes(
                                    afterMove.manifestPath().resolveSibling("program.pbx")));
                    var path = project.resolve("assets/enemies/grey_wolf/asset.json");
                    var doc = (ObjectNode) mapper.readTree(path.toFile());
                    assertEquals(wolfId, doc.path("asset_uuid").asText());
                    ((ObjectNode) doc.path("values")).put("hp", hp);
                    mapper.writeValue(path.toFile(), doc);
                }
                var build = fixture.build();
                assertTrue(build.success(), build::toString);
                assertEquals(original, Files.readString(source));
                Files.copy(
                        build.manifestPath().resolveSibling("program.pbx"),
                        fixtures.resolve("encounter-" + hp + ".pbx"),
                        StandardCopyOption.REPLACE_EXISTING);
            }

            var registry = project.resolve("assets/.prometeu/index.json");
            String originalIndex = Files.readString(registry);
            var ambiguousIndex = mapper.readTree(originalIndex);
            for (var entry : ambiguousIndex.path("assets")) {
                if (entry.path("root").asText().equals("encounters/unused")) {
                    ((ObjectNode) entry).put("asset_uuid", wolfId);
                }
            }
            mapper.writeValue(registry.toFile(), ambiguousIndex);
            var ambiguous = fixture.build();
            assertFalse(ambiguous.success());
            assertTrue(
                    ambiguous.issues().stream()
                            .anyMatch(i ->
                                    i.message().contains("ambiguous target")
                                            && i.message().contains("assets.data.encounters.")
                                            && i.message().contains(wolfId)),
                    ambiguous::toString);
            Files.writeString(registry, originalIndex);
            var unused = project.resolve("assets/encounters/unused/asset.json");
            var doc = docs.get(2);
            var values = (ObjectNode) doc.path("values");
            for (var bad :
                    List.of(
                            "missing",
                            "null",
                            "malformed",
                            "invalid UUID",
                            "unknown target",
                            "expected ROM Enemy")) {
                switch (bad) {
                    case "missing" -> values.remove("enemy");
                    case "null" -> values.putNull("enemy");
                    case "malformed" -> values.put("enemy", wolfId);
                    case "invalid UUID" -> values.putObject("enemy").put("asset_uuid", "1-2-3-4-5");
                    case "unknown target" ->
                            values.putObject("enemy")
                                    .put("asset_uuid", UUID.randomUUID().toString());
                    default ->
                            values.putObject("enemy")
                                    .put("asset_uuid", docs.getFirst().path("asset_uuid").asText());
                }
                mapper.writeValue(unused.toFile(), doc);
                var result = fixture.build();
                assertFalse(result.success());
                var cause =
                        switch (bad) {
                            case "missing", "null", "malformed" -> "requires an object";
                            default -> bad;
                        };
                assertTrue(
                        result.issues().stream()
                                .anyMatch(i ->
                                        i.message().contains("assets.data.encounters.unused.enemy")
                                                && i.message().contains(cause)),
                        result::toString);
            }
            values.putObject("enemy").put("asset_uuid", wolfId);
            mapper.writeValue(unused.toFile(), doc);
            var wolf = AssetReference.forRelativeAssetRoot("enemies/grey_wolf");
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    packer.updateAssetBuildParticipation(
                                    new UpdateAssetBuildParticipationRequest(context, wolf, false))
                            .status());
            Files.delete(project.resolve("assets/enemies/grey_wolf/asset.json"));
            var excluded = fixture.build();
            assertFalse(excluded.success());
            assertTrue(
                    excluded.issues().stream()
                            .anyMatch(i ->
                                    i.message().contains("target excluded")
                                            && i.message().contains(wolfId)),
                    excluded::toString);
        }
    }

    @Test
    void compileRomMapCartridges() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            Files.writeString(
                    project.resolve("src/main.pbs"),
                    """
                    rom Enemy { resistances: rom_map<str, int>; label: str }
                    declare global table: rom_map<str, int> = assets.enemies.wolf.resistances;
                    fn retain() -> rom_map<str, int> { return table; }
                    fn lookup(data: rom_map<str, int>, key: str) -> optional int { return data[key]; }
                    fn makeKey(prefix: str) -> str { return prefix + "ce"; }
                    declare global iceKey: str = "";
                    fn ice() -> int { return lookup(retain(), iceKey) else 99; }
                    fn fire() -> int { return assets.enemies.wolf.resistances["fire"] else 99; }
                    fn wind() -> int { return table["wind"] else 99; }
                    fn emptyMap() -> int { return assets.enemies.bandit.resistances["ice"] else 99; }
                    fn emptyKey() -> int { return table[""] else 99; }
                    fn bmp() -> int { return table[""] else 99; }
                    fn supplementary() -> int { return table["𐀀"] else 99; }
                    fn label() -> str { return assets.enemies.wolf.label; }
                    [Frame] fn frame() -> void { iceKey = makeKey("i"); }
                    """);
            var context = new PackerProjectContext("main", project);
            var packer = fixture.packer.workspaceService();
            for (String name : new String[] {"wolf", "bandit", "unused"}) {
                var root = "enemies/" + name;
                var doc =
                        mapper.createObjectNode()
                                .put("schema_version", 1)
                                .put("asset_uuid", UUID.randomUUID().toString())
                                .put("name", name)
                                .put("type", "rom")
                                .put("model", "Enemy");
                var values = doc.putObject("values").put("label", name);
                values.putObject("resistances");
                mapper.writeValue(
                        Files.createDirectories(project.resolve("assets/" + root))
                                .resolve("asset.json")
                                .toFile(),
                        doc);
            }
            for (String name : new String[] {"wolf", "bandit", "unused"}) {
                var ref = AssetReference.forRelativeAssetRoot("enemies/" + name);
                var registration = packer.registerAsset(new RegisterAssetRequest(context, ref));
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        registration.status(),
                        registration::toString);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, ref, true))
                                .status());
            }
            var manifest = project.resolve("assets/enemies/wolf/asset.json").toFile();
            var doc = (ObjectNode) mapper.readTree(manifest);
            var values = (ObjectNode) doc.get("values");
            var fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            var entries = values.putObject("resistances");
            entries.put("𐀀", 5).put("", 4).put("fire", 0).put("", 3);
            for (int ice : new int[] {-3, -7}) {
                entries.put("ice", ice);
                mapper.writeValue(manifest, doc);
                var result = fixture.build();
                assertTrue(result.success(), result::toString);
                var cartridge =
                        Files.readAllBytes(result.manifestPath().resolveSibling("program.pbx"));
                Files.write(fixtures.resolve("resist" + ice + ".pbx"), cartridge);
            }
            values.putObject("resistances")
                    .put("ice", -7)
                    .put("", 3)
                    .put("fire", 0)
                    .put("", 4)
                    .put("𐀀", 5);
            mapper.writeValue(manifest, doc);
            var reordered = fixture.build();
            assertTrue(reordered.success(), reordered::toString);
            assertArrayEquals(
                    Files.readAllBytes(fixtures.resolve("resist-7.pbx")),
                    Files.readAllBytes(reordered.manifestPath().resolveSibling("program.pbx")));

            var unused = project.resolve("assets/enemies/unused/asset.json");
            var original = Files.readString(unused);
            for (String bad : new String[] {"null", "1.25", "\"0\"", "2147483648"}) {
                Files.writeString(
                        unused,
                        original.replace(
                                "\"resistances\":{}", "\"resistances\":{\"ice\":" + bad + "}"));
                var failed = fixture.build();
                assertFalse(failed.success());
                assertTrue(
                        failed.toString().contains("assets.data.enemies.unused.resistances[ice]"),
                        failed::toString);
            }
            for (String key : new String[] {"ice", "\\" + "u0069ce"}) {
                Files.writeString(
                        unused,
                        original.replace(
                                "\"resistances\":{}",
                                "\"resistances\":{\"ice\":0,\"" + key + "\":1}"));
                var failed = fixture.build();
                assertFalse(failed.success());
                assertTrue(
                        failed.issues().stream()
                                .anyMatch(issue ->
                                        issue.code().equals("E_ROM_ASSET_FIELD")
                                                && issue.message().contains("unused")
                                                && issue.message().contains("resistances")
                                                && issue.message().contains("ice")),
                        failed::toString);
            }
        }
    }

    @Test
    void compileRomArrayCartridges() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            Files.writeString(
                    project.resolve("src/main.pbs"),
                    """
                    rom Enemy { damageByLevel: rom_array<int>; hp: int; extra: rom_array<int>; name: str }
                    declare global levels: rom_array<int> = assets.enemies.wolf.damageByLevel;
                    fn damage(values: rom_array<int>, i: int) -> int { return values[i]; }
                    fn retained() -> rom_array<int> { return levels; }
                    fn direct() -> int { return assets.enemies.wolf.damageByLevel[1]; }
                    fn throughCall() -> int { return damage(retained(), 1); }
                    fn first() -> int { return levels[0]; }
                    fn last() -> int { return levels[levels.length - (1 as long)]; }
                    fn count() -> long { return levels.length; }
                    fn zero() -> int { return assets.enemies.bandit.extra[0]; }
                    fn negative() -> int { return assets.enemies.bandit.extra[1]; }
                    fn emptyLength() -> long { return assets.enemies.wolf.extra.length; }
                    fn emptyRead() -> int { return assets.enemies.wolf.extra[0]; }
                    fn pastEnd() -> int { return levels[levels.length]; }
                    fn beforeStart() -> int { return damage(levels, -1); }
                    fn health() -> int { return assets.enemies.wolf.hp; }
                    fn label() -> str { return assets.enemies.bandit.name; }
                    [Frame] fn frame() -> void {}
                    """);
            var context = new PackerProjectContext("main", project);
            var packer = fixture.packer.workspaceService();
            for (String name : new String[] {"wolf", "bandit", "unused"}) {
                var root = "enemies/" + name;
                var doc =
                        mapper.createObjectNode()
                                .put("schema_version", 1)
                                .put("asset_uuid", UUID.randomUUID().toString())
                                .put("name", name)
                                .put("type", "rom")
                                .put("model", "Enemy");
                var values = doc.putObject("values").put("hp", 17).put("name", name);
                values.putArray("damageByLevel").add(3);
                var extra = values.putArray("extra");
                if ("bandit".equals(name)) extra.add(0).add(-9);
                mapper.writeValue(
                        Files.createDirectories(project.resolve("assets/" + root))
                                .resolve("asset.json")
                                .toFile(),
                        doc);
            }
            for (String name : new String[] {"wolf", "bandit", "unused"}) {
                var ref = AssetReference.forRelativeAssetRoot("enemies/" + name);
                var registration = packer.registerAsset(new RegisterAssetRequest(context, ref));
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        registration.status(),
                        registration::toString);
                assertEquals(
                        PackerOperationStatus.SUCCESS,
                        packer.updateAssetBuildParticipation(
                                        new UpdateAssetBuildParticipationRequest(
                                                context, ref, true))
                                .status());
            }
            var manifest = project.resolve("assets/enemies/wolf/asset.json").toFile();
            var doc = (ObjectNode) mapper.readTree(manifest);
            var values = (ObjectNode) doc.get("values");
            var fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            for (int middle : new int[] {8, 11}) {
                values.putArray("damageByLevel").add(3).add(middle).add(13);
                mapper.writeValue(manifest, doc);
                var build = fixture.build();
                assertTrue(build.success(), build::toString);
                Files.write(
                        fixtures.resolve("damage-" + middle + ".pbx"),
                        Files.readAllBytes(build.manifestPath().resolveSibling("program.pbx")));
            }
            for (String invalid : new String[] {"null", "1.5", "\"8\"", "2147483648"}) {
                values.set("damageByLevel", mapper.readTree("[3," + invalid + "]"));
                mapper.writeValue(manifest, doc);
                var failed = fixture.build();
                assertFalse(failed.success());
                assertTrue(
                        failed.toString().contains("assets.data.enemies.wolf.damageByLevel[1]"),
                        failed::toString);
            }
        }
    }

    @Test
    void includedUnreferencedAssetRequiresReadableManifest() throws Exception {
        try (var fixture = new SmallAssetProject(project)) {
            Files.writeString(project.resolve("src/enemy.pbs"), "rom Enemy { hp: int }");
            var manifest =
                    Files.createDirectories(project.resolve("assets/enemies/wolf"))
                            .resolve("asset.json");
            Files.writeString(
                    manifest,
                    """
                    {"schema_version":1,"asset_uuid":"f2c1a1e2-c278-46ad-9382-e3d15fc8acd3",
                     "name":"wolf","type":"rom","model":"Enemy","values":{"hp":12}}
                    """);
            var packer = fixture.packer.workspaceService();
            var context = new PackerProjectContext("main", project);
            var reference = AssetReference.forRelativeAssetRoot("enemies/wolf");
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    packer.registerAsset(new RegisterAssetRequest(context, reference)).status());
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    packer.updateAssetBuildParticipation(
                                    new UpdateAssetBuildParticipationRequest(
                                            context, reference, true))
                            .status());
            assertTrue(fixture.build().success());
            Files.delete(manifest);
            assertManifestFailure(fixture);
            Files.writeString(manifest, "{\"model\":");
            assertManifestFailure(fixture);
        }
    }

    private void assertManifestFailure(SmallAssetProject fixture) throws Exception {
        var failed = fixture.build();
        assertFalse(failed.success());
        assertTrue(
                failed.issues().stream()
                        .anyMatch(issue ->
                                issue.code().equals("E_ASSET_MANIFEST")
                                        && issue.message().contains("asset ID 1")
                                        && issue.message()
                                                .contains("assets/enemies/wolf/asset.json")),
                failed::toString);
    }

    private void verifyCartridge(SmallAssetProject fixture) throws Exception {
        var models = Files.createDirectories(project.resolve("src/models"));
        Files.writeString(models.resolve("mod.barrel"), "pub rom Enemy;");
        Files.writeString(
                models.resolve("enemy.pbs"),
                "rom Enemy { level: int; hp: int; name: str; note: str }");
        Files.writeString(
                project.resolve("src/main.pbs"),
                """
                import { Enemy as Beast } from @capacityfixture:models;
                declare global definition: Beast = assets.enemies.wolf;
                fn retainedHp() -> int { return readHp(definition); }
                declare global wolfHp: int = 0;
                declare global banditHp: int = 0;
                fn readHp(enemy: Beast) -> int { return enemy.hp; }
                fn wolfName() -> str { return assets.enemies.wolf.name; }
                fn readName(enemy: Beast) -> str { return enemy.name; }
                fn retainedName() -> str { return readName(definition); }
                fn otherName() -> str { return readName(assets.enemies.bandit); }
                fn sharedLiteral() -> str { return "Guará"; }
                fn emptyNote() -> str { return definition.note; }
                fn observedWolf() -> int { return wolfHp; }
                fn observedBandit() -> int { return banditHp; }
                [Frame] fn frame() -> void {
                    wolfHp = assets.enemies.wolf.hp;
                    let bandit = assets.enemies.bandit;
                    banditHp = readHp(bandit);
                }
                """);
        var packer = fixture.packer.workspaceService();
        var context = new PackerProjectContext("main", project);
        int id = 0;
        for (String name : new String[] {"wolf", "bandit", "unused"}) {
            var uuid = UUID.randomUUID().toString();
            var root = "enemies/" + name;
            id++;
            var doc =
                    mapper.createObjectNode()
                            .put("schema_version", 1)
                            .put("asset_uuid", uuid)
                            .put("name", name)
                            .put("type", "rom")
                            .put("model", "Enemy");
            doc.putObject("values")
                    .put("hp", id == 1 ? 12 : 30)
                    .put("level", -id)
                    .put("name", id == 1 ? "Lobo" : "Guará")
                    .put("note", "");
            mapper.writeValue(
                    Files.createDirectories(project.resolve("assets/" + root))
                            .resolve("asset.json")
                            .toFile(),
                    doc);
        }
        for (String name : new String[] {"wolf", "bandit", "unused"}) {
            var reference = AssetReference.forRelativeAssetRoot("enemies/" + name);
            var registration = packer.registerAsset(new RegisterAssetRequest(context, reference));
            assertEquals(
                    PackerOperationStatus.SUCCESS, registration.status(), registration.summary());
            var inclusion =
                    packer.updateAssetBuildParticipation(
                            new UpdateAssetBuildParticipationRequest(context, reference, true));
            assertEquals(PackerOperationStatus.SUCCESS, inclusion.status(), inclusion.summary());
        }
        var wolf = project.resolve("assets/enemies/wolf/asset.json");
        record Variant(int hp, String text, String file) {}
        for (var variant :
                List.of(
                        new Variant(12, "Lobo", "wolf-12"),
                        new Variant(17, "Lobo", "wolf-17"),
                        new Variant(17, "Lobo cinzento", "wolf-17-renamed"))) {
            int expected = variant.hp();
            var doc = (ObjectNode) mapper.readTree(wolf.toFile());
            ((ObjectNode) doc.get("values")).put("hp", expected).put("name", variant.text());
            mapper.writeValue(wolf.toFile(), doc);
            var build = fixture.build();
            assertTrue(build.success(), build.toString());
            var pbx = Files.readAllBytes(build.manifestPath().resolveSibling("program.pbx"));
            var bytes = ByteBuffer.wrap(pbx).order(ByteOrder.LITTLE_ENDIAN);
            int section = 32;
            while (section < 32 + bytes.getInt(8) * 12 && bytes.getInt(section) != 9) section += 12;
            assertTrue(section < 32 + bytes.getInt(8) * 12);
            var data =
                    bytes.slice(bytes.getInt(section + 4), bytes.getInt(section + 8))
                            .order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(3, data.getInt());
            for (int i = 0; i < 3; i++) {
                assertEquals(i + 1, data.getInt());
                assertEquals(i * 16, data.getInt());
                assertEquals(16, data.getInt());
            }
            for (int i = 1; i <= 3; i++) {
                assertEquals(-i, data.getInt());
                assertEquals(i == 1 ? expected : 30, data.getInt());
                assertTrue(data.getInt() >= 0);
                assertTrue(data.getInt() >= 0);
            }
            Path fixtures =
                    Files.createDirectories(
                            Path.of(
                                    System.getProperty(
                                            "pbs.romConformanceDirectory",
                                            "build/rom-conformance")));
            Files.write(fixtures.resolve(variant.file() + ".pbx"), pbx);
        }
        var invalid = (ObjectNode) mapper.readTree(wolf.toFile());
        var fields = (ObjectNode) invalid.get("values");
        fields.remove("name");
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt == 1) fields.put("name", 12);
            mapper.writeValue(wolf.toFile(), invalid);
            var badName = fixture.build();
            assertFalse(badName.success());
            assertTrue(
                    badName.toString().contains("assets.data.enemies.wolf.name"),
                    badName::toString);
        }
        fields.put("name", "Lobo").put("hp", 2147483648L);
        mapper.writeValue(wolf.toFile(), invalid);
        var rejected = fixture.build();
        assertFalse(rejected.success());
        assertTrue(rejected.toString().contains("assets.data.enemies.wolf.hp"));
    }
}
