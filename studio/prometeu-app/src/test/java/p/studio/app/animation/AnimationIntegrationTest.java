package p.studio.app.animation;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import p.animation.*;
import p.packer.Packer;
import p.packer.messages.*;
import p.studio.api.assets.animation.*;
import p.studio.core.assets.animation.*;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.mcp.*;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.project.*;
import p.studio.core.session.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.api.automation.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;
import static p.animation.AnimationDocument.*;

@org.junit.jupiter.api.Tag("integration")
class AnimationIntegrationTest {
    @TempDir Path root;
    final ObjectMapper mapper=new ObjectMapper();
    final UUID uuid=UUID.fromString("12345678-1234-1234-1234-123456789abc");
    Packer packer;PackerGlyphBankLayouts layouts;DefaultAnimationService engine;ManualAnimationService manual;
    p.studio.api.project.ProjectReference project;Path bankRoot;
    @BeforeEach void setup()throws Exception{
        root=root.toRealPath();bankRoot=Files.createDirectories(root.resolve("assets/hero"));Files.createDirectories(root.resolve("assets/.prometeu"));Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("prometeu.json"),"{\"name\":\"app\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var manifest=mapper.createObjectNode().put("schema_version",1).put("asset_uuid",uuid.toString()).put("name","hero").put("type","glyph_bank");
        manifest.putObject("preload").put("enabled",false);
        var output=manifest.putObject("output").put("format","GLYPH/indexed_v1").put("codec","NONE");output.putObject("metadata").put("tile_size","16x16").put("specialization","sprite");
        output.putObject("pipeline").putArray("palettes").addObject().put("index",0).putObject("palette").putArray("rgba8888").add(0xff0000ff).add(0x00ff00ff).add(0x0000ffff);
        var artifacts=manifest.putArray("artifacts");int[] colors={0xffff0000,0xff00ff00,0xff0000ff};
        for(int i=0;i<3;i++){var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<16;y++)for(int x=0;x<16;x++)image.setRGB(x,y,colors[i]);var path=bankRoot.resolve("g"+i+".png");ImageIO.write(image,"png",path.toFile());artifacts.addObject().put("artifact_id","g"+i).put("file","g"+i+".png").put("index",i).put("fingerprint",AnimationRevision.of(Files.readAllBytes(path)));}
        mapper.writeValue(bankRoot.resolve("asset.json").toFile(),manifest);
        var registry=mapper.createObjectNode().put("schema_version",1).put("next_asset_id",2);registry.putArray("assets").addObject().put("asset_id",1).put("asset_uuid",uuid.toString()).put("root","hero").put("included_in_build",true);mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(),registry);
        packer=Packer.bootstrap(mapper,event->{});layouts=new PackerGlyphBankLayouts(packer.workspaceService(),mapper);
        engine=new DefaultAnimationService(layouts,new PackerAssetCatalog(packer.workspaceService()));manual=new ManualAnimationService(engine,path->()->{});
        project=new ProjectCatalogService(root.getParent(),mapper,new ProjectLocalStudioSetupStore(mapper)).openProject(root);
    }
    @AfterEach void close(){packer.close();}
    AnimationDocument document(){var bindings=layouts.resolve(root,uuid).glyphs().stream().map(g->new Binding(g.artifactId(),g.authoredIndex(),g.fingerprint())).toList();return new AnimationDocument(1,uuid.toString(),bindings,List.of(new Animator("hero","idle",List.of(new Clip("idle","loop",List.of(new Frame("g0",2),new Frame("g1",3),new Frame("g2",1)))))));}
    AnimationService.Request request(AnimationService.Operation op,String revision,AnimationDocument doc,String hash,String bankRevision){return new AnimationService.Request(op,project,uuid,"hero","idle",2L,0,revision,doc,hash,bankRevision);}
    @Test void emptyClipReachesAnimationServiceWithLocalizedExplanation() throws Exception {
        var empty = new AnimationDocument(1, uuid.toString(), document().bindings(),
                List.of(new Animator("hero", "idle", List.of(new Clip("idle", "loop", List.of())))));
        var error = manual.execute(request(AnimationService.Operation.VALIDATE, null, empty, null, null))
                .diagnostics().stream().filter(d -> d.code().equals("empty_clip")).findFirst().orElseThrow();
        assertEquals("p.animation", error.module());
        assertEquals("/animators/0/clips/0/frames", error.pointer());
        assertTrue(AnimationHelp.explain(error, Locale.forLanguageTag("pt"), (id, locale) -> null).contains("não tem quadros"));
        Files.writeString(bankRoot.resolve(AnimationDocument.FILE_NAME), new AnimationCodec().encode(empty));
        var asset = new PackerAssetCatalog(packer.workspaceService()).list(project, false).stream()
                .filter(item -> uuid.toString().equals(item.assetUuid())).findFirst().orElseThrow();
        assertTrue(manual.getForAsset(project, asset.reference()).diagnostics().stream()
                .anyMatch(d -> d.code().equals("empty_clip") && "p.animation".equals(d.module())));
    }
    @Test void savedDefinitionBuildsARealGeneratedFactoryAndKeepsBinaryAssetsUnchanged()throws Exception{
        var manifestPath = bankRoot.resolve("asset.json");
        var manifest = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifestPath.toFile());
        manifest.put("schema_version", 2);
        manifest.putArray("glyph_slots").add("g0").add("removed-a").add("g1").add("removed-b").add("g2");
        for (int i = 0; i < 3; i++)
            ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.path("artifacts").get(i)).put("index", i * 2);
        manifest.putArray("palette_slots").add("original:rgb");
        ((com.fasterxml.jackson.databind.node.ObjectNode) manifest.at("/output/pipeline/palettes/0")).put("palette_id", "original:rgb");
        mapper.writeValue(manifestPath.toFile(), manifest);
        var material = mapper.createObjectNode().put("schema_version", 1);
        material.putArray("palettes");
        var scheme = material.putArray("schemas").addObject().put("schema_id", "rgb").put("version", 1).put("status", "ok");
        scheme.putObject("material_indices").put("0", "#FF0000FF").put("1", "#00FF00FF").put("2", "#0000FFFF");
        var bindings = scheme.putArray("artifact_bindings");
        for (var glyph : layouts.resolve(root, uuid).glyphs())
            bindings.addObject().put("artifact_id", glyph.artifactId()).put("fingerprint", glyph.fingerprint());
        mapper.writeValue(bankRoot.resolve("glyph-material.json").toFile(), material);
        var context=new PackerProjectContext("app",root);var before=p.studio.app.packer.InstalledNativePacker.pack(packer.workspaceService(), new PackWorkspaceRequest(context));assertEquals(PackerOperationStatus.SUCCESS,before.status(),before.toString());byte[] binary=Files.readAllBytes(root.resolve("build/assets.pa"));
        var saved=manual.execute(AnimationService.Request.save(project,uuid,null,document())).view();assertTrue(saved.diagnostics().isEmpty());
        assertEquals(2, saved.document().bindings().get(1).glyphId());
        var preview = manual.execute(request(AnimationService.Operation.PREVIEW, saved.revision(), null, null, null)).preview();
        assertEquals("g1", preview.observation().artifactId());
        assertEquals(1, preview.observation().glyphId());
        var after=p.studio.app.packer.InstalledNativePacker.pack(packer.workspaceService(), new PackWorkspaceRequest(context));assertEquals(PackerOperationStatus.SUCCESS,after.status());assertArrayEquals(binary,Files.readAllBytes(root.resolve("build/assets.pa")));
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        String module="b_"+uuid.toString().replace("-","");
        Files.writeString(root.resolve("src/main.pbs"),"import { create_hero } from @app:generated/animations/"+module+";\nimport { AnimationError } from @core:animation;\n"+"""
            fn verify() -> result<AnimationError> { let a=create_hero(3)!;a.play("idle")!;a.advance(2)!;
                if a.sprite().glyph_id!=1 { let fail=1/0; }return ok(()); }
            [Frame] fn frame() -> void { verify(); }
            """);
        var build=p.studio.compiler.models.BuilderPipelineContext.fromConfig(new p.studio.compiler.messages.BuilderPipelineConfig(false,root.toString()));build.glyphBankLayoutSource=layouts;
        var result=p.studio.test.InstalledBackendPipeline.create().compile(build,p.studio.utilities.logs.LogAggregator.stdout());assertTrue(result.bytecodeBytes().length>0);
        var source=new p.studio.compiler.workspaces.AssetSurfaceContextLoader(layouts).load(root, p.studio.compiler.FrontendRegistryService.getDefaultProvider()).animations().getFirst();
        Path generatedPath=null;String generatedText=null;
        var captured=p.studio.compiler.source.diagnostics.ConsumedSources.capture(build.fileTable,4*1024*1024,1024,16*1024*1024);
        assertEquals(2,captured.stream().filter(s->s.kind().equals("generated")).count());
        assertTrue(captured.stream().anyMatch(s->s.kind().equals("sdk")));
        for(var id:build.fileTable.identifiers()){var handle=build.fileTable.get(id);if(handle.getCanonPath().startsWith(Path.of("/virtual/generated/animations"))&&handle.getFilename().equals("main.pbs")){generatedPath=handle.getCanonPath();generatedText=handle.readUtf8().orElseThrow();}}
        assertNotNull(generatedPath);assertFalse(generatedText.contains(root.toString()));
        var bridge=new p.studio.lsp.services.compiler.CompilerLanguageServiceBridge(layouts);
        var generated=bridge.currentSource(new p.studio.lsp.messages.LspProjectContext("app","pbs",root),generatedPath).orElseThrow();
        assertEquals("generated",generated.origin());assertTrue(generated.readOnly());assertFalse(generated.origins().isEmpty());assertEquals("/animators/0/id",generated.origins().getFirst().jsonPointer());

        assertThrows(IllegalStateException.class,()->new p.studio.compiler.workspaces.AssetSurfaceContextLoader().load(root, p.studio.compiler.FrontendRegistryService.getDefaultProvider()));
        Files.createDirectories(root.resolve("src/generated/animations/"+module));Files.writeString(root.resolve("src/generated/animations/"+module+"/mod.barrel"),"pub fn collision() -> void;");Files.writeString(root.resolve("src/generated/animations/"+module+"/main.pbs"),"fn collision() -> void {}");
        build=p.studio.compiler.models.BuilderPipelineContext.fromConfig(new p.studio.compiler.messages.BuilderPipelineConfig(false,root.toString()));build.glyphBankLayoutSource=layouts;
        var failed=p.studio.compiler.workspaces.BuilderPipelineService.INSTANCE.analyze(build,p.studio.utilities.logs.LogAggregator.stdout());assertTrue(failed.diagnostics().stream().anyMatch(d->d.getCode().equals("E_LINK_GENERATED_COLLISION")),failed.diagnostics().toString());
    }
    @Test void generatedOriginsRejectStaleRevisionsAndReconnect() throws Exception {
        manual.execute(AnimationService.Request.save(project,uuid,null,document()));
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame()->void;");
        String module="b_"+uuid.toString().replace("-","");
        Files.writeString(root.resolve("src/main.pbs"),"import { create_hero } from @app:generated/animations/"+module+";\n[Frame] fn frame()->void { create_hero(1); }");
        var calls=new ArrayList<String>();
        var bridge=new p.studio.lsp.services.compiler.CompilerLanguageServiceBridge(layouts,(r,id,p)->calls.add(id+":"+p));
        var context=new p.studio.lsp.messages.LspProjectContext("app","pbs",root);
        try(var registry=new p.studio.lsp.services.compiler.ExternalSourceRegistry()){
            String consumer=registry.connect(null,false);
            String text=Files.readString(root.resolve("src/main.pbs"));
            var navigation=bridge.navigation(context,root.resolve("src/main.pbs").toUri().toString(),text,1,29,registry,consumer);
            assertEquals(1,navigation.locations().size());String uri=navigation.locations().getFirst().uri();
            var content=registry.read(consumer,uri);var origin=content.descriptor().origins().getFirst();
            bridge.openAnimationOrigin(context,uri,origin.startOffset(),registry,consumer);
            assertEquals(List.of(uuid+":/animators/0/id"),calls);
            registry.disconnect(consumer);registry.connect(consumer,false);
            bridge.openAnimationOrigin(context,uri,origin.startOffset(),registry,consumer);
            var current=manual.execute(AnimationService.Request.get(project,uuid)).view();
            var next=new AnimationDocument(1,uuid.toString(),document().bindings(),List.of());
            manual.execute(AnimationService.Request.save(project,uuid,current.revision(),next));
            assertThrows(RuntimeException.class,()->bridge.openAnimationOrigin(context,uri,origin.startOffset(),registry,consumer));
            assertEquals(2,calls.size());
        }
    }

    @Test void conflictsDriftAndExplicitRebindPreserveCanonicalBytes()throws Exception{
        var original=document();var saved=manual.execute(AnimationService.Request.save(project,uuid,null,original)).view();byte[] bytes=Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME));
        assertThrows(IllegalStateException.class,()->manual.execute(AnimationService.Request.save(project,uuid,null,original)));assertArrayEquals(bytes,Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        ObjectNode manifest=(ObjectNode)mapper.readTree(bankRoot.resolve("asset.json").toFile());((ObjectNode)manifest.path("artifacts").get(0)).put("index",1);((ObjectNode)manifest.path("artifacts").get(1)).put("index",0);mapper.writeValue(bankRoot.resolve("asset.json").toFile(),manifest);
        var drift=manual.execute(AnimationService.Request.get(project,uuid)).view();assertTrue(drift.diagnostics().stream().anyMatch(d->d.code().equals("binding_drift")));assertArrayEquals(bytes,Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        var prepared=manual.execute(request(AnimationService.Operation.PREPARE_REBIND,saved.revision(),null,null,null)).proposal();assertEquals(2,prepared.differences().size());
        assertThrows(IllegalStateException.class,()->manual.execute(request(AnimationService.Operation.APPLY_REBIND,saved.revision(),prepared.document(),prepared.proposalHash(),"stale-bank")));assertArrayEquals(bytes,Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        var updated=manual.execute(request(AnimationService.Operation.APPLY_REBIND,saved.revision(),prepared.document(),prepared.proposalHash(),prepared.bankRevision())).view();assertTrue(updated.diagnostics().isEmpty());assertNotEquals(saved.revision(),updated.revision());
    }
    @Test void utf8ProjectionIsExactDeterministicAndSurvivesBankRelocation() throws Exception {
        String clip="idle \"\\\n\r\té😀"+(char)0+(char)1;
        var value=new AnimationDocument(1,uuid.toString(),document().bindings(),List.of(
                new Animator("zeta",clip,List.of(new Clip(clip,"once",List.of(new Frame("g0",9007199254740993L))))),
                new Animator("alpha",clip,List.of(new Clip(clip,"loop",List.of(new Frame("g1",1)))))));
        var saved=manual.execute(AnimationService.Request.save(project,uuid,null,value)).view();String bankRevision=saved.bankRevision();
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame()->void;");
        Files.writeString(root.resolve("src/main.pbs"),"import {create_zeta,create_alpha} from @app:generated/animations/b_"+uuid.toString().replace("-","")+";[Frame]fn frame()->void {create_zeta(0);create_alpha(0);}");
        byte[] previous=null;String generated=null;
        for(int repeat=0;repeat<2;repeat++){
            var context=p.studio.compiler.models.BuilderPipelineContext.fromConfig(new p.studio.compiler.messages.BuilderPipelineConfig(false,root.toString()));context.glyphBankLayoutSource=layouts;
            var result=p.studio.test.InstalledBackendPipeline.create().compile(context,p.studio.utilities.logs.LogAggregator.stdout());
            assertTrue(java.util.stream.StreamSupport.stream(p.studio.test.PbxInspector.inspect(result.bytecodeBytes()).path("constants").spliterator(), false).anyMatch(c -> c.path("String").asText().equals(clip)));
            if(previous!=null)assertArrayEquals(previous,result.bytecodeBytes());previous=result.bytecodeBytes();
            for(var id:context.fileTable.identifiers()){var handle=context.fileTable.get(id);if(handle.getCanonPath().startsWith(Path.of("/virtual/generated/animations"))&&handle.getFilename().equals("main.pbs"))generated=handle.readUtf8().orElseThrow();}
        }
        assertNotNull(generated);assertTrue(generated.indexOf("fn create_alpha")<generated.indexOf("fn create_zeta"));assertFalse(generated.contains(root.toString()));
        bankRoot=Files.move(bankRoot,root.resolve("assets/renamed"));
        var registry=(ObjectNode)mapper.readTree(root.resolve("assets/.prometeu/index.json").toFile());((ObjectNode)registry.path("assets").get(0)).put("root","renamed");mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(),registry);
        var moved=manual.execute(AnimationService.Request.get(project,uuid)).view();assertEquals(value,moved.document());assertEquals(saved.revision(),moved.revision());assertEquals(bankRevision,moved.bankRevision());assertTrue(moved.diagnostics().isEmpty());
    }

    @Test void concurrentCreatesAndLateCancelledCallbacksCannotOverwrite() throws Exception {
        var pool=Executors.newCachedThreadPool();
        try {
            var start=new CountDownLatch(1);var results=new ArrayList<Future<Boolean>>();
            for(int i=0;i<2;i++)results.add(pool.submit(()->{start.await();try{manual.execute(AnimationService.Request.save(project,uuid,null,document()));return true;}catch(IllegalStateException conflict){return false;}}));
            start.countDown();int accepted=0;for(var result:results)if(result.get(10,TimeUnit.SECONDS))accepted++;
            assertEquals(1,accepted);byte[] original=Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME));
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var settled=new CountDownLatch(1);
            GlyphBankLayoutSource delayed=new GlyphBankLayoutSource(){
                public GlyphBankLayout resolve(Path path,UUID id){return layouts.resolve(path,id);}
                public <T>T withLayout(Path path,UUID id,java.util.function.Function<GlyphBankLayout,T> work){
                    return layouts.withLayout(path,id,bank->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);return work.apply(bank);}catch(InterruptedException error){throw new RuntimeException(error);}finally{settled.countDown();}});
                }
            };
            var session=new DefaultAutomationSession(root,new ExecutorOperationExecutor(pool));var access=new ProjectAccessRegistry();access.register(root,session::enterManual,()->!session.snapshot().closed(),session);
            var taskService=new TaskAnimationService(access,new ProjectCatalogService(root.getParent(),mapper,new ProjectLocalStudioSetupStore(mapper)),new DefaultAnimationService(delayed,new PackerAssetCatalog(packer.workspaceService())));
            session.grant(false).toCompletableFuture().get();String task=session.acquire().task().value();
            String revision=AnimationRevision.of(original);
            var call=pool.submit(()->taskService.execute(root,task,p->AnimationService.Request.save(p,uuid,revision,document())));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            session.reclaim().toCompletableFuture().get(5,TimeUnit.SECONDS);
            release.countDown();assertTrue(settled.await(5,TimeUnit.SECONDS));
            assertThrows(ExecutionException.class,()->call.get(5,TimeUnit.SECONDS));
            assertArrayEquals(original,Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
            session.closeAsync().toCompletableFuture().get(5,TimeUnit.SECONDS);
        } finally {pool.shutdownNow();}
    }

    @Test void excludedAndMalformedDefinitionsDoNotProduceStaleFactories()throws Exception{
        manual.execute(AnimationService.Request.save(project,uuid,null,document()));
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame()->void;");Files.writeString(root.resolve("src/main.pbs"),"[Frame]fn frame()->void {}");
        Files.writeString(bankRoot.resolve(AnimationDocument.FILE_NAME),"{broken");
        var context=p.studio.compiler.models.BuilderPipelineContext.fromConfig(new p.studio.compiler.messages.BuilderPipelineConfig(false,root.toString()));context.glyphBankLayoutSource=layouts;
        var failed=p.studio.compiler.workspaces.BuilderPipelineService.INSTANCE.analyze(context,p.studio.utilities.logs.LogAggregator.stdout());
        assertTrue(failed.diagnostics().stream().anyMatch(d->d.getCode().equals("E_ANIMATION_SURFACE")));
        var registry=(ObjectNode)mapper.readTree(root.resolve("assets/.prometeu/index.json").toFile());((ObjectNode)registry.path("assets").get(0)).put("included_in_build",false);mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(),registry);
        assertTrue(new p.studio.compiler.workspaces.AssetSurfaceContextLoader(layouts).load(root, p.studio.compiler.FrontendRegistryService.getDefaultProvider()).animations().isEmpty());
        assertNull(manual.execute(AnimationService.Request.get(project,uuid)).view().document());
    }

    @Test void taskToolsShareDocumentsPreviewAndExistingAuthority()throws Exception{
        var workers=Executors.newCachedThreadPool();var session=new DefaultAutomationSession(root,new ExecutorOperationExecutor(workers));var access=new ProjectAccessRegistry();access.register(root,session::enterManual,()->!session.snapshot().closed(),session);
        var guarded=new ManualAnimationService(engine,access);var saved=guarded.execute(AnimationService.Request.save(project,uuid,null,document())).view();
        var preview=guarded.execute(request(AnimationService.Operation.PREVIEW,null,null,null,null)).preview();
        var catalog=new ProjectCatalogService(root.getParent(),mapper,new ProjectLocalStudioSetupStore(mapper));var tasks=new TaskAnimationService(access,catalog,engine);var tools=new McpToolRegistry(new McpToolCatalog(mapper),mapper,McpAnimationTools.handlers(tasks,mapper));
        try {
            var args=mapper.createObjectNode().put("projectRoot",root.toString()).put("taskId","stale").put("operation","get").put("assetUuid",uuid.toString());
            assertEquals("INVALID_TASK",tools.call("studio_animation_query",args).wire().path("structuredContent").path("error").path("code").asText());
            session.grant(false).toCompletableFuture().join();String task=session.acquire().task().value();args.put("taskId",task);
            assertThrows(ControlDeniedException.class,()->guarded.execute(AnimationService.Request.get(project,uuid)));
            var get=tools.call("studio_animation_query",args).wire();assertFalse(get.path("isError").asBoolean(),get.toString());assertEquals(saved.revision(),get.path("structuredContent").path("value").path("view").path("revision").asText());
            args.put("operation","preview").put("animatorId","hero").put("clipName","idle").put("elapsedTicks",2L).put("paletteId",0);
            var rendered=tools.call("studio_animation_query",args).wire();assertFalse(rendered.path("isError").asBoolean(),rendered.toString());assertArrayEquals(preview.image().png(),Base64.getDecoder().decode(rendered.path("content").get(1).path("data").asText()));
            assertEquals(1,rendered.path("structuredContent").path("value").path("preview").path("observation").path("glyphId").asInt());
            var save=mapper.createObjectNode().put("projectRoot",root.toString()).put("taskId",task).put("operation","save").put("assetUuid",uuid.toString()).put("expectedRevision","stale");save.set("document",mapper.readTree(new AnimationCodec().encode(document())));
            assertEquals("ANIMATION_CONFLICT",tools.call("studio_animation_update",save).wire().path("structuredContent").path("error").path("code").asText());
            save.put("expectedRevision",saved.revision());
            var published=tools.call("studio_animation_update",save).wire();assertFalse(published.path("isError").asBoolean(),published.toString());
            assertEquals(document(),new AnimationCodec().decode(published.path("structuredContent").path("value").path("view").path("json").asText()));
            session.release(session.snapshot().task()).toCompletableFuture().get(5,TimeUnit.SECONDS);
            assertEquals("INVALID_TASK",tools.call("studio_animation_update",save).wire().path("structuredContent").path("error").path("code").asText());
        }finally{session.closeAsync().toCompletableFuture().get(5,TimeUnit.SECONDS);workers.shutdownNow();}
    }
}
