package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.packer.PackerWorkspaceService.SoundLayer;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.ValidatePackWorkspaceRequest;
import p.packer.messages.assets.WavePcm;
import p.studio.api.assets.SoundBanks;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.shipper.StudioShipperService;
import p.studio.test.InstalledBackendPipeline;
import p.studio.test.PbxInspector;
import p.studio.utilities.logs.LogAggregator;

class SoundAssetPublicationTest {
    @TempDir Path project;

    private void copyFixture() throws Exception {
        SoundAssetFixture.copyTo(project);
    }

    @Test
    void compilesTheSameKickReferenceAfterReorderingItsBank() throws Exception {
        copyFixture();
        Files.writeString(
                project.resolve("src/main.pbs"),
                """
                declare global selected: int = 0;
                [Frame]
                fn frame() -> void {
                    selected = @@assets.sfx.storm_eagle/sound:kick;
                }
                """);
        assertEquals(List.of("3"), frameConstants());
        var json = new ObjectMapper();
        var file = project.resolve("assets/sfx/storm_eagle/bank.json");
        var context = new PackerProjectContext("pong", project);
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var uuid = service.soundBankHeaders(context).getFirst().uuid();
            var layers = service.soundLayers(context, uuid);
            var ids = layers.stream().map(SoundLayer::id).toList();
            var kick = layers.get(3);
            assertEquals("kick", kick.publicName());
            var reordered = new ArrayList<>(ids);
            reordered.addFirst(reordered.remove(3));
            service.reorderSoundSamples(context, uuid, ids, reordered);
            assertEquals(List.of("0"), frameConstants());
            var first = service.soundLayers(context, uuid).getFirst();
            assertEquals(kick.id(), first.id());
            assertEquals(kick.sourceId(), first.sourceId());
            var saved = Files.readAllBytes(file);
            assertThrows(
                    IllegalStateException.class,
                    () -> service.reorderSoundSamples(context, uuid, ids, ids));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            service.reorderSoundSamples(
                                    context, uuid, reordered, ids.subList(1, ids.size())));
            assertArrayEquals(saved, Files.readAllBytes(file));
            service.setSoundSampleIncluded(context, uuid, kick.id(), false);
            assertThrows(BuildException.class, this::frameConstants);
            service.setSoundSampleIncluded(context, uuid, kick.id(), true);
        }

        var source = project.resolve("src/main.pbs");
        Files.writeString(source, Files.readString(source).replace("/sound:kick", "/palette:kick"));
        var failure = assertThrows(BuildException.class, this::frameConstants);
        assertTrue(
                failure.getDiagnostics().stream()
                        .anyMatch(issue -> issue.getMessage().contains("palette:kick")));
    }

    private BuilderPipelineContext compile() {
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, project.toString()));
        InstalledBackendPipeline.create().compile(context, LogAggregator.empty());
        return context;
    }

    private List<String> frameConstants() {
        return compile().irBackend.getExecutableFunctions().stream()
                .filter(function -> "frame".equals(function.callableName()))
                .flatMap(function -> function.instructions().stream())
                .filter(instruction ->
                        instruction.kind() == IRBackendExecutableFunction.InstructionKind.PUSH_I32)
                .map(instruction -> instruction.label())
                .toList();
    }

    @Test
    void limitsOnlyPublishedDecodedSoundBytesAndKeepsExcludedSamplesInTheDraft() throws Exception {
        copyFixture();
        var json = new ObjectMapper();
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var context = new PackerProjectContext(game.name(), project);
        var bankFile = project.resolve("assets/sfx/storm_eagle/bank.json");
        var doc = (ObjectNode) json.readTree(bankFile.toFile());
        doc.put("name", "áudio!!");
        json.writeValue(bankFile.toFile(), doc);
        long limit = SoundBanks.MAX_DECODED_BYTES;
        try (var packer = Packer.bootstrap(json, event -> {});
                var workers = Executors.newSingleThreadExecutor()) {
            var service = packer.workspaceService();
            var id = service.soundBankHeaders(context).getFirst().uuid();
            var initial = service.soundContents(context, id);
            var first = initial.layers().getFirst();
            var wave = project.resolve(first.path());
            int atLimit =
                    Math.toIntExact(limit - initial.decodedBytes() + WavePcm.decodedBytes(wave));
            SoundAssetFixture.writeMonoPcm16(wave, atLimit);
            assertEquals(limit, service.soundContents(context, id).decodedBytes());
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    service,
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(InstalledNativePacker.create(service, json))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var accepted =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(accepted.success(), accepted.diagnostics().toString());
            var table =
                    json.readTree(accepted.manifestPath().toFile()).required("asset_table").get(0);
            assertEquals(limit, table.required("decoded_size").asLong());
            SoundAssetFixture.writeMonoPcm16(wave, atLimit + 2);
            var rejected =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertFalse(rejected.success());
            assertTrue(
                    rejected.issues().stream()
                            .anyMatch(issue -> "SOUND_BANK_SIZE_EXCEEDED".equals(issue.code())));
            assertTrue(
                    service.validatePackWorkspace(new ValidatePackWorkspaceRequest(context))
                            .canPack());
            assertEquals(limit + 2, service.soundContents(context, id).decodedBytes());

            var kick = initial.layers().get(3);
            service.setSoundSampleIncluded(context, id, first.id(), false);
            var reduced = service.soundContents(context, id);
            assertEquals(8, reduced.layers().size());
            assertEquals(-1, reduced.layers().getFirst().index());
            assertEquals(kick.id(), reduced.layers().get(3).id());
            assertEquals(2, reduced.layers().get(3).index());
            assertEquals(limit - atLimit - 40, reduced.decodedBytes());
            var rebuilt =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(rebuilt.success(), rebuilt.diagnostics().toString());
            assertEquals(
                    reduced.decodedBytes(),
                    json.readTree(rebuilt.manifestPath().toFile())
                            .at("/asset_table/0/decoded_size")
                            .asLong());
            service.setSoundSampleIncluded(context, id, first.id(), true);
            assertEquals(first.id(), service.soundContents(context, id).layers().getFirst().id());
            assertEquals(limit + 2, service.soundContents(context, id).decodedBytes());
        }
    }

    @Test
    void linksPublicAudioCommandsToTheSoundHostAbi() throws Exception {
        copyFixture();
        Files.writeString(
                project.resolve("src/main.pbs"),
                """
                import { Audio } from @sdk:audio;
                [Frame]
                fn frame() -> void {
                    let kick = @@assets.sfx.storm_eagle/sound:kick;
                    let status: int = Audio.play_sample(kick, 0, 255, 128, 1.0);
                    Audio.play(0, kick, 1, 200, 128, 1.0, 0);
                    Audio.set_volume(1, 180);
                    Audio.set_pan(1, 96);
                    Audio.set_pitch(1, 0.75);
                    Audio.set_bus_volume(1, 255);
                    Audio.set_group_volume(2, 255);
                    Audio.set_effect(2, 6000, 100, 0.25, 0.5, 1.0);
                    Audio.set_send(1, 80);
                    Audio.stop(1);
                    Audio.unload_bank(0, 0);
                }
                """);
        var calls =
                StreamSupport.stream(
                                PbxInspector.inspect(compile().bytecodeBytes)
                                        .path("syscalls")
                                        .spliterator(),
                                false)
                        .filter(call -> call.path("module").asText().equals("audio"))
                        .toList();
        var slots =
                Map.ofEntries(
                        Map.entry("play_sample", 5),
                        Map.entry("play", 7),
                        Map.entry("stop", 1),
                        Map.entry("set_volume", 2),
                        Map.entry("set_pan", 2),
                        Map.entry("set_pitch", 2),
                        Map.entry("set_bus_volume", 2),
                        Map.entry("set_group_volume", 2),
                        Map.entry("set_effect", 6),
                        Map.entry("set_send", 2),
                        Map.entry("unload_bank", 2));
        assertEquals(
                slots,
                calls.stream()
                        .collect(
                                Collectors.toMap(
                                        call -> call.path("name").asText(),
                                        call -> call.path("arg_slots").asInt())));
        assertTrue(
                calls.stream()
                        .allMatch(call ->
                                call.path("version").asInt() == 1
                                        && call.path("ret_slots").asInt() == 1));
    }

    @Test
    void buildsEightStressConsoleSamplesAsOneSoundBank() throws Exception {
        copyFixture();
        var json = new ObjectMapper();
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        try (var packer = Packer.bootstrap(json, event -> {});
                var workers = Executors.newSingleThreadExecutor()) {
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    packer.workspaceService(),
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), json))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var build =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            byte[] archive = Files.readAllBytes(build.manifestPath().resolveSibling("assets.pa"));
            var pack = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
            var header =
                    json.readTree(new String(archive, 32, pack.getInt(8), StandardCharsets.UTF_8));
            assertEquals(1, header.required("asset_table").size());
            var bank = header.at("/asset_table/0");
            assertEquals("SOUNDS", bank.required("bank_type").asText());
            assertEquals(bank.required("asset_id"), header.at("/preload/0/asset_id"));
            assertEquals(0, header.required("preload").get(0).required("slot").intValue());
            int start = Math.toIntExact(pack.getLong(12)) + bank.required("offset").intValue();
            var sound =
                    pack.slice(start, bank.required("size").intValue())
                            .order(ByteOrder.LITTLE_ENDIAN);
            assertEquals("SBNK", new String(archive, start, 4, StandardCharsets.US_ASCII));
            assertEquals(1, sound.getShort(4));
            assertEquals(8, sound.getInt(8));
            assertEquals(0, sound.getInt(12)); // instrument zones
            assertEquals(0, sound.getInt(16)); // sequence events

            // Independent oracle from the runtime stress cartridge's storm-eagle.mbnk.
            // Normalize only the absolute payload offset, which changes when song tables are
            // removed.
            var digest = MessageDigest.getInstance("SHA-256");
            int descriptors = 48 + sound.getInt(40);
            for (int i = 0; i < 8; i++) {
                byte[] descriptor = new byte[40];
                sound.get(descriptors + i * descriptor.length, descriptor);
                var fields = ByteBuffer.wrap(descriptor).order(ByteOrder.LITTLE_ENDIAN);
                int offset = fields.getInt(20), length = fields.getInt(24);
                fields.putInt(20, 0);
                digest.update(descriptor);
                digest.update(sound.slice(offset, length));
            }
            assertEquals(
                    "1d1dd2ea09757d13fdd22d8d7ac1223f9ae31f5c190c5216ae5ac6ef7a315a42",
                    HexFormat.of().formatHex(digest.digest()));
        }
    }

    @Test
    void publishesNewBankFromImportedWavsInAppendOrder() throws Exception {
        copyFixture();
        var json = new ObjectMapper();
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var context = new PackerProjectContext(game.name(), project);
        var original = project.resolve("assets/sfx/storm_eagle/bank.json");
        var before = Files.readAllBytes(original);
        var samples = json.readTree(before).required("samples");
        String first = samples.get(0).required("source_id").asText(),
                second = samples.get(1).required("source_id").asText();
        try (var packer = Packer.bootstrap(json, event -> {});
                var workers = Executors.newSingleThreadExecutor()) {
            var service = packer.workspaceService();
            assertTrue(service.soundDestinations(context, first).isEmpty());
            service.createSoundBank(context, "sfx/extra", first);
            var dest = service.soundDestinations(context, second).getFirst();
            assertEquals("sfx/extra", dest.relativeRoot());
            assertTrue(service.soundDestinations(context, first).isEmpty());
            assertThrows(
                    RuntimeException.class,
                    () -> service.createSoundBank(context, "sfx/extra", second));
            service.appendSoundSample(context, dest.uuid(), second);
            service.appendSoundSample(context, dest.uuid(), second);
            var result =
                    json.readTree(project.resolve("assets/sfx/extra/bank.json").toFile())
                            .required("samples");
            assertEquals(2, result.size());
            assertEquals(first, result.get(0).required("source_id").asText());
            assertEquals(second, result.get(1).required("source_id").asText());
            assertArrayEquals(before, Files.readAllBytes(original));
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    service,
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(InstalledNativePacker.create(service, json))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var build =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            byte[] archive = Files.readAllBytes(build.manifestPath().resolveSibling("assets.pa"));
            var pack = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
            var header =
                    json.readTree(new String(archive, 32, pack.getInt(8), StandardCharsets.UTF_8));
            var table = header.required("asset_table");
            assertEquals(2, table.size());
            var bank = table.get(1);
            assertEquals("SOUNDS", bank.required("bank_type").asText());
            int start = Math.toIntExact(pack.getLong(12)) + bank.required("offset").intValue();
            assertEquals(2, pack.getInt(start + 8));

            Path extra = project.resolve("assets/sfx/extra");
            Files.writeString(
                    extra.resolve("bank-lock.studio.json"), "{\"version\":1,\"locked\":true}");
            assertTrue(service.soundBankChoices(context, second).uses().contains(dest));
            String third = samples.get(2).required("source_id").asText();
            assertFalse(service.soundDestinations(context, third).contains(dest));

            var manifest = extra.resolve("asset.json").toFile();
            var declaration = (ObjectNode) json.readTree(manifest);
            declaration
                    .put("type", "music_bank")
                    .withObject("/output")
                    .put("format", "MUSIC/bank_v1");
            json.writeValue(manifest, declaration);
            Files.delete(extra.resolve("bank-lock.studio.json"));
            assertTrue(
                    service.soundBankChoices(context, second).uses().stream()
                            .anyMatch(bankUse ->
                                    bankUse.uuid().equals(dest.uuid()) && bankUse.music()));
            assertTrue(
                    service.soundDestinations(context, third).stream()
                            .noneMatch(row -> row.uuid().equals(dest.uuid())));
        }
    }
}
