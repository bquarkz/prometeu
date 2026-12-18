package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;
import static p.animation.AnimationDocument.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import p.animation.*;
import p.packer.messages.*;
import p.studio.api.assets.animation.*;
import p.studio.api.automation.*;
import p.studio.app.mcp.*;
import p.studio.core.assets.animation.*;
import p.studio.core.project.*;
import p.studio.core.session.*;

@org.junit.jupiter.api.Tag("integration")
class AnimationIntegrationTestNativeIntegration extends AnimationIntegrationFixture {
    @Test
    void savedDefinitionBuildsARealGeneratedFactoryAndKeepsBinaryAssetsUnchanged()
            throws Exception {
        var manifestPath = bankRoot.resolve("asset.json");
        var manifest =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        mapper.readTree(manifestPath.toFile());
        manifest.put("schema_version", 2);
        manifest.putArray("glyph_slots")
                .add("g0")
                .add("removed-a")
                .add("g1")
                .add("removed-b")
                .add("g2");
        for (int i = 0; i < 3; i++)
            ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.path("artifacts").get(i))
                    .put("index", i * 2);
        manifest.putArray("palette_slots").add("original:rgb");
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                        manifest.at("/output/pipeline/palettes/0"))
                .put("palette_id", "original:rgb");
        mapper.writeValue(manifestPath.toFile(), manifest);
        var material = mapper.createObjectNode().put("schema_version", 1);
        material.putArray("palettes");
        var scheme =
                material.putArray("schemas")
                        .addObject()
                        .put("schema_id", "rgb")
                        .put("version", 1)
                        .put("status", "ok");
        scheme.putObject("material_indices")
                .put("0", "#FF0000FF")
                .put("1", "#00FF00FF")
                .put("2", "#0000FFFF");
        var bindings = scheme.putArray("artifact_bindings");
        for (var glyph : layouts.resolve(root, uuid).glyphs())
            bindings.addObject()
                    .put("artifact_id", glyph.artifactId())
                    .put("fingerprint", glyph.fingerprint());
        mapper.writeValue(bankRoot.resolve("glyph-material.json").toFile(), material);
        var context = new PackerProjectContext("app", root);
        var before =
                p.studio.app.packer.InstalledNativePacker.pack(
                        packer.workspaceService(), new PackWorkspaceRequest(context));
        assertEquals(PackerOperationStatus.SUCCESS, before.status(), before.toString());
        byte[] binary = Files.readAllBytes(root.resolve("build/assets.pa"));
        var saved =
                manual.execute(AnimationService.Request.save(project, uuid, null, document()))
                        .view();
        assertTrue(saved.diagnostics().isEmpty());
        assertEquals(2, saved.document().bindings().get(1).glyphId());
        var preview =
                manual.execute(
                                request(
                                        AnimationService.Operation.PREVIEW,
                                        saved.revision(),
                                        null,
                                        null,
                                        null))
                        .preview();
        assertEquals("g1", preview.observation().artifactId());
        assertEquals(1, preview.observation().glyphId());
        var after =
                p.studio.app.packer.InstalledNativePacker.pack(
                        packer.workspaceService(), new PackWorkspaceRequest(context));
        assertEquals(PackerOperationStatus.SUCCESS, after.status());
        assertArrayEquals(binary, Files.readAllBytes(root.resolve("build/assets.pa")));
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String module = "b_" + uuid.toString().replace("-", "");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "import { create_hero } from @app:generated/animations/"
                        + module
                        + ";\nimport { AnimationError } from @core:animation;\n"
                        + """
                        fn verify() -> result<AnimationError> { let a=create_hero(3)!;a.play("idle")!;a.advance(2)!;
                            if a.sprite().glyph_id!=1 { let fail=1/0; }return ok(()); }
                        [Frame] fn frame() -> void { verify(); }
                        """);
        var build =
                p.studio.compiler.models.BuilderPipelineContext.fromConfig(
                        new p.studio.compiler.messages.BuilderPipelineConfig(
                                false, root.toString()));
        build.glyphBankLayoutSource = layouts;
        var result =
                p.studio.test.InstalledBackendPipeline.create()
                        .compile(build, p.studio.utilities.logs.LogAggregator.stdout());
        assertTrue(result.bytecodeBytes().length > 0);
        var source =
                new p.studio.compiler.workspaces.AssetSurfaceContextLoader(layouts)
                        .load(root, p.studio.compiler.FrontendRegistryService.getDefaultProvider())
                        .animations()
                        .getFirst();
        Path generatedPath = null;
        String generatedText = null;
        var captured =
                p.studio.compiler.source.diagnostics.ConsumedSources.capture(
                        build.fileTable, 4 * 1024 * 1024, 1024, 16 * 1024 * 1024);
        assertEquals(2, captured.stream().filter(s -> s.kind().equals("generated")).count());
        assertTrue(captured.stream().anyMatch(s -> s.kind().equals("sdk")));
        for (var id : build.fileTable.identifiers()) {
            var handle = build.fileTable.get(id);
            if (handle.getCanonPath().startsWith(Path.of("/virtual/generated/animations"))
                    && handle.getFilename().equals("main.pbs")) {
                generatedPath = handle.getCanonPath();
                generatedText = handle.readUtf8().orElseThrow();
            }
        }
        assertNotNull(generatedPath);
        assertFalse(generatedText.contains(root.toString()));
        var bridge = new p.studio.lsp.services.compiler.CompilerLanguageServiceBridge(layouts);
        var generated =
                bridge.currentSource(
                                new p.studio.lsp.messages.LspProjectContext("app", "pbs", root),
                                generatedPath)
                        .orElseThrow();
        assertEquals("generated", generated.origin());
        assertTrue(generated.readOnly());
        assertFalse(generated.origins().isEmpty());
        assertEquals("/animators/0/id", generated.origins().getFirst().jsonPointer());

        assertThrows(
                IllegalStateException.class,
                () ->
                        new p.studio.compiler.workspaces.AssetSurfaceContextLoader()
                                .load(
                                        root,
                                        p.studio.compiler.FrontendRegistryService
                                                .getDefaultProvider()));
        Files.createDirectories(root.resolve("src/generated/animations/" + module));
        Files.writeString(
                root.resolve("src/generated/animations/" + module + "/mod.barrel"),
                "pub fn collision() -> void;");
        Files.writeString(
                root.resolve("src/generated/animations/" + module + "/main.pbs"),
                "fn collision() -> void {}");
        build =
                p.studio.compiler.models.BuilderPipelineContext.fromConfig(
                        new p.studio.compiler.messages.BuilderPipelineConfig(
                                false, root.toString()));
        build.glyphBankLayoutSource = layouts;
        var failed =
                p.studio.compiler.workspaces.BuilderPipelineService.INSTANCE.analyze(
                        build, p.studio.utilities.logs.LogAggregator.stdout());
        assertTrue(
                failed.diagnostics().stream()
                        .anyMatch(d -> d.getCode().equals("E_LINK_GENERATED_COLLISION")),
                failed.diagnostics().toString());
    }

    @Test
    void utf8ProjectionIsExactDeterministicAndSurvivesBankRelocation() throws Exception {
        String clip = "idle \"\\\n\r\té😀" + (char) 0 + (char) 1;
        var value =
                new AnimationDocument(
                        1,
                        uuid.toString(),
                        document().bindings(),
                        List.of(
                                new Animator(
                                        "zeta",
                                        clip,
                                        List.of(
                                                new Clip(
                                                        clip,
                                                        "once",
                                                        List.of(
                                                                new Frame(
                                                                        "g0",
                                                                        9007199254740993L))))),
                                new Animator(
                                        "alpha",
                                        clip,
                                        List.of(
                                                new Clip(
                                                        clip,
                                                        "loop",
                                                        List.of(new Frame("g1", 1)))))));
        var saved =
                manual.execute(AnimationService.Request.save(project, uuid, null, value)).view();
        String bankRevision = saved.bankRevision();
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame()->void;");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "import {create_zeta,create_alpha} from @app:generated/animations/b_"
                        + uuid.toString().replace("-", "")
                        + ";[Frame]fn frame()->void {create_zeta(0);create_alpha(0);}");
        byte[] previous = null;
        String generated = null;
        for (int repeat = 0; repeat < 2; repeat++) {
            var context =
                    p.studio.compiler.models.BuilderPipelineContext.fromConfig(
                            new p.studio.compiler.messages.BuilderPipelineConfig(
                                    false, root.toString()));
            context.glyphBankLayoutSource = layouts;
            var result =
                    p.studio.test.InstalledBackendPipeline.create()
                            .compile(context, p.studio.utilities.logs.LogAggregator.stdout());
            assertTrue(
                    java.util.stream.StreamSupport.stream(
                                    p.studio.test.PbxInspector.inspect(result.bytecodeBytes())
                                            .path("constants")
                                            .spliterator(),
                                    false)
                            .anyMatch(c -> c.path("String").asText().equals(clip)));
            if (previous != null) assertArrayEquals(previous, result.bytecodeBytes());
            previous = result.bytecodeBytes();
            for (var id : context.fileTable.identifiers()) {
                var handle = context.fileTable.get(id);
                if (handle.getCanonPath().startsWith(Path.of("/virtual/generated/animations"))
                        && handle.getFilename().equals("main.pbs"))
                    generated = handle.readUtf8().orElseThrow();
            }
        }
        assertNotNull(generated);
        assertTrue(generated.indexOf("fn create_alpha") < generated.indexOf("fn create_zeta"));
        assertFalse(generated.contains(root.toString()));
        bankRoot = Files.move(bankRoot, root.resolve("assets/renamed"));
        var registry =
                (ObjectNode) mapper.readTree(root.resolve("assets/.prometeu/index.json").toFile());
        ((ObjectNode) registry.path("assets").get(0)).put("root", "renamed");
        mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), registry);
        var moved = manual.execute(AnimationService.Request.get(project, uuid)).view();
        assertEquals(value, moved.document());
        assertEquals(saved.revision(), moved.revision());
        assertEquals(bankRevision, moved.bankRevision());
        assertTrue(moved.diagnostics().isEmpty());
    }
}
