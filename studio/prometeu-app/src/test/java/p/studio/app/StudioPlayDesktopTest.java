package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.execution.*;
import p.studio.api.project.*;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.project.*;
import p.studio.core.execution.DefaultExecutionControllerFactory;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.ui.javafx.window.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual new frontend, real compiler/packer and direct installed native process. */
@org.junit.jupiter.api.Tag("integration")
class StudioPlayDesktopTest {
    @TempDir Path temporary;
    static <T> T fx(Callable<T> action)throws Exception{
        var future=new CompletableFuture<T>();Platform.runLater(()->{try{future.complete(action.call());}catch(Throwable f){future.completeExceptionally(f);}});
        return future.get(15,TimeUnit.SECONDS);
    }
    @BeforeAll static void toolkit()throws Exception{
        var ready=new CompletableFuture<Void>();Platform.startup(()->{Platform.setImplicitExit(false);ready.complete(null);});ready.get(15,TimeUnit.SECONDS);
    }
    @AfterAll static void stopToolkit(){Platform.exit();}

    private record AdmittedCartridge(Path directory, String preparedSha256, String verifiedSha256) { }

    private StudioWindowCoordinator projectWindow(org.springframework.context.ConfigurableApplicationContext app, Stage stage, Path root) throws Exception {
        return projectWindow(app, stage, root, ignored -> { });
    }

    private StudioWindowCoordinator projectWindow(org.springframework.context.ConfigurableApplicationContext app,
            Stage stage, Path root, Consumer<AdmittedCartridge> admitted) throws Exception {
        var initial=p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH);
        var resources=new WindowResources(initial,new p.studio.ui.javafx.preferences.SettingsStore(){
            public p.studio.ui.javafx.appearance.PresentationSettings load(){return initial;}
            public void save(p.studio.ui.javafx.appearance.PresentationSettings value){}
        });
        var catalog=app.getBean(ProjectCatalog.class);var setups=app.getBean(ProjectLocalStudioSetupStore.class);
        var ref=catalog.openProject(root);setups.save(ref,new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"),null));
        var access=app.getBean(ProjectAccessRegistry.class);
        var nativeGateway = new StudioRuntimeGateway(app.getBean(ObjectMapper.class));
        var gateway = new p.studio.core.runtime.RuntimeGateway() {
            @Override public boolean interactive() { return true; }
            @Override public p.studio.core.runtime.RuntimeConnection start(ProjectReference project, ProjectLocalStudioSetup setup,
                    Consumer<p.studio.api.runtime.RuntimeLogEntry> logs) throws Exception {
                return nativeGateway.start(project, setup, logs);
            }
            @Override public p.studio.core.runtime.RuntimeConnection startCartridge(Path cartridge, ProjectReference project,
                    ProjectLocalStudioSetup setup, Consumer<p.studio.api.runtime.RuntimeLogEntry> logs, PlayOptions options,
                    String runId, ExecutionSources sources, Consumer<RuntimeDiagnostic> diagnostics) throws Exception {
                var connection = nativeGateway.startCartridge(cartridge, project, setup, logs, options, runId, sources, diagnostics);
                admitted.accept(new AdmittedCartridge(cartridge, sources.programSha256(), connection.verifiedProgramSha256()));
                return connection;
            }
        };
        var factory=new DefaultExecutionControllerFactory(app.getBean(p.studio.api.shipper.Shipper.class),
                gateway,app.getBean(p.studio.api.operation.OperationExecutor.class),access);
        var known=new KnownProjects(){public List<ProjectReference> listKnownProjects(){return List.of(ref);}public void remember(ProjectReference r){}public void forget(ProjectReference r){}};
        return fx(()->new StudioWindowCoordinator(stage,catalog,known,app.getBean(ProjectSessionFactory.class),factory,
                setups::save,app.getBean("studioExecutor",ExecutorService.class),resources));
    }

    @Test void beaconInspectorChangeBuildsAndStartsTheCartridgeInPlay() throws Exception {
        var root = temporary.resolve("workshop");
        BeaconWorkshopFixture.extract(root, new ObjectMapper());
        try (var app = new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                .web(WebApplicationType.NONE).headless(false).run()) {
            var stage = fx(Stage::new);
            var admitted = new java.util.concurrent.atomic.AtomicReference<AdmittedCartridge>();
            var window = projectWindow(app, stage, root, admitted::set);
            try {
                fx(() -> { window.showLauncher(); window.openProject(root); return null; });
                StudioProjectsDesktopTest.await(() -> fx(() -> window.projectSession() != null));
                var inspector = StudioProjectsDesktopTest.selectWorkshopRobot(stage);
                String selector = "#behaviour-RobotActor-inputBufferTicks";
                StudioProjectsDesktopTest.await(() -> fx(() -> inspector.lookup(selector) != null));
                fx(() -> {
                    var field = (TextField) inspector.lookup(selector);
                    assertEquals("4", field.getText());
                    field.setText("8");
                    ((Button) inspector.lookup("#inspector-apply")).fire();
                    return null;
                });
                StudioProjectsDesktopTest.await(() -> fx(() -> !inspector.isDisabled()));
                var pulse = new EditorScene.PropertyKey("RobotActor", "inputBufferTicks");
                assertEquals(8, ProjectSceneFiles.list(root).getFirst().load().getFirst().properties().get(pulse).value());
                focus(stage);
                fire(stage, "play");
                running(window, stage, () -> "Edited Beacon cartridge must enter Play");
                var cartridge = admitted.get();
                assertNotNull(cartridge, "Play must admit the prepared cartridge");
                var pbx = cartridge.directory().resolve("program.pbx");
                assertTrue(Files.isRegularFile(pbx), "The artifact admitted by Play must exist");
                assertFalse(cartridge.verifiedSha256().isBlank(), "Native READY must identify the loaded program");
                assertEquals(cartridge.preparedSha256(), cartridge.verifiedSha256());
                assertEquals(cartridge.verifiedSha256(), ExecutionSources.digest(Files.readAllBytes(pbx)));
                var evidence = Path.of("build/studio-play-qualification");
                Files.createDirectories(evidence);
                var copy = Files.copy(pbx, evidence.resolve("beacon-inspector-8.pbx"), StandardCopyOption.REPLACE_EXISTING);
                assertEquals(cartridge.verifiedSha256(), ExecutionSources.digest(Files.readAllBytes(copy)));
            } finally {
                fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            }
        }
    }

    @Test void realTrapShowsExecutedSourceAfterEditDeletionAndFailedPreparation() throws Exception {
        Path root=Files.createDirectories(temporary.resolve("diagnostic-project"));Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("prometeu.json"),"""
            {"name":"diagnostic-project","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
            """);
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        String original="// execução 😀\r\n[Frame] fn frame() -> void { let zero = 0; let value = 123 / zero; }\r\n";
        Path source=root.resolve("src/main.pbs");Files.writeString(source,original);
        try(var app=new SpringApplicationBuilder(StudioApplicationConfiguration.class).web(WebApplicationType.NONE).headless(false).run()) {
            Stage stage=fx(Stage::new);
            var window=projectWindow(app, stage, root);
            try {
                fx(()->{window.showLauncher();window.openProject(root);return null;});
                await(()->{try{return fx(()->window.projectSession()!=null);}catch(Exception e){throw new RuntimeException(e);}},()->"Diagnostic project did not open");
                focus(stage);fire(stage,"play");
                Supplier<String> facts=()->{try{return fx(()->window.projectSession().executionSession().snapshot().toString());}catch(Exception e){return e.toString();}};
                await(()->{try{return fx(()->window.projectSession().executionSession().snapshot().state()==ExecutionState.RUNTIME_FAILED);}catch(Exception e){throw new RuntimeException(e);}},facts);
                var diagnostic=fx(()->window.projectSession().executionSession().snapshot().diagnostics().getFirst());
                assertEquals("vm_trap",diagnostic.fault().kind());assertNotNull(diagnostic.fault().pc());
                assertEquals("available",diagnostic.excerpt().availability());assertEquals(2,diagnostic.excerpt().line());
                assertEquals(ExecutionSources.digest(original.getBytes(java.nio.charset.StandardCharsets.UTF_8)),diagnostic.excerpt().revision());
                Files.writeString(source,"// edited after execution\n");Files.delete(source);
                await(()->{try{return fx(()->stage.getScene().lookup("#runtime-diagnostic-source")!=null);}catch(Exception e){throw new RuntimeException(e);}},facts);
                fx(()->{assertTrue(((Label)stage.getScene().lookup("#runtime-diagnostic-source")).getText().contains("123 / zero"));
                    assertTrue(((Label)stage.getScene().lookup("#runtime-diagnostic-location")).getText().contains(":2:"));
                    assertNull(stage.getScene().lookup("#code-editor"));return null;});
                fx(()->{
                    var scene=stage.getScene();
                    scene.getRoot().applyCss();scene.getRoot().layout();
                    var executionPanel=scene.lookup("#gameplay-execution-panel");
                    assertVisibleInExecutionPanel(scene.lookup("#runtime-diagnostic-category"),executionPanel);
                    assertVisibleInExecutionPanel(scene.lookup("#runtime-diagnostic-source"),executionPanel);
                    return null;
                });
                capture(stage,"diagnostic-default.png");
                dragGameplayDivider(stage,.4);
                fx(()->{
                    var scene=stage.getScene();
                    scene.getRoot().applyCss();scene.getRoot().layout();
                    var sourceLabel=scene.lookup("#runtime-diagnostic-source");
                    var pane=scene.lookup("#runtime-diagnostics");
                    var search=scene.lookup("#execution-log-search");
                    var sourceBounds=sourceLabel.localToScene(sourceLabel.getBoundsInLocal());
                    var paneBounds=pane.localToScene(pane.getBoundsInLocal());
                    var searchBounds=search.localToScene(search.getBoundsInLocal());
                    assertTrue(sourceBounds.getHeight()>0 && sourceBounds.getMaxY()<=paneBounds.getMaxY(),
                            "Executed source must fit inside the diagnostic pane");
                    assertTrue(paneBounds.getMaxY()<=searchBounds.getMinY(),
                            "The log toolbar must follow the diagnostic pane");
                    return null;
                });
                capture(stage,"diagnostic-executed-source.png");
                // A later build fails; its message is shown alongside the retained execution.
                focus(stage);fire(stage,"play");
                await(()->{try{return fx(()->window.projectSession().executionSession().snapshot().state()==ExecutionState.PREPARE_FAILED);}catch(Exception e){throw new RuntimeException(e);}},facts);
                var after=fx(()->window.projectSession().executionSession().snapshot().diagnostics());
                assertEquals(2,after.size());assertEquals("preparation",after.getFirst().fault().kind());assertEquals(diagnostic,after.getLast());
                fx(()->{var tabs=(TabPane)stage.getScene().lookup("#project-tabs");tabs.getSelectionModel().select(0);return null;});
                capture(stage,"diagnostic-retained-after-prepare-failure.png");
            } finally {fx(window::closeAsync).toCompletableFuture().get(15,TimeUnit.SECONDS);}
        }
    }
    private static void assertVisibleInExecutionPanel(javafx.scene.Node diagnostic,javafx.scene.Node panel){
        assertNotNull(diagnostic);
        assertNotNull(panel);
        var bounds=diagnostic.localToScene(diagnostic.getBoundsInLocal());
        assertTrue(bounds.getWidth()>0&&bounds.getHeight()>0,diagnostic.getId());
        var ancestor=diagnostic.getParent();
        boolean foundViewport=false;
        while(ancestor!=null&&ancestor!=panel){
            if(ancestor.getStyleClass().contains("viewport")){
                var viewport=ancestor.localToScene(ancestor.getBoundsInLocal());
                assertTrue(viewport.contains(bounds),()->diagnostic.getId()+" bounds "+bounds+" clipped by "+viewport);
                foundViewport=true;
            }
            ancestor=ancestor.getParent();
        }
        assertSame(panel,ancestor);
        assertTrue(foundViewport,diagnostic.getId());
    }
    private static void await(BooleanSupplier condition,Supplier<String> failure)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(System.nanoTime()<deadline){if(condition.getAsBoolean())return;Thread.sleep(25);}fail(failure.get());
    }
    @Test void realPongProjectPlayZoomPauseFocusStopAndClose()throws Exception{
        Path source=Path.of(System.getProperty("studio.test.pong")),root=temporary.resolve("Pong Project");
        try(var files=Files.walk(source)){for(Path file:files.toList()){
            Path relative=source.relativize(file);if(relative.toString().startsWith(".")||relative.toString().startsWith("build"))continue;
            Path target=root.resolve(relative);if(Files.isDirectory(file))Files.createDirectories(target);else Files.copy(file,target);
        }}
        var initial=p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH);
        var resources=new WindowResources(initial,new p.studio.ui.javafx.preferences.SettingsStore(){public p.studio.ui.javafx.appearance.PresentationSettings load(){return initial;}public void save(p.studio.ui.javafx.appearance.PresentationSettings value){}});
        try(var app=new SpringApplicationBuilder(StudioApplicationConfiguration.class).web(WebApplicationType.NONE).headless(false).run()){
            var catalog=app.getBean(ProjectCatalog.class);var setups=app.getBean(ProjectLocalStudioSetupStore.class);
            var ref=catalog.openProject(root);
            setups.save(ref, new ProjectLocalStudioSetup(null, null, new ProjectLocalStudioSetup.AgentIntegrationSetup(1, false, "codex")));
            var access=app.getBean(ProjectAccessRegistry.class);var executor=app.getBean("studioExecutor",ExecutorService.class);
            var delayedPause=new java.util.concurrent.atomic.AtomicBoolean();
            var oldPause=new java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>>();
            var nativeGateway=new StudioRuntimeGateway(app.getBean(ObjectMapper.class));
            p.studio.core.runtime.RuntimeGateway gateway=new p.studio.core.runtime.RuntimeGateway(){
                public boolean interactive(){return true;}
                public p.studio.core.runtime.RuntimeConnection start(ProjectReference p,ProjectLocalStudioSetup s,Consumer<p.studio.api.runtime.RuntimeLogEntry> logs)throws Exception{return start(p,s,logs,PlayOptions.PERSISTENT);}
                public p.studio.core.runtime.RuntimeConnection start(ProjectReference p,ProjectLocalStudioSetup s,Consumer<p.studio.api.runtime.RuntimeLogEntry> logs,PlayOptions options)throws Exception{
                    return start(p,s,logs,options,UUID.randomUUID().toString().replace("-",""),ExecutionSources.EMPTY,d->{});
                }
                public p.studio.core.runtime.RuntimeConnection start(ProjectReference p,ProjectLocalStudioSetup s,Consumer<p.studio.api.runtime.RuntimeLogEntry> logs,PlayOptions options,String runId,ExecutionSources sources,Consumer<RuntimeDiagnostic> diagnostics)throws Exception{
                    return wrap(nativeGateway.start(p, s, logs, options, runId, sources, diagnostics));
                }
                @Override public p.studio.core.runtime.RuntimeConnection startCartridge(Path cartridge, ProjectReference project,
                        ProjectLocalStudioSetup setup, Consumer<p.studio.api.runtime.RuntimeLogEntry> logs, PlayOptions options,
                        String runId, ExecutionSources sources, Consumer<RuntimeDiagnostic> diagnostics) throws Exception {
                    return wrap(nativeGateway.startCartridge(cartridge, project, setup, logs, options, runId, sources, diagnostics));
                }
                private p.studio.core.runtime.RuntimeConnection wrap(p.studio.core.runtime.RuntimeConnection actual) {
                    return new p.studio.core.runtime.RuntimeConnection(){
                        public String verifiedProgramSha256(){return actual.verifiedProgramSha256();}
                        public CompletableFuture<Integer> completion(){return actual.completion();}
                        public CompletableFuture<Void> startExecution(){return actual.startExecution();}
                        public CompletableFuture<Void> pause(){
                            if(!delayedPause.getAndSet(false))return actual.pause();
                            var result=new CompletableFuture<Void>();oldPause.set(result);return actual.pause().thenCompose(v->result);
                        }
                        public CompletableFuture<Void> resume(){return actual.resume();}
                        public CompletableFuture<Void> stopAsync(){return actual.stopAsync();}
                        public ExecutionFrame acquireLatestFrame(){return actual.acquireLatestFrame();}
                        public GameplayTimingSummary gameplayTimingSummary(){return actual.gameplayTimingSummary();}
                        public void input(ExecutionInput value){actual.input(value);}
                        public void close(){actual.close();}
                    };
                }
            };
            var factory=new DefaultExecutionControllerFactory(app.getBean(p.studio.api.shipper.Shipper.class),
                    gateway,app.getBean(p.studio.api.operation.OperationExecutor.class),access);
            var known=new KnownProjects(){public List<ProjectReference> listKnownProjects(){return List.of(ref);}public void remember(ProjectReference r){}public void forget(ProjectReference r){}};
            var runtimeSettings=new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime-settings.json"),new ObjectMapper());
            runtimeSettings.save(System.getProperty("studio.test.runtimeInstall"));String globalRuntime=runtimeSettings.load();
            Stage stage=fx(Stage::new);
            var window=fx(()->new StudioWindowCoordinator(stage,catalog,known,app.getBean(ProjectSessionFactory.class),factory,
                    (project,setup)->{try(var lease=access.enterManual(project.rootPath())){setups.save(project,setup);}},executor,resources,app.getBean(ProjectLanguageCatalog.class),new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("window-state.json"),new ObjectMapper()),runtimeSettings,globalRuntime));
            try{
                fx(()->{window.showLauncher();stage.toFront();stage.requestFocus();assertNotNull(stage.getScene().lookup("#studio-shell"));window.openProject(root);return null;});
                await(()->{try{return fx(()->window.projectSession()!=null);}catch(Exception e){throw new RuntimeException(e);}},()->"Project did not open");
                assertFalse(Files.exists(root.resolve(".codex")), "Opening this project with AI integration disabled must leave the client absent");
                Supplier<String> facts=()->{try{capture(stage,"failure.png");return fx(()->"state="+window.projectSession().executionSession().snapshot().state()+" focused="+stage.isFocused()+" frames="+window.viewport().paintedFrames()+"\n"+((Label)stage.getScene().lookup("#studio-notice")).getText()+"\n"+((p.studio.ui.javafx.play.ExecutionLogConsole)stage.getScene().lookup("#execution-logs")).text());}catch(Exception e){return e.toString();}};
                focus(stage);
                var probe=new Tab("Fixture view",new Label("Tab lifetime probe"));
                fx(()->{var tabs=(TabPane)stage.getScene().lookup("#project-tabs");tabs.getTabs().add(probe);tabs.getSelectionModel().select(probe);
                    assertNull(tabs.lookup("#play"),"Global execution control must be outside tab content");return null;});
                fire(stage,"play");running(window,stage,facts);
                fx(()->{
                    var toggle=(ToggleButton)stage.getScene().lookup("#gameplay-show-logs");
                    var split=(SplitPane)stage.getScene().lookup("#gameplay-split");
                    assertTrue(toggle.isSelected());assertEquals(2,split.getItems().size());
                    toggle.fire();assertFalse(toggle.isSelected());assertEquals(1,split.getItems().size());
                    assertEquals(ExecutionState.RUNNING,window.projectSession().executionSession().snapshot().state());
                    toggle.fire();assertTrue(toggle.isSelected());assertEquals(2,split.getItems().size());
                    return null;
                });
                fx(()->{var tabs=(TabPane)stage.getScene().lookup("#project-tabs");assertEquals("gameplay-tab",tabs.getSelectionModel().getSelectedItem().getId());
                    tabs.getSelectionModel().select(probe);return null;});Thread.sleep(200);
                assertEquals(ExecutionState.RUNNING,fx(()->window.projectSession().executionSession().snapshot().state()),"Changing tabs must not stop or pause the project session");
                fx(()->{var tabs=(TabPane)stage.getScene().lookup("#project-tabs");tabs.getSelectionModel().select(0);tabs.getTabs().remove(probe);return null;});
                await(()->{try{return fx(()->window.viewport().paintedFrames()>3);}catch(Exception e){throw new RuntimeException(e);}},facts);
                fx(()->{assertNull(stage.getScene().lookup("#runtime-path"));assertTrue(projectSettings(stage).isDisable());return null;});
                assertThrows(p.studio.api.automation.ControlDeniedException.class,()->access.enterManual(root));
                assertNull(setups.load(ref).prometeuRuntimePath(),"Inherited default must remain null in project storage");
                fx(()->{
                    var scene=stage.getScene();
                    scene.getRoot().applyCss();scene.getRoot().layout();
                    var table=(TableView<?>)scene.lookup("#execution-log-table");
                    var viewport=table.lookup(".clipped-container");
                    var panel=scene.lookup("#gameplay-execution-panel").lookup(".viewport");
                    var health=scene.lookup("#execution-log-health");
                    assertNotNull(viewport);
                    assertNotNull(panel);
                    assertNotNull(health);
                    var visible=viewport.localToScene(viewport.getBoundsInLocal());
                    var panelBounds=panel.localToScene(panel.getBoundsInLocal());
                    assertFalse(health.isManaged(), "Log statistics must not occupy the output area");
                    assertTrue(table.lookupAll(".table-row-cell").stream().anyMatch(node->{
                        if(!(node instanceof TableRow<?> row)||row.isEmpty()||row.getIndex()<0)return false;
                        var bounds=row.localToScene(row.getBoundsInLocal());
                        return bounds.getHeight()>0
                                && bounds.getMinY()>=Math.max(visible.getMinY(),panelBounds.getMinY())
                                && bounds.getMaxY()<=Math.min(visible.getMaxY(),panelBounds.getMaxY());
                    }),"Default Gameplay must show a complete log row in the output area");
                    return null;
                });
                await(()->{try{return fx(()->window.viewport().gameplayTimingProperty().get()!=null);}catch(Exception e){throw new RuntimeException(e);}},facts);
                fx(() -> {
                    var timing = window.viewport().gameplayTimingProperty().get();
                    assertNotNull(timing, "The packaged Studio host must report a completed timing window");
                    assertTrue(timing.frames() > 0 && timing.peak() >= timing.total());
                    assertTrue(timing.blit() > 0 && timing.preparation() > 0);
                    var bar = stage.getScene().lookup("#gameplay-frame-timing");
                    assertTrue(bar.isVisible());
                    var labels = bar.lookupAll(".label").stream().map(n -> ((Label) n).getText()).toList();
                    assertTrue(labels.stream().anyMatch(text -> text.startsWith("Frame mean ") && text.contains("peak ")));
                    for (String phase : List.of("Command preparation", "Blit", "Remaining")) {
                        assertTrue(labels.stream().anyMatch(text -> text.startsWith(phase) && text.contains("%")));
                    }
                    var sound = (Label) bar.lookup("#gameplay-audio-timing");
                    assertTrue(sound.isVisible());
                    if (timing.audio() == null) {
                        assertEquals("Audio timing unavailable", sound.getText());
                    } else {
                        assertTrue(sound.getText().contains("% of frame") && sound.getText().contains("% of deadline"));
                    }
                    return null;
                });
                capture(stage,"play-default.png");
                assertFalse(fx(()->((MenuBar)stage.getScene().lookup("#studio-menus")).getMenus().getFirst().isShowing()),"Native divider drag requires the menu to be closed");
                double fittedBefore=fx(()->window.viewport().scale());
                double logsBefore=fx(()->((p.studio.ui.javafx.play.ExecutionLogConsole)stage.getScene().lookup("#execution-logs")).getHeight());
                String footerBefore=fx(()->((Label)stage.getScene().lookup("#studio-footer")).getText());
                dragGameplayDivider(stage,.35);
                await(()->{try{return fx(()->window.viewport().scale()<fittedBefore&&((p.studio.ui.javafx.play.ExecutionLogConsole)stage.getScene().lookup("#execution-logs")).getHeight()>logsBefore);}catch(Exception e){throw new RuntimeException(e);}},facts);
                fx(()->{var image=(ImageView)stage.getScene().lookup("#game-image");
                    assertEquals(window.viewport().scale(),image.getFitWidth()/image.getImage().getWidth(),.001);
                    assertEquals(window.viewport().scale(),image.getFitHeight()/image.getImage().getHeight(),.001);
                    assertNotEquals(footerBefore,((Label)stage.getScene().lookup("#studio-footer")).getText());
                    assertEquals(ExecutionState.RUNNING,window.projectSession().executionSession().snapshot().state());return null;});
                capture(stage,"play-logs-expanded.png");
                fx(()->{var manual=(CheckBox)stage.getScene().lookup("#manual-scale");manual.fire();
                    var slider=(Slider)stage.getScene().lookup("#game-scale");slider.setValue(150);
                    var image=(ImageView)stage.getScene().lookup("#game-image");assertEquals(960,image.getFitWidth(),1);assertFalse(image.isSmooth());
                    return null;});
                dragGameplayDivider(stage,.6);
                fx(()->{assertEquals(1.5,window.viewport().scale(),.001,"Divider drag must preserve manual scale");
                    var manual=(CheckBox)stage.getScene().lookup("#manual-scale");var slider=(Slider)stage.getScene().lookup("#game-scale");
                    var image=(ImageView)stage.getScene().lookup("#game-image");assertEquals(960,image.getFitWidth(),1);
                    slider.setValue(400);assertEquals(2560,image.getFitWidth(),1);manual.fire();return null;});
                dragGameplayDivider(stage,.8);
                // Deliver a real key edge through the viewport; Pong leaves its static menu.
                // Zoom popup/native activation can transfer desktop focus. Establish the
                // input precondition explicitly; the later focus-loss checks never resume.
                running(window,stage,facts);
                long before=imageHash(stage);
                fx(()->{assertTrue(stage.isFocused(),"Keyboard qualification requires actual foreground focus");
                    assertEquals(ExecutionState.RUNNING,window.projectSession().executionSession().snapshot().state());
                    var surface=stage.getScene().lookup("#game-surface");surface.requestFocus();
                    surface.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"a","a",KeyCode.A,false,false,false,false));return null;});
                try {
                    await(()->{try{return imageHash(stage)!=before;}catch(Exception e){throw new RuntimeException(e);}},
                            ()->"Keyboard A must move Pong out of its menu\n"+facts.get());
                } finally {
                    fx(()->{stage.getScene().lookup("#game-surface").fireEvent(new KeyEvent(KeyEvent.KEY_RELEASED,"a","a",KeyCode.A,false,false,false,false));return null;});
                }
                fire(stage,"pause");state(window,ExecutionState.PAUSED,facts);
                fx(()->{var button=(ToggleButton)stage.getScene().lookup("#pause");
                    assertEquals("Resume",button.getText());assertEquals(button.getText(),button.getAccessibleText());
                    assertEquals(button.getText(),button.getTooltip().getText());return null;});
                long paused=fx(()->window.viewport().lastFrameId());Thread.sleep(200);
                double pausedScale=fx(()->window.viewport().scale());dragGameplayDivider(stage,.45);
                assertTrue(fx(()->window.viewport().scale()<pausedScale),"Automatic fit must update even without new frames while paused");
                assertEquals(ExecutionState.PAUSED,fx(()->window.projectSession().executionSession().snapshot().state()));
                capture(stage,"paused-logs-expanded.png");dragGameplayDivider(stage,.8);
                assertEquals(paused,fx(()->window.viewport().lastFrameId()));fire(stage,"pause");running(window,stage,facts);
                fx(()->{assertEquals("Pause",((ToggleButton)stage.getScene().lookup("#pause")).getText());return null;});
                // A window owned by Studio is not an application switch.
                Stage owned=fx(()->{var s=new Stage();s.initOwner(stage);s.setScene(new javafx.scene.Scene(new Label("Studio dialog"),240,120));s.show();s.requestFocus();return s;});Thread.sleep(250);
                assertEquals(ExecutionState.RUNNING,fx(()->window.projectSession().executionSession().snapshot().state()));
                fx(()->{owned.hide();stage.requestFocus();stage.setIconified(true);return null;});state(window,ExecutionState.PAUSED,facts);
                fx(()->{stage.setIconified(false);stage.requestFocus();return null;});Thread.sleep(200);
                assertEquals(ExecutionState.PAUSED,fx(()->window.projectSession().executionSession().snapshot().state()));fire(stage,"pause");running(window,stage,facts);
                Stage other=fx(()->{var s=new Stage();s.setTitle("Other application focus probe");s.setScene(new javafx.scene.Scene(new Label("Focus probe"),300,150));s.show();s.requestFocus();return s;});state(window,ExecutionState.PAUSED,facts);
                fx(()->{other.hide();stage.requestFocus();return null;});Thread.sleep(200);
                assertEquals(ExecutionState.PAUSED,fx(()->window.projectSession().executionSession().snapshot().state()));fire(stage,"pause");running(window,stage,facts);
                capture(stage,"play.png");
                if(Boolean.getBoolean("studio.test.playStress")){
                    var process=runtime();long runtimeCpu=cpuNanos(process);
                    long javaCpu=cpuNanos(ProcessHandle.current());
                    long painted=fx(()->window.viewport().paintedFrames());
                    long heapBefore=java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
                    Thread.sleep(30_000);
                    double p95=fx(()->window.viewport().latencyP95Millis());System.out.println("RECEIVE_TO_PAINT_P95_MS="+p95);assertTrue(p95<=33.4,"Idle receive-to-paint p95 "+p95);
                    System.out.println("PAINT_FPS="+(fx(()->window.viewport().paintedFrames())-painted)/30.0);
                    System.out.println("RUNTIME_CPU_SECONDS="+(cpuNanos(process)-runtimeCpu)/1e9);
                    System.out.println("JAVA_CPU_SECONDS="+(cpuNanos(ProcessHandle.current())-javaCpu)/1e9);
                    System.out.println("HEAP_USED_BEFORE_AFTER="+heapBefore+","+java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                    assertEquals(ExecutionState.RUNNING,fx(()->window.projectSession().executionSession().snapshot().state()),facts);
                    assertTrue(fx(stage::isFocused),"Idle-host measurement requires the Studio to retain actual focus");
                    long frame=fx(()->window.viewport().lastFrameId());
                    fx(()->{Thread.sleep(500);return null;});Thread.sleep(70);
                    long afterFreeze=fx(()->window.viewport().lastFrameId());
                    System.out.println("FX_FREEZE_FRAME_IDS="+frame+","+afterFreeze);
                    assertTrue(afterFreeze>frame+15,()->"Runtime must advance while FX is blocked: "+frame+" -> "+afterFreeze+"\n"+facts.get());
                    for(int i=0;i<20;i++){fire(stage,"play");state(window,ExecutionState.STOPPED,facts);Thread.sleep(130);
                        assertEquals(0,runtimeCount());assertEquals(0,heartbeatThreads());
                        fire(stage,"play");running(window,stage,facts);Thread.sleep(50);
                        assertEquals(1,runtimeCount());assertEquals(1,heartbeatThreads());}
                    System.out.println("PLAY_STOP_CYCLES=20");
                }
                fire(stage,"play");state(window,ExecutionState.STOPPED,facts);
                await(()->{try{return fx(()->!projectSettings(stage).isDisable());}catch(Exception e){throw new RuntimeException(e);}},facts);
                try(var lease=access.enterManual(root)){}
                assertFalse(Files.exists(root.resolve(".codex")),"Play must not prepare an AI client");
                assertFalse(Files.exists(root.resolve("build.pmc")));
                fire(stage,"play");running(window,stage,facts);
                delayedPause.set(true);fire(stage,"pause");
                await(()->oldPause.get()!=null,facts);
                fire(stage,"play");state(window,ExecutionState.STOPPED,facts);
                fire(stage,"play");running(window,stage,facts);
                oldPause.get().completeExceptionally(new java.io.IOException("obsolete-pause-result"));
                Thread.sleep(200);
                assertFalse(fx(()->((Label)stage.getScene().lookup("#studio-notice")).getText().contains("obsolete-pause-result")),
                        "An old command must not replace a new execution's feedback");
                runtime().destroyForcibly();state(window,ExecutionState.RUNTIME_FAILED,facts);
                await(()->{try{return fx(()->!projectSettings(stage).isDisable());}catch(Exception e){throw new RuntimeException(e);}},facts);
                assertTrue(fx(()->((p.studio.ui.javafx.play.ExecutionLogConsole)stage.getScene().lookup("#execution-logs")).text().contains("Runtime")));
                fire(stage,"play");running(window,stage,facts);
                fx(()->{window.requestCloseProject();return null;});
                await(()->{try{return fx(()->window.projectSession()==null);}catch(Exception e){throw new RuntimeException(e);}},facts);
                fx(()->{assertTrue(window.launcherStage().isShowing());assertFalse(stage.isShowing());assertNotNull(window.launcherStage().getScene().lookup("#open-project"));return null;});capture(window.launcherStage(),"projects.png");
                assertEquals(0,runtimeCount());assertEquals(0,heartbeatThreads());
            }finally{fx(window::closeAsync).toCompletableFuture().get(15,TimeUnit.SECONDS);}
        }
    }
    static MenuItem projectSettings(Stage stage){return ((MenuBar)stage.getScene().lookup("#studio-menus")).getMenus().stream().flatMap(m->m.getItems().stream()).filter(i->"project-settings".equals(i.getId())).findFirst().orElseThrow();}
    static void fire(Stage stage,String id)throws Exception{fx(()->{ButtonBase button=(ButtonBase)stage.getScene().lookup("#"+id);assertFalse(button.isDisabled(),id+" disabled");button.fire();return null;});}
    static void state(StudioWindowCoordinator w,ExecutionState expected,Supplier<String> facts)throws Exception{
        await(()->{try{return fx(()->w.projectSession().executionSession().snapshot().state()==expected);}catch(Exception e){throw new RuntimeException(e);}},facts);
        Thread.sleep(130);
    }
    static void running(StudioWindowCoordinator w,Stage stage,Supplier<String> facts)throws Exception{
        focus(stage);
        await(()->{try{return fx(()->{var state=w.projectSession().executionSession().snapshot().state();
            if(state==ExecutionState.PAUSED){stage.requestFocus();((ToggleButton)stage.getScene().lookup("#pause")).fire();}
            return state==ExecutionState.RUNNING && stage.isFocused();});}catch(Exception e){throw new RuntimeException(e);}},facts);Thread.sleep(150);
    }
    static void focus(Stage stage)throws Exception{fx(()->{stage.setIconified(false);stage.toFront();stage.requestFocus();
        var header=stage.getScene().lookup("#studio-header");var bounds=header.getBoundsInLocal();
        var point=header.localToScreen(bounds.getCenterX(),bounds.getCenterY());
        var robot=new javafx.scene.robot.Robot();robot.mouseMove(point);robot.mouseClick(MouseButton.PRIMARY);return null;});Thread.sleep(150);}
    static void dragGameplayDivider(Stage stage,double fraction)throws Exception{
        var start=fx(()->{var split=(SplitPane)stage.getScene().lookup("#gameplay-split");var divider=split.lookup(".split-pane-divider");
            assertNotNull(divider);assertTrue(divider.getBoundsInLocal().getHeight()>=6,"Divider must have a usable drag target");
            return divider.localToScreen(divider.getBoundsInLocal().getCenterX(),divider.getBoundsInLocal().getCenterY());});
        var end=fx(()->{var split=(SplitPane)stage.getScene().lookup("#gameplay-split");return split.localToScreen(split.getWidth()/2,split.getHeight()*fraction);});
        dragDivider(start, end);
    }
    static void dragDivider(javafx.geometry.Point2D start, javafx.geometry.Point2D end)throws Exception{
        // Drain the initial MOUSE_MOVED before pressing; a late move ends JavaFX's drag capture.
        var robot=fx(javafx.scene.robot.Robot::new);fx(()->{robot.mouseMove(start);return null;});Thread.sleep(150);
        fx(()->{robot.mousePress(MouseButton.PRIMARY);return null;});
        try{Thread.sleep(80);for(int i=1;i<=24;i++){
            double t=i/24.;fx(()->{robot.mouseMove(start.getX()+(end.getX()-start.getX())*t,start.getY()+(end.getY()-start.getY())*t);return null;});Thread.sleep(15);
        }}finally{fx(()->{robot.mouseRelease(MouseButton.PRIMARY);return null;});}
        Thread.sleep(150);
    }
    static void capture(Stage stage,String name)throws Exception{fx(()->{
        writeCapture(readImage(stage.getScene().snapshot(null)),name);return null;});}
    private static java.awt.image.BufferedImage readImage(javafx.scene.image.Image image) {
        var output=new java.awt.image.BufferedImage((int)image.getWidth(),(int)image.getHeight(),java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<output.getHeight();y++)for(int x=0;x<output.getWidth();x++)output.setRGB(x,y,image.getPixelReader().getArgb(x,y));
        return output;
    }
    private static void writeCapture(java.awt.image.BufferedImage image,String name)throws java.io.IOException {
        Path file=Path.of("build/studio-play-qualification",name);
        Files.createDirectories(file.getParent());
        javax.imageio.ImageIO.write(image,"png",file.toFile());
    }
    static long imageHash(Stage stage)throws Exception{return fx(()->{var image=((ImageView)stage.getScene().lookup("#game-image")).getImage();long hash=1;
        for(int y=0;y<(int)image.getHeight();y++)for(int x=0;x<(int)image.getWidth();x++)hash=31*hash+image.getPixelReader().getArgb(x,y);return hash;});}
    static long runtimeCount(){return ProcessHandle.current().children().filter(p->p.isAlive()&&p.info().command().orElse("").endsWith("/prometeu-runtime")).count();}
    static ProcessHandle runtime(){return ProcessHandle.current().children().filter(p->p.isAlive()&&p.info().command().orElse("").endsWith("/prometeu-runtime")).findFirst().orElseThrow();}
    static long heartbeatThreads(){return Thread.getAllStackTraces().keySet().stream().filter(t->t.isAlive()&&t.getName().equals("studio-play-heartbeat")).count();}
    static long cpuNanos(ProcessHandle process)throws Exception{
        var cpu=process.info().totalCpuDuration();if(cpu.isPresent())return cpu.get().toNanos();
        // HotSpot on this macOS does not expose child CPU duration through ProcessHandle.Info.
        var query=new ProcessBuilder("/bin/ps","-p",Long.toString(process.pid()),"-o","cputime=").start();
        String value=new String(query.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).trim();
        assertTrue(query.waitFor(2,TimeUnit.SECONDS));assertEquals(0,query.exitValue());
        double seconds=0;for(String component:value.split(":"))seconds=seconds*60+Double.parseDouble(component);
        return (long)(seconds*1e9);
    }

    @Test void viewportFitsAndInvertsManualScaleWithoutClampingOutsideTouches()throws Exception{
        var input=new java.util.concurrent.atomic.AtomicReference<>(ExecutionInput.NEUTRAL);
        byte[] pixels=new byte[4*2*4];for(int i=0;i<pixels.length;i+=4){pixels[i+2]=(byte)255;pixels[i+3]=(byte)255;}
        var frame=new java.util.concurrent.atomic.AtomicReference<>(new ExecutionFrame(4,2,1,1,pixels,()->{}));
        ExecutionController controller=new ExecutionController(){
            public p.studio.api.operation.OperationHandle<ExecutionSnapshot> play(){throw new UnsupportedOperationException();}
            public void stop(){}public void close(){}public ExecutionFrame acquireLatestFrame(){return frame.getAndSet(null);}
            public void input(ExecutionInput value){input.set(value);}
        };
        var viewport=fx(()->new p.studio.ui.javafx.play.PlaybackViewport(()->controller,()->ExecutionState.RUNNING));
        Stage stage=fx(()->{var s=new Stage();s.setScene(new javafx.scene.Scene(viewport,500,300));s.show();return s;});
        try{
            await(()->{try{return fx(()->viewport.paintedFrames()==1);}catch(Exception e){throw new RuntimeException(e);}},()->"Frame was not painted");
            fx(()->{assertFalse(viewport.manual());
                ImageView auto=(ImageView)stage.getScene().lookup("#game-image");assertTrue(auto.getFitWidth()>16,"Auto fit must enlarge to the available surface");
                viewport.setManual(true);viewport.setScale(1.5);stage.getScene().getRoot().applyCss();stage.getScene().getRoot().layout();
                assertEquals(6,auto.getFitWidth());pointer(auto,MouseEvent.MOUSE_PRESSED,3.1,1.6);assertEquals(new ExecutionInput(4096,2,1),input.get());
                pointer(auto,MouseEvent.MOUSE_RELEASED,30,30);assertEquals(0,input.get().buttons());
                viewport.setScale(4);stage.getScene().getRoot().layout();
                ImageView image=(ImageView)stage.getScene().lookup("#game-image");assertEquals(0xffff0000,image.getImage().getPixelReader().getArgb(1,1));
                assertEquals(16,image.getFitWidth());
                pointer(image,MouseEvent.MOUSE_PRESSED,6,6);assertEquals(new ExecutionInput(4096,1,1),input.get());
                pointer(image,MouseEvent.MOUSE_DRAGGED,-1,6);assertEquals(0,input.get().buttons());assertEquals(-1,input.get().touchX());
                pointer(image,MouseEvent.MOUSE_DRAGGED,6,6);assertEquals(0,input.get().buttons(),"Reentry while held must not recapture");
                pointer(image,MouseEvent.MOUSE_PRESSED,14,6);assertEquals(new ExecutionInput(4096,3,1),input.get());
                pointer(image,MouseEvent.MOUSE_RELEASED,30,30);assertEquals(0,input.get().buttons());
                var surface=stage.getScene().lookup("#game-surface");
                surface.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"a","a",KeyCode.A,false,false,false,false));assertEquals(16,input.get().buttons());
                viewport.neutralize();assertEquals(0,input.get().buttons());viewport.setManual(false);assertTrue(viewport.scale()>4);return null;});
        }finally{fx(()->{viewport.close();stage.hide();return null;});}
    }
    @Test void timingBarDisplaysWindowSummaryAndUnavailableStates() throws Exception {
        var context = fx(() -> new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message -> fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message -> fail(message)), settings -> {}));
        var timing = new javafx.beans.property.SimpleObjectProperty<GameplayTimingSummary>();
        var bar = fx(() -> new p.studio.ui.javafx.play.GameplayTimingBar(context, timing));
        var stage = fx(() -> { var value = new Stage(); context.attach(bar);
            value.setScene(new javafx.scene.Scene(bar, 900, 160)); value.show(); return value; });
        try {
            fx(() -> {
                timing.set(new GameplayTimingSummary(10_000_000, 2_000_000, 3_000_000, 14_000_000, 5,
                        new GameplayTimingSummary.Audio(1_000_000, 10_000_000, 50, 2, 4)));
                bar.applyCss(); bar.layout();
                var labels = bar.lookupAll(".label").stream().map(n -> ((Label) n).getText()).toList();
                assertTrue(labels.contains("Frame mean 10.000 ms · peak 14.000 ms"));
                assertTrue(labels.stream().anyMatch(text -> text.startsWith("Command preparation 20.00% · 2.000 ms")));
                assertTrue(labels.stream().anyMatch(text -> text.startsWith("Blit 30.00% · 3.000 ms")));
                assertTrue(labels.stream().anyMatch(text -> text.startsWith("Remaining 50.00% · 5.000 ms")));
                var track = (javafx.scene.layout.Pane) bar.getChildren().get(1);
                assertEquals(.2, track.getChildren().get(0).getBoundsInParent().getWidth()/track.getWidth(), .001);
                assertEquals(.3, track.getChildren().get(1).getBoundsInParent().getWidth()/track.getWidth(), .001);
                assertEquals(.5, track.getChildren().get(2).getBoundsInParent().getWidth()/track.getWidth(), .001);
                assertTrue(((Label)bar.lookup("#gameplay-audio-timing")).getText().contains("10.00% of frame"));
                context.update(context.settings().withLanguage(p.studio.ui.javafx.i18n.StudioLanguage.PORTUGUESE));
                assertTrue(bar.lookupAll(".label").stream().map(n -> ((Label)n).getText())
                        .anyMatch(text -> text.startsWith("Média do quadro") && text.contains("pico")));
                timing.set(new GameplayTimingSummary(10_000_000, 2_000_000, 3_000_000, 14_000_000, 5, null));
                assertEquals("Medição de som indisponível", ((Label)bar.lookup("#gameplay-audio-timing")).getText());
                timing.set(null);
                assertFalse(track.isVisible());
                assertTrue(bar.lookupAll(".label").stream().map(n -> ((Label)n).getText())
                        .anyMatch(text -> text.equals("Tempo do quadro indisponível")));
                return null;
            });
        } finally { fx(() -> { stage.hide(); context.close(); return null; }); }
    }
    @Test void structuredConsoleFiltersAndKeepsSelectionWhileEventsArrive() throws Exception {
        var session=new p.studio.core.execution.DefaultExecutionSession();
        var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
        var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
        var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1200,650));value.show();return value;});
        try {
            for(int i=1;i<=12;i++)consoleEvent(session,i,false);
            consoleEvent(session,13,true);
            fx(()->{console.refresh();var table=(TableView<?>)console.lookup("#execution-log-table");
                assertEquals(List.of("Received","Level","Origin","Event name","Count","Message"),
                        table.getColumns().stream().map(TableColumn::getText).toList());
                assertEquals(13,table.getItems().size());
                assertNull(console.lookup("#execution-log-details"));
                table.getSelectionModel().select(12);console.applyCss();console.layout();
                assertTrue(((TextArea)console.lookup("#execution-log-details")).getText().contains("commit\nsecond line"));
                ((Button)console.lookup("#execution-log-copy")).fire();
                assertTrue(Clipboard.getSystemClipboard().getString().contains("stage (string): commit"));return null;});
            consoleEvent(session,14,false);Thread.sleep(120);
            fx(()->{console.refresh();var table=(TableView<?>)console.lookup("#execution-log-table");
                assertEquals(14,table.getItems().size());assertEquals(12,table.getSelectionModel().getSelectedIndex());
                ((TextField)console.lookup("#execution-log-property")).setText("stage");
                ((TextField)console.lookup("#execution-log-value")).setText("commit");console.refresh();
                assertEquals(1,table.getItems().size());assertTrue(console.text().contains("beacon.room.bank_load_failed"));return null;});
            capture(stage,"structured-console-property-filter.png");
            fx(()->{((TextField)console.lookup("#execution-log-property")).clear();
                ((TextField)console.lookup("#execution-log-value")).clear();
                ((TextField)console.lookup("#execution-log-name")).setText("beacon.room.bank_load_failed");console.refresh();
                assertEquals(1,((TableView<?>)console.lookup("#execution-log-table")).getItems().size());return null;});
            assertEquals(14,session.queryLogs(ExecutionLogQuery.all()).entries().size(),"Filtering must preserve original records");
            session.beginPreparationCycle();
            for(int i=1;i<=12;i++)consoleEvent(session,i,false);
            consoleEvent(session,13,true);
            Thread.sleep(120);
            fx(()->{console.refresh();var table=(TableView<?>)console.lookup("#execution-log-table");
                assertEquals(1,table.getItems().size());
                assertTrue(table.getSelectionModel().isEmpty(),"A reused local sequence belongs to the new attempt");
                assertNull(console.lookup("#execution-log-details"));return null;});
        } finally {fx(()->{stage.close();context.close();return null;});session.close();}
    }

    @Test void structuredConsoleSavesUserColumnResizesAndMessageFillsRemainingWidth() throws Exception {
        var session=new p.studio.core.execution.DefaultExecutionSession();
        var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
        var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
        var saved=new java.util.concurrent.atomic.AtomicReference<List<Double>>();
        fx(()->{console.configureColumnWidths(List.of(140d,70d,90d,210d,55d),saved::set);return null;});
        var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1200,650));value.show();value.toFront();value.requestFocus();return value;});
        try {
            StudioProjectsDesktopTest.await(()->fx(()->console.lookup("#execution-log-table .column-header")!=null));
            var table=fx(()->(TableView<?>)console.lookup("#execution-log-table"));
            double previous=fx(()->table.getColumns().getFirst().getWidth());
            double messageBefore=fx(()->table.getColumns().getLast().getWidth());
            fx(()->{assertTrue(((TableView)table).resizeColumn((TableColumn)table.getColumns().getFirst(),30));return null;});
            StudioProjectsDesktopTest.await(()->saved.get()!=null);
            assertTrue(saved.get().getFirst()>previous+10,"The dragged column should be saved");
            assertTrue(fx(()->table.getColumns().getLast().getWidth())<messageBefore-10,"Message absorbs the resized width");
            for(int i=1;i<5;i++) {
                final int index=i;
                double width=fx(()->table.getColumns().get(index).getWidth());
                fx(()->{assertTrue(((TableView)table).resizeColumn((TableColumn)table.getColumns().get(index),10));return null;});
                assertTrue(fx(()->table.getColumns().get(index).getWidth())>width+5);
            }
            double messageWidth=fx(()->table.getColumns().getLast().getWidth());
            fx(()->{assertTrue(((TableView)table).resizeColumn((TableColumn)table.getColumns().getLast(),10));return null;});
            assertTrue(fx(()->table.getColumns().getLast().getWidth())>messageWidth+5);
            fx(()->null);
            StudioProjectsDesktopTest.await(()->saved.get()!=null && saved.get().get(4)<65);
            var remembered=saved.get();saved.set(null);
            double messageAfter=fx(()->table.getColumns().getLast().getWidth());
            fx(()->{stage.setWidth(stage.getWidth()+150);return null;});
            try { StudioProjectsDesktopTest.await(()->fx(()->table.getColumns().getLast().getWidth()>messageAfter+100)); }
            catch (AssertionError failure) {
                System.err.println("COLUMN RESIZE " + fx(()->"before="+messageAfter+" after="+table.getColumns().getLast().getWidth()
                        +" table="+table.getWidth()+" stage="+stage.getWidth()+" columns="+table.getColumns().stream().map(TableColumn::getWidth).toList()));
                throw failure;
            }
            assertNull(saved.get(),"Changing the window size must not overwrite preferred column widths");
            var restored=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
            fx(()->{restored.configureColumnWidths(remembered,ignored->{});context.attach(restored);
                stage.setScene(new javafx.scene.Scene(restored,1200,650));return null;});
            StudioProjectsDesktopTest.await(()->fx(()->restored.lookup("#execution-log-table") instanceof TableView<?> t
                    && Math.abs(t.getColumns().getFirst().getWidth()-remembered.getFirst())<1));
        } finally {fx(()->{stage.close();context.close();return null;});session.close();}
    }

    @Test void structuredConsoleShowsProjectPathsRelativelyWithoutChangingTheRecord() throws Exception {
        var session=new p.studio.core.execution.DefaultExecutionSession();
        var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
        var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
        var path=temporary.resolve("src/main.pbs").toAbsolutePath().normalize().toString();
        fx(()->{console.configureProjectRoot(temporary);return null;});
        var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1000,600));value.show();return value;});
        try {
            session.appendRuntimeLog(ExecutionLogSeverity.INFO,"Loading "+path);
            fx(()->{console.refresh();var table=(TableView<?>)console.lookup("#execution-log-table");
                assertEquals("Loading ./src/main.pbs",table.getColumns().get(5).getCellData(0));return null;});
            assertEquals("Loading "+path,session.queryLogs(ExecutionLogQuery.all()).entries().getFirst().message());
        } finally {fx(()->{stage.close();context.close();return null;});session.close();}
    }

    @Test void structuredConsoleFiltersSeveralLevelsAtOnce() throws Exception {
        var session=new p.studio.core.execution.DefaultExecutionSession();
        var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
        var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
        var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1000,600));value.show();return value;});
        try {
            for(var level:ExecutionLogSeverity.values())session.appendRuntimeLog(level,level.name());
            fx(()->{
                var menu=(MenuButton)console.lookup("#execution-log-level");assertTrue(menu.getPrefWidth()>=160);
                for(var item:menu.getItems()) if(item instanceof CustomMenuItem row
                        && row.getContent() instanceof javafx.scene.layout.HBox box
                        && box.getChildren().getFirst() instanceof CheckBox choice
                        && Set.of("TRACE","INFO","ERROR").contains(choice.getText())) item.fire();
                console.refresh();var table=(TableView<?>)console.lookup("#execution-log-table");
                assertEquals(2,table.getItems().size());
                assertEquals(Set.of("DEBUG","WARN"),Set.of(table.getColumns().get(1).getCellData(0),table.getColumns().get(1).getCellData(1)));
                assertTrue(menu.getText().contains("DEBUG") && menu.getText().contains("WARN"));
                menu.getItems().getFirst().fire();console.refresh();assertEquals(5,table.getItems().size());return null;
            });
        } finally {fx(()->{stage.close();context.close();return null;});session.close();}
    }
    @Test void structuredConsoleFiltersByCheckedOrigins() throws Exception {
        var session = new p.studio.core.execution.DefaultExecutionSession();
        var lastQuery = new java.util.concurrent.atomic.AtomicReference<ExecutionLogQuery>();
        var observedSession = (ExecutionSession) java.lang.reflect.Proxy.newProxyInstance(
                ExecutionSession.class.getClassLoader(), new Class<?>[]{ExecutionSession.class}, (proxy, method, args) -> {
                    assertEquals("queryLogs", method.getName());
                    var query = (ExecutionLogQuery) args[0];
                    lastQuery.set(query);
                    return session.queryLogs(query);
                });
        var context = fx(() -> new p.studio.ui.javafx.appearance.AppearanceContext(
                p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                p.studio.ui.javafx.i18n.Messages.load(message -> fail(message)),
                p.studio.ui.javafx.appearance.FontResources.load(message -> fail(message)), settings -> {}));
        var console = fx(() -> new p.studio.ui.javafx.play.ExecutionLogConsole(context, observedSession, Runnable::run));
        var stage = fx(() -> {
            var value = new Stage();
            context.attach(console);
            value.setScene(new javafx.scene.Scene(console, 1200, 650));
            value.show();
            return value;
        });
        try {
            consoleEvent(session, 1, false);
            consoleEvent(session, 2, false, "vm");
            session.appendRuntimeLog(ExecutionLogSeverity.INFO, "Local output");
            var menu = fx(() -> (MenuButton) console.lookup("#execution-log-origin"));
            fx(() -> {
                var items = menu.getItems().stream().filter(item -> item instanceof CustomMenuItem && !(item instanceof SeparatorMenuItem))
                        .map(CustomMenuItem.class::cast).toList();
                assertEquals("All origins", menu.getText());
                assertTrue(items.stream().allMatch(item -> originCheck(item).isSelected()));
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 2", "Local output");

                menu.show();
                assertTrue(menu.isShowing());
                var build = items.getFirst();
                assertEquals("BUILD", originCheck(build).getText());
                pressOriginKey(build, KeyCode.DOWN);
                pressOriginKey(build, KeyCode.DOWN);
                pressOriginKey(build, KeyCode.ENTER);
                assertFalse(originCheck(build).isSelected(), "Keyboard activation toggles the focused origin once");
                for (var item : items) {
                    if (!Set.of("BUILD", "app", "vm").contains(originCheck(item).getText())) clickOrigin(item);
                }
                assertTrue(menu.isShowing(), "Changing a check keeps the origin popup open");
                assertEquals("2 origins", menu.getText());
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 2");
                captureOriginPopup(stage, menu.getItems().getFirst().getParentPopup());

                var vm = items.stream().filter(item -> originCheck(item).getText().equals("vm")).findFirst().orElseThrow();
                var app = items.stream().filter(item -> originCheck(item).getText().equals("app")).findFirst().orElseThrow();
                clickOrigin(vm);
                assertEquals("app", menu.getText());
                assertTrue(originCheck(app).isDisabled());
                clickOrigin(app);
                assertTrue(originCheck(app).isSelected());
                assertOriginProjection(console, session, lastQuery, "Frame 1");
                pressOriginKey(vm, KeyCode.ESCAPE);
                assertFalse(menu.isShowing());
                return null;
            });
            consoleEvent(session, 3, false, "vm");
            consoleEvent(session, 4, false);
            Thread.sleep(120);
            fx(() -> {
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 4");
                var search = (TextField) console.lookup("#execution-log-search");
                search.setText("4");
                assertOriginProjection(console, session, lastQuery, "Frame 4");
                search.clear();
                menu.show();
                menu.getItems().getFirst().fire();
                assertEquals("All origins", menu.getText());
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 2", "Local output", "Frame 3", "Frame 4");
                return null;
            });
        } finally {
            fx(() -> {stage.close();context.close();return null;});
            session.close();
        }
    }
    private static CheckBox originCheck(CustomMenuItem item) {
        return (CheckBox) ((javafx.scene.layout.HBox) item.getContent()).getChildren().getFirst();
    }
    private static void clickOrigin(CustomMenuItem item) {
        var row = item.getContent();
        row.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 0, 0, MouseButton.PRIMARY, 1,
                false, false, false, false, false, false, false, false, false, true,
                new PickResult(row, 1, 1)));
    }
    private static void pressOriginKey(CustomMenuItem item, KeyCode key) {
        item.getContent().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, false, false, false, false));
    }
    private static void assertOriginProjection(p.studio.ui.javafx.play.ExecutionLogConsole console,
            ExecutionSession session, java.util.concurrent.atomic.AtomicReference<ExecutionLogQuery> lastQuery,
            String... messages) throws Exception {
        console.refresh();
        assertEquals(List.of(messages), console.displayedEntries().stream().map(ExecutionLogEntry::message).toList());
        var displayedQuery = lastQuery.get();
        var exportQuery = new ExecutionLogQuery(0, 2048, displayedQuery.severities(), displayedQuery.sources(),
                displayedQuery.text(), displayedQuery.properties(), displayedQuery.name());
        var entries = new ObjectMapper().readTree(session.exportLogs(exportQuery)).path("entries");
        var exported = new ArrayList<String>();
        entries.forEach(entry -> exported.add(entry.path("message").textValue()));
        assertEquals(List.of(messages), exported);
    }
    private static void captureOriginPopup(Stage stage, ContextMenu popup) throws Exception {
        assertTrue(popup.isShowing());
        var scene = stage.getScene();
        var output = readImage(scene.snapshot(null));
        var menu = readImage(popup.getScene().snapshot(null));
        var graphics = output.createGraphics();
        try {
            int x = (int) Math.round(popup.getX() - stage.getX() - scene.getX());
            int y = (int) Math.round(popup.getY() - stage.getY() - scene.getY());
            graphics.drawImage(menu, x, y, null);
        } finally {
            graphics.dispose();
        }
        writeCapture(output, "structured-console-origin-subset.png");
    }
    @Test void structuredConsoleSustainsSixHundredEventsPerSecond() throws Exception {
        var result=new ArrayList<Map<String,Object>>();
        for(int repetition=0;repetition<3;repetition++) {
            var session=new p.studio.core.execution.DefaultExecutionSession();
            var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                    p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                    p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                    p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
            var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
            var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1200,650));value.show();return value;});
            var emitted=new ConcurrentHashMap<Long,Long>();var seen=new HashSet<Long>();var samples=new ArrayList<Long>();
            var sequence=new java.util.concurrent.atomic.AtomicLong();var clock=System.nanoTime();
            var emitter=Executors.newSingleThreadScheduledExecutor();
            var timer=fx(()->{var value=new javafx.animation.AnimationTimer(){
                public void handle(long now) {
                    console.refresh();console.applyCss();console.layout();
                    var table=(TableView<?>)console.lookup("#execution-log-table");
                    long presented=System.nanoTime();
                    for(int row=0;row<table.getItems().size();row++) {
                        String message=(String)table.getColumns().get(5).getCellData(row);
                        long id=Long.parseLong(message.substring(6));
                        Long started=emitted.get(id);
                        if(started!=null&&seen.add(id)&&started-clock>=1_000_000_000L)samples.add(presented-started);
                    }
                }
            };value.start();return value;});
            try {
                var pending=emitter.scheduleAtFixedRate(()->{
                    if(sequence.get()>=1800)return;
                    for(int index=0;index<10;index++) {long id=sequence.incrementAndGet();emitted.put(id,System.nanoTime());consoleEvent(session,id,false);}
                },0,16_666_667,TimeUnit.NANOSECONDS);
                Thread.sleep(3300);pending.cancel(false);emitter.shutdown();assertTrue(emitter.awaitTermination(2,TimeUnit.SECONDS));
                var measurement=fx(()->{timer.stop();samples.sort(Long::compareTo);assertTrue(samples.size()>900,"Missing presented load samples");
                    double p95=samples.get((int)Math.floor((samples.size()-1)*.95))/1e6;
                    return Map.<String,Object>of("samples",samples.size(),"p95Ms",p95,"maxMs",samples.getLast()/1e6,"admitted",session.queryLogs(ExecutionLogQuery.all()).entries().size());});
                result.add(measurement);assertTrue((double)measurement.get("p95Ms")<=250,measurement.toString());
            } finally {emitter.shutdownNow();fx(()->{timer.stop();stage.close();context.close();return null;});session.close();}
        }
        var report=Map.of("scope","synthetic Core reception to JavaFX applied layout; excludes native and transport latency", "eventsPerSecond",600,
                "warmupSeconds",1,"sampleSeconds",2,"repetitions",result,"os",System.getProperty("os.name"),"arch",System.getProperty("os.arch"),"java",System.getProperty("java.version"));
        var destination=Path.of("build/studio-play-qualification/structured-console-load.json");Files.createDirectories(destination.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(destination.toFile(),report);
    }
    @Test void structuredConsolePresentsNativeSdkEventsWithinBudget() throws Exception {
        Path root=Files.createDirectories(temporary.resolve("native-log-console"));Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("prometeu.json"),"""
                {"name":"native-log-console","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"),"pub fn frame() -> void;");
        Files.writeString(root.resolve("src/main.pbs"),"""
                import { Log } from @sdk:log;
                declare global tick: int = 0;
                [Frame] fn frame() -> void {
                    if tick < 240 {
                        if Log.enabled(2) {
                            for i: int from 0 until 10 {
                                Log.event(2, "qualify.native_console", "qualification", "Tick {tick}", 0, Log.int32_field("tick", tick));
                            }
                        }
                    }
                    tick += 1;
                }
                """);
        var mapper=new ObjectMapper();var project=new ProjectCatalogService(root,mapper,new ProjectLocalStudioSetupStore(mapper)).openProject(root);
        try(var workers=Executors.newFixedThreadPool(2);var packer=p.packer.Packer.bootstrap(mapper,event->{})) {
            var shipper=new p.studio.core.shipper.StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(null),packer.workspaceService(),mapper,new p.studio.app.operation.ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest());
            var prepared=shipper.prepare(project,ignored->{}).completion().toCompletableFuture().get(30,TimeUnit.SECONDS);
            assertTrue(prepared.success(),prepared.diagnostics().toString());
        }
        var measurements=new ArrayList<Map<String,Object>>();
        for(int repetition=0;repetition<3;repetition++) {
            var session=new p.studio.core.execution.DefaultExecutionSession();
            var anchor=new java.util.concurrent.atomic.AtomicLong(-1);var startSent=new java.util.concurrent.atomic.AtomicLong();
            var context=fx(()->new p.studio.ui.javafx.appearance.AppearanceContext(
                    p.studio.ui.javafx.appearance.PresentationSettings.defaults(Locale.ENGLISH),
                    p.studio.ui.javafx.i18n.Messages.load(message->fail(message)),
                    p.studio.ui.javafx.appearance.FontResources.load(message->fail(message)),settings->{}));
            var console=fx(()->new p.studio.ui.javafx.play.ExecutionLogConsole(context,session,Runnable::run));
            var stage=fx(()->{var value=new Stage();context.attach(console);value.setScene(new javafx.scene.Scene(console,1200,650));value.show();return value;});
            var seen=new HashSet<NativeLogContext.Identity>();var samples=new ArrayList<Long>();var finished=new CountDownLatch(1);
            var received=new ConcurrentHashMap<NativeLogContext.Identity,Long>();var callbackBounds=new ConcurrentHashMap<NativeLogContext.Identity,Long>();
            var appendCosts=new ConcurrentHashMap<NativeLogContext.Identity,Long>();var uiDelays=new ArrayList<Long>();var callbackSamples=new ArrayList<Long>();var appendSamples=new ArrayList<Long>();
            var earlyUi=new ArrayList<Long>();var lateUi=new ArrayList<Long>();final int rep=repetition+1;
            var timer=fx(()->{var value=new javafx.animation.AnimationTimer(){
                public void handle(long now) {
                    console.refresh();console.applyCss();console.layout();long presented=System.nanoTime();
                    for(var entry:console.displayedEntries()) {
                        var event=entry.event();if(!event.name().equals("qualify.native_console"))continue;
                        var nativeContext=event.nativeContext();
                        if(!seen.add(nativeContext.identity()))continue;
                        int tick=(int)event.properties().get("tick").value();
                        if(tick>=60) {
                            samples.add(presented-startSent.get()-TimeUnit.MILLISECONDS.toNanos(nativeContext.timestampMs().longValueExact()-anchor.get()-1));
                            var identity=nativeContext.identity();long delay=presented-received.get(identity);uiDelays.add(delay);callbackSamples.add(callbackBounds.get(identity));appendSamples.add(appendCosts.getOrDefault(identity,0L));
                            if(tick<200)earlyUi.add(delay);else lateUi.add(delay);
                        }
                    }
                    if(samples.size()>=1800)finished.countDown();
                }
            };value.start();return value;});
            try(var nativeRun=new p.studio.app.runtime.studio.StudioPlayProcessTest.Native(root.resolve("build"),null,entry->{
                long started=System.nanoTime();NativeLogContext.Identity identity=null;
                if(entry.event()!=null&&entry.event().name().equals("qualify.native_console")) {
                    var nativeContext=entry.event().nativeContext();identity=nativeContext.identity();long timestamp=nativeContext.timestampMs().longValueExact();anchor.compareAndSet(-1,timestamp);
                    received.put(identity,started);callbackBounds.put(identity,started-startSent.get()-TimeUnit.MILLISECONDS.toNanos(timestamp-anchor.get()-1));
                }
                session.appendRuntimeLog(entry);if(identity!=null)appendCosts.put(identity,System.nanoTime()-started);
            })) {
                startSent.set(System.nanoTime());nativeRun.connection().startExecution().get(5,TimeUnit.SECONDS);
                assertTrue(finished.await(12,TimeUnit.SECONDS),"Missing displayed native samples: "+fx(()->samples.size()));
                nativeRun.connection().stopAsync().get(5,TimeUnit.SECONDS);
                var measurement=fx(()->{timer.stop();samples.sort(Long::compareTo);assertEquals(1800,samples.size());
                    return Map.<String,Object>of("repetition",rep,"samples",samples.size(),"p95UpperMs",samples.get((int)Math.ceil(samples.size()*.95)-1)/1e6,"maxUpperMs",samples.getLast()/1e6,
                            "callbackP95UpperMs",percentileMillis(callbackSamples),"uiAfterCallbackP95Ms",percentileMillis(uiDelays),"appendP95Ms",percentileMillis(appendSamples),
                            "earlyUiP95Ms",percentileMillis(earlyUi),"lateUiP95Ms",percentileMillis(lateUi));});
                measurements.add(measurement);
                var phaseTarget=Path.of("build/studio-play-qualification/structured-console-native-phases.json");Files.createDirectories(phaseTarget.getParent());mapper.writerWithDefaultPrettyPrinter().writeValue(phaseTarget.toFile(),Map.of("repetitions",measurements,"thresholdMs",250));
                assertTrue((double)measurement.get("p95UpperMs")<=250,measurement.toString());
                var health=session.queryLogs(ExecutionLogQuery.all()).health();assertEquals(LogHealth.Tail.COMPLETE,health.tail());assertFalse(health.gap());
                assertEquals(java.math.BigInteger.ZERO,health.rejectedPayload());assertEquals(java.math.BigInteger.ZERO,health.quota());
                if(repetition==0)capture(stage,"structured-console-native-load.png");
            } finally {fx(()->{timer.stop();stage.close();context.close();return null;});session.close();}
        }
        var report=Map.of("scope","PBS SDK emission through native Play and Core to JavaFX applied projection/layout; conservative START anchor plus1ms, excludesphysicalscanout",
                "eventsPerSecond",600,"warmupFrames",60,"sampleFrames",180,"repetitions",measurements,"os",System.getProperty("os.name"),"arch",System.getProperty("os.arch"),"java",System.getProperty("java.version"));
        var target=Path.of("build/studio-play-qualification/structured-console-native-load.json");Files.createDirectories(target.getParent());mapper.writerWithDefaultPrettyPrinter().writeValue(target.toFile(),report);
    }
    private static double percentileMillis(List<Long> values) {
        if(values.isEmpty())return 0;var sorted=values.stream().sorted().toList();return sorted.get((int)Math.ceil(sorted.size()*.95)-1)/1e6;
    }
    private static void consoleEvent(p.studio.core.execution.DefaultExecutionSession session,long sequence,boolean failure) {
        consoleEvent(session, sequence, failure, "app");
    }
    private static void consoleEvent(p.studio.core.execution.DefaultExecutionSession session,long sequence,boolean failure,String source) {
        var properties=failure?Map.of("stage",new LogValue("string","commit"),"code",new LogValue("int32",-1)):Map.of("frame",new LogValue("int32",(int)sequence));
        var message=failure?"Bank load failed: commit\nsecond line":"Frame "+sequence;
        var event=new StructuredLogEvent(failure?"beacon.room.bank_load_failed":"beacon.frame","arena",failure?"Bank load failed: {stage}\nsecond line":"Frame {frame}",message,"0",properties,
                new NativeLogContext("console-test",source,java.math.BigInteger.ZERO,java.math.BigInteger.valueOf(sequence),java.math.BigInteger.valueOf(sequence*16),java.math.BigInteger.valueOf(sequence),source.equals("app")?"12345678-1234-4234-8234-1234deadbeef":null));
        session.appendRuntimeLog(new p.studio.api.runtime.RuntimeLogEntry(failure?ExecutionLogSeverity.ERROR:ExecutionLogSeverity.INFO,message,java.time.Instant.now(),event,null));
    }
    static void pointer(ImageView image,javafx.event.EventType<MouseEvent> type,double x,double y){
        var point=image.localToScene(x,y);
        image.fireEvent(new MouseEvent(type,point.getX(),point.getY(),0,0,MouseButton.PRIMARY,1,
                false,false,false,false,type!=MouseEvent.MOUSE_RELEASED,false,false,false,false,false,
                new PickResult(image,point.getX(),point.getY())));
    }
}
