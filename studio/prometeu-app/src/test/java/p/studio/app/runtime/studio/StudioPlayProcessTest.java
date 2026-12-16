package p.studio.app.runtime.studio;

import org.junit.jupiter.api.Test;
import p.studio.api.execution.ExecutionFrame;
import p.studio.api.execution.DebugInspection;
import p.studio.api.runtime.RuntimeLogEntry;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.*;
import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;

/** Java adapter against the actual Rust host and an existing native cartridge. */
@org.junit.jupiter.api.Tag("integration")
public class StudioPlayProcessTest {
    @Test void installedSourceIdentityIsVerifiedAgainstTheSelectedFrontend(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"external-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),"import { list } from @sdk:collections; [Frame] fn frame() -> void { let values = new list<int>(); values.add(1); }");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            var roots=new p.studio.app.compiler.CompilerProjectBundledSources(project).scan(()->false).roots();
            var module=roots.stream().filter(r->r.family()==p.studio.api.project.ProjectBundledSources.Family.SDK)
                    .flatMap(r->r.modules().stream()).filter(m->m.pathSegments().equals(List.of("collections"))).findFirst().orElseThrow();
            var selected=module.sources().stream().filter(s->s.name().equals("main.pbs")).findFirst().orElseThrow();
            var ref=new p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef(p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind.INSTALLED,selected.id());
            var identity=new StudioRuntimeGateway(mapper).resolveInstalledSource(project,ref,()->false).orElseThrow();
            assertTrue(build.executionSources().sources().values().stream().anyMatch(s->s.path().equals(identity.path().toString())&&s.sha256().equals(identity.revision())),
                    "Verified installed source must identify the exact captured input");
        }
    }
    @Test void sourceStepsFollowNestedCallsInTheOwnedPlayVm(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"step-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        String text="fn inner() -> int { return 7; }\nfn outer() -> int { let x = inner(); return x + 1; }\n[Frame] fn frame() -> void { let v = outer(); }\n";
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),text);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(new p.studio.app.compiler.CompilerBuildGatewayAdapter(),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest()).withProjectSetup(ignored -> new p.studio.api.project.ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null));
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            int file=build.executionSources().sources().values().stream().filter(s->s.path().endsWith("main.pbs")).findFirst().orElseThrow().fileId();
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                var candidates=new java.util.TreeSet<Long>();int frameOffset=text.indexOf("[Frame]");
                for(int start=0;start<100000;start+=16){
                    var page=mapper.readTree(nativeRun.connection.debugMappings(start,16).get(3,TimeUnit.SECONDS)).path("mappings");
                    for(var mapping:page)if(mapping.path("file").asInt()==file&&mapping.path("start").asInt()>=frameOffset)candidates.add(mapping.path("pc").asLong());
                    if(page.size()<16)break;
                }
                assertFalse(candidates.isEmpty(),"Frame needs mapped instructions");long pc=candidates.first();
                nativeRun.connection.debugBreakpoint(pc,true).get(3,TimeUnit.SECONDS);
                var stop=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();nativeRun.connection.onDebugStop(stop::complete);
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);assertEquals(pc,stop.get(5,TimeUnit.SECONDS).pc());
                nativeRun.connection.debugBreakpoint(pc,false).get(3,TimeUnit.SECONDS);
                long depth=mapper.readTree(nativeRun.connection.debugFrames(0,16).get(3,TimeUnit.SECONDS)).path("total").asLong();
                for(int i=0;i<30&&depth<3;i++) {
                    assertEquals(p.studio.core.runtime.RuntimeConnection.DebugStopReason.SOURCE_COMPLETE, sourceStep(nativeRun,DebugInspection.Step.INTO).reason());
                    depth=mapper.readTree(nativeRun.connection.debugFrames(0,16).get(3,TimeUnit.SECONDS)).path("total").asLong();
                }
                assertTrue(depth>=3,"Step into should reach nested calls");long innerDepth=depth;
                assertEquals(p.studio.core.runtime.RuntimeConnection.DebugStopReason.SOURCE_COMPLETE,sourceStep(nativeRun,DebugInspection.Step.OVER).reason());
                depth=mapper.readTree(nativeRun.connection.debugFrames(0,16).get(3,TimeUnit.SECONDS)).path("total").asLong();
                assertTrue(depth<=innerDepth);assertTrue(depth>=2);
                assertEquals(p.studio.core.runtime.RuntimeConnection.DebugStopReason.SOURCE_COMPLETE,sourceStep(nativeRun,DebugInspection.Step.OUT).reason());
                long callerDepth=mapper.readTree(nativeRun.connection.debugFrames(0,16).get(3,TimeUnit.SECONDS)).path("total").asLong();
                assertTrue(callerDepth<depth,"Step out must return to the caller");
                nativeRun.connection.stopAsync().get(5,TimeUnit.SECONDS);
            }
        }
    }
    private static p.studio.core.runtime.RuntimeConnection.DebugStop sourceStep(Native run,DebugInspection.Step step)throws Exception {
        var stopped=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();run.connection.onDebugStop(stopped::complete);
        run.connection.debugStepSource(step).get(3,TimeUnit.SECONDS);return stopped.get(6,TimeUnit.SECONDS);
    }
    @Test void writesOnlyMatchingPrimitivesInThePausedOwnedVm(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"write-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        String text="[Frame] fn frame() -> void {\n let flag = true;\n let n = 7;\n let next = n + 1;\n}\n";
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),text);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            int file=build.executionSources().sources().values().stream().filter(s->s.path().endsWith("main.pbs")).findFirst().orElseThrow().fileId();
            try(var run=new Native(root.resolve("build"),null)) {
                assertTrue(run.connection.supportsDebugWrite());
                assertEquals("not_paused",assertThrows(ExecutionException.class,()->run.connection.debugWrite(true,0,0,"boolean","false").get(3,TimeUnit.SECONDS)).getCause().getMessage());
                long pc=Long.MAX_VALUE;int from=text.indexOf("let next"),to=text.indexOf('\n',from);
                for(int start=0;start<100000;start+=16){
                    var mappings=mapper.readTree(run.connection.debugMappings(start,16).get(3,TimeUnit.SECONDS)).path("mappings");
                    for(var m:mappings)if(m.path("file").asInt()==file&&m.path("start").asInt()>=from&&m.path("start").asInt()<to)pc=Math.min(pc,m.path("pc").asLong());
                    if(mappings.size()<16)break;
                }
                assertNotEquals(Long.MAX_VALUE,pc);
                run.connection.debugBreakpoint(pc,true).get(3,TimeUnit.SECONDS);
                var stopped=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();run.connection.onDebugStop(stopped::complete);
                run.connection.startExecution().get(3,TimeUnit.SECONDS);assertEquals(pc,stopped.get(5,TimeUnit.SECONDS).pc());
                var before=mapper.readTree(run.connection.debugLocals(0,0,16).get(3,TimeUnit.SECONDS)).path("values");
                assertEquals("boolean",before.get(0).path("type").asText());assertEquals("true",before.get(0).path("value").asText());
                run.connection.debugWrite(true,0,0,"boolean","false").get(3,TimeUnit.SECONDS);
                assertEquals("false",mapper.readTree(run.connection.debugLocals(0,0,16).get(3,TimeUnit.SECONDS)).path("values").get(0).path("value").asText());
                assertEquals("type_mismatch",assertThrows(ExecutionException.class,()->run.connection.debugWrite(true,0,0,"int32","1").get(3,TimeUnit.SECONDS)).getCause().getMessage());
                assertEquals("invalid_range",assertThrows(ExecutionException.class,()->run.connection.debugWrite(true,0,999,"boolean","true").get(3,TimeUnit.SECONDS)).getCause().getMessage());
                run.connection.stopAsync().get(5,TimeUnit.SECONDS);
            }
        }
    }
    @Test void debugWireInstallsBreakpointBeforeStartAndReadsTheStoppedVm(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"debug-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),"[Frame] fn frame() -> void { let value = 123; }");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(new p.studio.app.compiler.CompilerBuildGatewayAdapter(),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest()).withProjectSetup(ignored -> new p.studio.api.project.ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null));
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            int file=build.executionSources().sources().values().stream().filter(s->s.path().endsWith("main.pbs"))
                    .findFirst().orElseThrow().fileId();
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                assertEquals("not_paused",assertThrows(ExecutionException.class,
                        ()->nativeRun.connection.debugGlobals(0,16).get(3,TimeUnit.SECONDS)).getCause().getMessage());
                long pc=-1;var sourcePcs=new java.util.TreeSet<Long>();
                for(int start=0;start<100000;start+=16) {
                    var page=mapper.readTree(nativeRun.connection.debugMappings(start,16).get(3,TimeUnit.SECONDS)).path("mappings");
                    for(var mapping:page)if(mapping.path("file").asInt()==file)sourcePcs.add(mapping.path("pc").asLong());
                    if(page.size()<16)break;
                }
                if(!sourcePcs.isEmpty())pc=sourcePcs.first();
                assertTrue(pc>=0,"Program must provide a source mapping");
                var accepted=mapper.readTree(nativeRun.connection.debugBreakpoint(pc,true).get(3,TimeUnit.SECONDS));
                assertEquals(pc,accepted.path("pc").asLong());assertTrue(accepted.path("enabled").asBoolean());
                var stop=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();
                nativeRun.connection.onDebugStop(stop::complete);
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);
                var hit=stop.get(5,TimeUnit.SECONDS);assertEquals(pc,hit.pc());
                var frames=mapper.readTree(nativeRun.connection.debugFrames(0,16).get(3,TimeUnit.SECONDS));
                assertTrue(frames.path("frames").size()>0);assertEquals(pc,frames.path("frames").get(0).path("pc").asLong());
                var globals=mapper.readTree(nativeRun.connection.debugGlobals(0,16).get(3,TimeUnit.SECONDS));
                assertEquals(16,globals.path("requested").asInt());assertTrue(globals.path("values").isArray());
                assertEquals("invalid_range",assertThrows(ExecutionException.class,
                        ()->nativeRun.connection.debugGlobals(1000000,1).get(3,TimeUnit.SECONDS)).getCause().getMessage());
                assertEquals("domain_unavailable",assertThrows(ExecutionException.class,
                        ()->nativeRun.connection.debugLocals(1000000,0,1).get(3,TimeUnit.SECONDS)).getCause().getMessage());
                int slots=frames.path("frames").get(0).path("slots").asInt();
                if(slots>0){
                    var locals=mapper.readTree(nativeRun.connection.debugLocals(0,0,Math.min(slots,16)).get(3,TimeUnit.SECONDS));
                    assertEquals(0,locals.path("frame").asInt());assertTrue(locals.path("values").size()>0);
                }
                var nextPc=sourcePcs.higher(pc);assertNotNull(nextPc,"Probe needs another executable source location");
                nativeRun.connection.debugBreakpoint(nextPc,true).get(3,TimeUnit.SECONDS);
                var breakpointDuringStep=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();
                nativeRun.connection.onDebugStop(breakpointDuringStep::complete);
                nativeRun.connection.debugStepFrame().get(3,TimeUnit.SECONDS);
                var interrupted=breakpointDuringStep.get(5,TimeUnit.SECONDS);
                assertEquals(p.studio.core.runtime.RuntimeConnection.DebugStopReason.BREAKPOINT,interrupted.reason());
                assertEquals(nextPc.longValue(),interrupted.pc());
                nativeRun.connection.debugBreakpoint(pc,false).get(3,TimeUnit.SECONDS);
                nativeRun.connection.debugBreakpoint(nextPc,false).get(3,TimeUnit.SECONDS);
                var frameStop=new CompletableFuture<p.studio.core.runtime.RuntimeConnection.DebugStop>();
                nativeRun.connection.onDebugStop(frameStop::complete);
                nativeRun.connection.debugStepFrame().get(3,TimeUnit.SECONDS);
                assertEquals(p.studio.core.runtime.RuntimeConnection.DebugStopReason.FRAME_COMPLETE,
                        frameStop.get(5,TimeUnit.SECONDS).reason());
                nativeRun.connection.stopAsync().get(5,TimeUnit.SECONDS);
            }
        }
    }
    public static final class Native implements AutoCloseable {
        final ExecutorService io=Executors.newVirtualThreadPerTaskExecutor();
        final List<String> logs=new CopyOnWriteArrayList<>();
        final List<RuntimeLogEntry> structured = new CopyOnWriteArrayList<>();
        final List<p.studio.api.execution.RuntimeDiagnostic> faults=new CopyOnWriteArrayList<>();
        Message startup;
        Process process;Socket control,video;StudioRuntimeConnection connection;
        Native()throws Exception {this(java.nio.file.Path.of(System.getProperty("studio.test.studioCartridge")),null);assertNotNull(connection);}
        Native(java.nio.file.Path cartridge,String expectedDigest)throws Exception {
            this(cartridge, expectedDigest, ignored -> {});
        }
        public Native(java.nio.file.Path cartridge,String expectedDigest,java.util.function.Consumer<RuntimeLogEntry> beforeAdmission)throws Exception {
            try(ServerSocket c=new ServerSocket(0,4,InetAddress.getByName("127.0.0.1"));
                    ServerSocket v=new ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))){
                process=new ProcessBuilder(System.getProperty("studio.test.studioHost"),"--studio","--run",
                        cartridge.toString()).start();
                StudioRuntimeGateway.drain(process.getInputStream(),false,e->logs.add(e.message()),io);
                StudioRuntimeGateway.drain(process.getErrorStream(),true,e->logs.add(e.message()),io);
                String digest=expectedDigest==null?p.studio.api.execution.ExecutionSources.digest(java.nio.file.Files.readAllBytes(cartridge.resolve("program.pbx"))):expectedDigest;
                byte[] session=new byte[16],token=new byte[32];Arrays.fill(session,(byte)3);Arrays.fill(token,(byte)7);
                try(var input=process.getOutputStream()){new Writer(input).send(BOOTSTRAP,0,little(85)
                    .put(session).put(token).putShort((short)c.getLocalPort()).putShort((short)v.getLocalPort()).put((byte)1).put(HexFormat.of().parseHex(digest)).array());}
                c.setSoTimeout(10000);v.setSoTimeout(10000);control=c.accept();video=v.accept();
                control.setSoTimeout(10000);video.setSoTimeout(10000);
                Reader cr=new Reader(control.getInputStream()),vr=new Reader(video.getInputStream());
                assertEquals(HELLO,cr.receive().header().kind());assertEquals(HELLO,vr.receive().header().kind());
                var ready=cr.receive();startup=ready;
                if(ready.header().kind()==FAULT){faults.add(StudioFaults.decode(ready.payload(),session,digest));return;}
                if(ready.header().kind()==ERROR){faults.add(StudioFaults.decodeHost(ready.payload(),session,digest));return;}
                assertEquals(READY,ready.header().kind());
                var b=ByteBuffer.wrap(ready.payload()).order(ByteOrder.LITTLE_ENDIAN);int width=b.getInt(),height=b.getInt();
                control.setSoTimeout(0);video.setSoTimeout(0);
                assertArrayEquals(HexFormat.of().parseHex(digest),Arrays.copyOfRange(ready.payload(),16,48));
                connection=new StudioRuntimeConnection(process,control,video,cr,vr,session,width,height,digest,text(ready.payload(),49),faults::add, e -> {
                    beforeAdmission.accept(e);
                    structured.add(e);
                    logs.add(e.message());
                },io);
            }catch(Throwable failure){close();throw failure;}
        }
        public p.studio.core.runtime.RuntimeConnection connection() {
            if (connection == null) throw new IllegalStateException("Runtime did not become ready: " + faults);
            return connection;
        }

        ExecutionFrame image()throws Exception {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(System.nanoTime()<deadline){ExecutionFrame frame=connection.acquireLatestFrame();if(frame!=null)return frame;Thread.sleep(5);}
            fail("No complete image: "+logs);return null;
        }
        @Override public void close(){
            if(process!=null&&process.isAlive())process.destroyForcibly();
            StudioRuntimeGateway.close(control);StudioRuntimeGateway.close(video);
            if(process!=null)try{process.waitFor(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            if(connection!=null)try{connection.completion().get(3,TimeUnit.SECONDS);}catch(Exception ignored){}
            io.shutdownNow();
        }
    }
    @Test void spriteMetricsCrossTheActualBinaryFrameChannel(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"), "{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"sprite-metrics-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"), "import { Composer } from @sdk:composer; [Frame] fn frame() -> void { let ignored = Composer.emit_screen_sprite(0, 0, 0, 0, 0, 0, false, false, 0); }");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var project = new p.studio.core.project.ProjectCatalogService(root, mapper, new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try (var workers = Executors.newFixedThreadPool(2); var packer = p.packer.Packer.bootstrap(mapper, e -> {})) {
            var shipper = new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null), packer.workspaceService(), mapper, new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build = shipper.prepare(project, e -> {}).completion().toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            try (var run = new Native(root.resolve("build"), null)) {
                run.connection.startExecution().get(3, TimeUnit.SECONDS);
                try (var frame = run.image()) {
                    var metrics = frame.spriteMetrics();
                    assertNotNull(metrics);
                    assertEquals(1, metrics.submitted());
                    assertEquals(1, metrics.invalid());
                    assertEquals(0, metrics.visible());
                }
                run.connection.stopAsync().get(5, TimeUnit.SECONDS);
            }
        }
    }
    @Test void differentLoadedProgramIsRejectedBeforeReadyOrStart() throws Exception {
        try(var nativeRun=new Native(java.nio.file.Path.of(System.getProperty("studio.test.studioCartridge")),"ab".repeat(32))) {
            assertNull(nativeRun.connection);assertEquals(ERROR,nativeRun.startup.header().kind());
            assertTrue(nativeRun.faults.getFirst().message().contains("differs from prepared compilation"));
            assertNull(nativeRun.faults.getFirst().pc());
        }
    }
    @Test void invalidPbxProducesAnInitializationFaultBeforeReadyWithoutInventingPc(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var original=java.nio.file.Path.of(System.getProperty("studio.test.studioCartridge"));
        try(var files=java.nio.file.Files.walk(original)) {
            for(var file:files.toList()) {
                var target=root.resolve(original.relativize(file));
                if(java.nio.file.Files.isDirectory(file))java.nio.file.Files.createDirectories(target);
                else java.nio.file.Files.copy(file,target);
            }
        }
        java.nio.file.Files.write(root.resolve("program.pbx"),new byte[]{1,2,3});
        try(var nativeRun=new Native(root,null)) {
            assertEquals(FAULT,nativeRun.startup.header().kind(),nativeRun.logs.toString());
            var fault=nativeRun.faults.getFirst();assertEquals("vm_init",fault.kind());assertNull(fault.pc());assertNull(fault.span());
            assertTrue(fault.facts().containsKey("initError"));assertNull(nativeRun.connection);
        }
    }
    @Test void realCompiledTrapArrivesBeforeEofAndKeepsItsSourceSpan(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"fault-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),"// ação 😀\r\n[Frame] fn frame() -> void { let zero = 0; let value = 123 / zero; }\r\n");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                java.nio.file.Files.delete(root.resolve("src/main.pbs"));
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);
                assertThrows(ExecutionException.class,()->nativeRun.connection.completion().get(5,TimeUnit.SECONDS));
                var fault=nativeRun.faults.getFirst();assertEquals("vm_trap",fault.kind(),()->nativeRun.faults+"\n"+nativeRun.logs);assertNotNull(fault.pc());assertNotNull(fault.span());
                var source=build.executionSources().sources().get(Math.toIntExact(fault.span().fileId()));
                assertNotNull(source);assertTrue(source.text().contains("123 / zero"));
                assertEquals(build.executionSources().programSha256(),fault.programSha256());
                assertFalse(nativeRun.process.isAlive());
            }
        }
    }
    @Test void collectionMutationThroughAliasArrivesAsStructuredCause(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"fault-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),"import { list } from @sdk:collections; [Frame] fn frame() -> void { let values = new list<int>(); values.add(1); let alias = values; iterate values using value { alias[0] = value + 1; } }");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);
                assertThrows(ExecutionException.class,()->nativeRun.connection.completion().get(5,TimeUnit.SECONDS));
                var fault=nativeRun.faults.getFirst();
                assertEquals("vm_trap",fault.kind()); assertEquals(2L,fault.code()); assertEquals(6L,fault.opcode());
                assertNotNull(fault.pc()); assertEquals(build.executionSources().programSha256(),fault.programSha256());
                assertEquals(1,((Map<?,?>)fault.facts().get("trap")).get("causeCode"));
            }
            var pbx=root.resolve("build/program.pbx");
            java.nio.file.Files.write(pbx,withoutDebug(java.nio.file.Files.readAllBytes(pbx)));
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);
                assertThrows(ExecutionException.class,()->nativeRun.connection.completion().get(5,TimeUnit.SECONDS));
                var fault=nativeRun.faults.getFirst();
                assertNull(fault.span()); assertNotNull(fault.pc());
                assertEquals(1,((Map<?,?>)fault.facts().get("trap")).get("causeCode"));
                assertEquals(p.studio.api.execution.ExecutionSources.digest(java.nio.file.Files.readAllBytes(pbx)),fault.programSha256());
            }
        }
    }
    private static byte[] withoutDebug(byte[] pbx) {
        var source=ByteBuffer.wrap(pbx).order(ByteOrder.LITTLE_ENDIAN);
        int count=source.getInt(8);
        var entries=new java.util.TreeMap<Integer,byte[]>();
        for(int i=0;i<count;i++) {
            int position=32+12*i, kind=source.getInt(position), offset=source.getInt(position+4), length=source.getInt(position+8);
            if(kind!=3) entries.put(kind,Arrays.copyOfRange(pbx,offset,offset+length));
        }
        int size=32+12*entries.size()+entries.values().stream().mapToInt(bytes->bytes.length).sum();
        var result=ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        result.put(pbx,0,32); result.putInt(8,entries.size());
        int offset=32+12*entries.size(); result.position(32);
        for(var entry:entries.entrySet()) { result.putInt(entry.getKey()).putInt(offset).putInt(entry.getValue().length); offset+=entry.getValue().length; }
        for(var bytes:entries.values()) result.put(bytes);
        return result.array();
    }
    @Test void invalidCollectionIndexRemainsGeneric(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"),"{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"fault-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"),"import { list } from @sdk:collections; [Frame] fn frame() -> void { let values = new list<int>(); let value = values[1]; }");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var project=new p.studio.core.project.ProjectCatalogService(root,mapper,new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,e->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build=shipper.prepare(project,e->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(build.success(),build.diagnostics().toString());
            try(var nativeRun=new Native(root.resolve("build"),null)) {
                assertNotNull(nativeRun.connection,nativeRun.faults.toString());
                nativeRun.connection.startExecution().get(3,TimeUnit.SECONDS);
                assertThrows(ExecutionException.class,()->nativeRun.connection.completion().get(5,TimeUnit.SECONDS));
                var fault=nativeRun.faults.getFirst();
                assertEquals(2L,fault.code()); assertEquals(5L,fault.opcode());
                assertFalse(((Map<?,?>)fault.facts().get("trap")).containsKey("causeCode"));
            }
        }
    }
    @Test void liveFramesRemainStableDuringSlowPresentationAndStopIsConfirmed()throws Exception {
        try(var s=new Native()){
            long pid=s.process.pid();s.connection.startExecution().get(3,TimeUnit.SECONDS);
            long first;
            try(var held=s.image()){
                first=held.frameId();byte pixel=held.pixels().get(0);
                Thread.sleep(150);assertEquals(pixel,held.pixels().get(0));assertNull(s.connection.acquireLatestFrame());
            }
            try(var recent=s.image()){assertTrue(recent.frameId()>first+1);}
            s.connection.pause().get(3,TimeUnit.SECONDS);Thread.sleep(40);
            try(var finalFrame=s.connection.acquireLatestFrame()){/* Drain an asynchronous final publication. */}
            Thread.sleep(40);assertNull(s.connection.acquireLatestFrame());
            s.connection.resume().get(3,TimeUnit.SECONDS);try(var resumed=s.image()){assertTrue(resumed.frameId()>first);}
            assertEquals(pid,s.process.pid());s.connection.stopAsync().get(5,TimeUnit.SECONDS);
            assertEquals(0,s.connection.completion().get(1,TimeUnit.SECONDS));assertFalse(s.process.isAlive());
            assertTrue(s.logs.stream().anyMatch(line->line.contains("Runtime stopped")));
            var health = s.structured.stream().map(RuntimeLogEntry::health).filter(Objects::nonNull).toList().getLast();
            assertEquals(p.studio.api.execution.LogHealth.Tail.COMPLETE, health.tail());
            assertEquals(health.finalWatermark(), health.admittedCursor());
            assertTrue(s.structured.stream().map(RuntimeLogEntry::event).filter(Objects::nonNull)
                    .anyMatch(event -> event.nativeContext() != null
                            && event.nativeContext().sessionId().equals("03".repeat(16))
                            && !event.context().getOrDefault("runtimeVersion", "").isBlank()));
        }
    }
    @Test void acceptsTenEventsPerFrameAndKeepsControlResponsiveDuringStalledAdmission(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"), """
                {"name":"log-load","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"), """
                import { Log } from @sdk:log;
                declare global tick: int = 0;
                [Frame] fn frame() -> void {
                    if tick < 60 {
                        for i: int from 0 until 10 {
                            Log.event(2, "qualify.sustained", "qualification", "Tick {tick}", 0, Log.int32_field("tick", tick));
                        }
                    } else if tick < 90 {
                        for i: int from 0 until 20 {
                            Log.event(3, "qualify.burst", "qualification", "Tick {tick}", 0, Log.int32_field("tick", tick));
                        }
                    } else if tick == 90 {
                        Log.event(2, "qualify.end", "qualification", "Workload completed");
                    }
                    tick += 1;
                }
                """);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var project = new p.studio.core.project.ProjectCatalogService(root, mapper,
                new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try (var workers = Executors.newFixedThreadPool(2); var packer = p.packer.Packer.bootstrap(mapper, event -> {})) {
            var shipper = new p.studio.core.shipper.StudioShipperService(
                    p.studio.app.compiler.InstalledCompilerGateway.create(null), packer.workspaceService(),
                    mapper, new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build = shipper.prepare(project, ignored -> {}).completion().toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var readerStalled = new CountDownLatch(1);
            var readerReleased = new CountDownLatch(1);
            var workloadFinished = new CountDownLatch(1);
            var stallOnce = new java.util.concurrent.atomic.AtomicBoolean();
            try (var run = new Native(root.resolve("build"), null, entry -> {
                if (entry.event() == null) return;
                if ("qualify.sustained".equals(entry.event().name()) && stallOnce.compareAndSet(false, true)) {
                    readerStalled.countDown();
                    try { Thread.sleep(1000); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    finally { readerReleased.countDown(); }
                }
                if ("qualify.end".equals(entry.event().name())) workloadFinished.countDown();
            })) {
                run.connection.startExecution().get(5, TimeUnit.SECONDS);
                assertTrue(readerStalled.await(5, TimeUnit.SECONDS), () -> "Events " + run.logs
                        + "; latest health " + run.structured.stream().map(RuntimeLogEntry::health).filter(Objects::nonNull).reduce((a,b) -> b)
                        + "; faults " + run.faults);
                long controlStart = System.nanoTime();
                run.connection.pause().get(5, TimeUnit.SECONDS);
                long pauseMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - controlStart);
                controlStart = System.nanoTime();
                run.connection.resume().get(5, TimeUnit.SECONDS);
                long resumeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - controlStart);
                assertTrue(readerReleased.await(2, TimeUnit.SECONDS));
                assertTrue(workloadFinished.await(8, TimeUnit.SECONDS), () -> "Workload tail missing: " + run.logs.size());
                run.connection.pause().get(5, TimeUnit.SECONDS);
                controlStart = System.nanoTime();
                run.connection.stopAsync().get(5, TimeUnit.SECONDS);
                long stopMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - controlStart);
                var events = run.structured.stream().map(RuntimeLogEntry::event).filter(Objects::nonNull).toList();
                assertEquals(600, events.stream().filter(event -> event.name().equals("qualify.sustained")).count());
                assertEquals(300, events.stream().filter(event -> event.name().equals("qualify.burst")).count());
                var identities = events.stream().map(p.studio.api.execution.StructuredLogEvent::nativeContext)
                        .filter(Objects::nonNull).map(p.studio.api.execution.NativeLogContext::identity).toList();
                assertEquals(identities.size(), new HashSet<>(identities).size());
                var health = run.structured.stream().map(RuntimeLogEntry::health).filter(Objects::nonNull).toList().getLast();
                assertEquals(p.studio.api.execution.LogHealth.Tail.COMPLETE, health.tail());
                System.out.printf(Locale.ROOT, "structured_play_load sustained=600 burstAdmitted=300 pauseMs=%d resumeMs=%d stopMs=%d health=%s%n",
                        pauseMs, resumeMs, stopMs, health);
                assertEquals(java.math.BigInteger.ZERO, health.rejectedPayload());
                assertEquals(java.math.BigInteger.valueOf(300), health.quota());
                assertEquals(health.finalWatermark(), health.admittedCursor());
                assertFalse(health.gap());
            }
        }
    }

    @Test void sustainedStructuredDeliveryHasBoundedP95AfterWarmup(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src"));
        java.nio.file.Files.writeString(root.resolve("prometeu.json"), """
                {"name":"log-latency","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        java.nio.file.Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        java.nio.file.Files.writeString(root.resolve("src/main.pbs"), """
                import { Log } from @sdk:log;
                declare global tick: int = 0;
                [Frame] fn frame() -> void {
                    if tick < 240 {
                        for i: int from 0 until 10 {
                            Log.event(2, "qualify.latency", "qualification", "Tick {tick}", 0, Log.int32_field("tick", tick));
                        }
                    } else if tick == 240 {
                        Log.event(2, "qualify.end", "qualification", "Workload completed");
                    }
                    tick += 1;
                }
                """);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var project = new p.studio.core.project.ProjectCatalogService(root, mapper,
                new p.studio.core.project.ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try (var workers = Executors.newFixedThreadPool(2); var packer = p.packer.Packer.bootstrap(mapper, event -> {})) {
            var shipper = new p.studio.core.shipper.StudioShipperService(
                    p.studio.app.compiler.InstalledCompilerGateway.create(null), packer.workspaceService(),
                    mapper, new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var build = shipper.prepare(project, ignored -> {}).completion().toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            for (int repetition = 1; repetition <= 3; repetition++) verifyDeliveryLatency(root.resolve("build"), repetition);
        }
    }

    private void verifyDeliveryLatency(java.nio.file.Path cartridge, int repetition) throws Exception {
        var startSent = new java.util.concurrent.atomic.AtomicLong();
        var clockAnchor = new java.util.concurrent.atomic.AtomicLong(-1);
        var measuredStart = new java.util.concurrent.atomic.AtomicLong(-1);
        var measuredLast = new java.util.concurrent.atomic.AtomicLong(-1);
        var finished = new CountDownLatch(1);
        var samples = new ConcurrentLinkedQueue<Long>();
        try (var run = new Native(cartridge, null, entry -> {
            var event = entry.event();
            if (event == null) return;
            if (event.name().equals("qualify.end")) {
                finished.countDown();
                return;
            }
            if (!event.name().equals("qualify.latency")) return;
            long time = event.nativeContext().timestampMs().longValueExact();
            clockAnchor.compareAndSet(-1, time);
            int tick = (int) event.properties().get("tick").value();
            if (tick >= 60) {
                measuredStart.compareAndSet(-1, time);
                measuredLast.set(time);
                // The first Frame event is causally after START. Epoch offset therefore
                // contributes only nonnegative time, with 1 ms for native quantization.
                long bound = System.nanoTime() - startSent.get()
                        - TimeUnit.MILLISECONDS.toNanos(time - clockAnchor.get() - 1);
                samples.add(bound);
            }
        })) {
            startSent.set(System.nanoTime());
            run.connection.startExecution().get(5, TimeUnit.SECONDS);
            assertTrue(finished.await(12, TimeUnit.SECONDS), "Sustained workload tail unavailable");
            run.connection.stopAsync().get(5, TimeUnit.SECONDS);
            var sorted = samples.stream().sorted().toList();
            assertEquals(1800, sorted.size());
            double p95Millis = sorted.get((int) Math.ceil(sorted.size() * .95) - 1) / 1_000_000.0;
            System.out.printf(Locale.ROOT, "structured_play rep=%d warmupFrames=60 sampleFrames=180 attemptsPerFrame=10 samples=%d nativeSpanMs=%d p95DeliveryUpperMs=%.3f%n",
                    repetition, sorted.size(), measuredLast.get() - measuredStart.get(), p95Millis);
            assertTrue(p95Millis <= 250.0, "p95 upper bound for delivery to Studio adapter: " + p95Millis + " ms");
        }
    }

    @Test void pauseBeforeStartWaitsForExplicitResume()throws Exception {
        try(var s=new Native()){
            s.connection.pause().get(3,TimeUnit.SECONDS);s.connection.startExecution().get(3,TimeUnit.SECONDS);
            Thread.sleep(80);assertNull(s.connection.acquireLatestFrame());
            s.connection.resume().get(3,TimeUnit.SECONDS);try(var image=s.image()){assertEquals(640,image.width());}
            s.connection.stopAsync().get(5,TimeUnit.SECONDS);
        }
    }
    @Test void brokenVideoAndControlKillTheOwnedProcessAndKeepLogs()throws Exception {
        for(boolean video:new boolean[]{true,false})try(var s=new Native()){
            s.connection.startExecution().get(3,TimeUnit.SECONDS);
            if(video)s.video.close();else s.control.close();
            assertThrows(ExecutionException.class,()->s.connection.completion().get(4,TimeUnit.SECONDS));
            assertFalse(s.process.isAlive());assertTrue(s.logs.stream().anyMatch(line->line.contains("connection failed")));
            assertTrue(s.structured.stream().map(RuntimeLogEntry::health).filter(Objects::nonNull)
                    .anyMatch(health -> health.tail() == p.studio.api.execution.LogHealth.Tail.UNKNOWN_TAIL));
        }
    }
}
