package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.concurrent.*;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.execution.*;
import p.studio.api.project.*;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.project.*;
import p.studio.core.project.preferences.*;
import static org.junit.jupiter.api.Assertions.*;

class DebugRealWindowTest {
    @BeforeAll static void start() throws Exception { StudioProjectsDesktopTest.start(); }
    @AfterAll static void stop() { javafx.application.Platform.exit(); }
    private static <T> T fx(java.util.concurrent.Callable<T> action) throws Exception { return StudioProjectsDesktopTest.fx(action); }
    private static void await(java.util.concurrent.Callable<Boolean> condition) throws Exception { StudioProjectsDesktopTest.await(condition); }
    private static void fire(javafx.stage.Stage stage, String id) throws Exception { StudioProjectsDesktopTest.fire(stage,id); }
    @TempDir Path root;
    private static String source(javafx.stage.Stage stage) { var node=stage.getScene().lookup("#debug-compiled-source"); return node instanceof Label label ? label.getText() : ""; }
    @Test void playReopensClosedSourceAtTheBreakpoint() throws Exception { exercise(false); }
    @Test void playFindsSourceOpenedFromTheSolution() throws Exception { exercise(true); }
    private void exercise(boolean openFromSolution) throws Exception {
        var example=Path.of(System.getProperty("studio.test.pong"));
        try(var paths=Files.walk(example)) { for(var path:paths.toList()) { var rel=example.relativize(path); if(rel.toString().startsWith("build")||rel.toString().startsWith("."))continue; var dst=root.resolve(rel.toString()); if(Files.isDirectory(path)) Files.createDirectories(dst); else Files.copy(path,dst,StandardCopyOption.REPLACE_EXISTING); } }
        var lines = Files.readAllLines(root.resolve("src/game/main.pbs"));
        int firstBreakpoint = lineContaining(lines, "let confirm = Pad.pressed(Button.A);");
        int lastStep = lineContaining(lines, "let back = Pad.pressed(Button.B);");
        int callBreakpoint = lineContaining(lines, "director.advance(confirm, start, back);");
        int updateDeclaration = lineContaining(lines, "implements Updatable for MatchDirector") + 1;
        var mapper = new ObjectMapper();
        try (var app = new SpringApplicationBuilder(StudioApplicationConfiguration.class).web(WebApplicationType.NONE).headless(false).run()) {
            var catalog = app.getBean(ProjectCatalog.class);
            var ref = catalog.openProject(root);
            var setups = app.getBean(ProjectLocalStudioSetupStore.class);
            setups.save(ref, new ProjectLocalStudioSetup(null, null, new ProjectLocalStudioSetup.AgentIntegrationSetup(1, false, "codex")));
            var known = new KnownProjectsService(root.resolve("known.txt"), catalog);
            var windows = new JsonWindowStateStore(root.resolve("window.json"), mapper);
            var runtimes = new JsonRuntimeSettingsStore(root.resolve("runtime.json"), mapper);
            runtimes.save(System.getProperty("studio.test.runtimeInstall"));
            var runs = new java.util.concurrent.CopyOnWriteArrayList<p.studio.app.runtime.studio.StudioPlayProcessTest.Native>();
            p.studio.core.runtime.RuntimeGateway realHost = new p.studio.core.runtime.RuntimeGateway() {
                public boolean interactive(){return true;}
                public p.studio.core.runtime.RuntimeConnection start(ProjectReference p,ProjectLocalStudioSetup s,java.util.function.Consumer<p.studio.api.runtime.RuntimeLogEntry> logs){throw new UnsupportedOperationException();}
                public p.studio.core.runtime.RuntimeConnection startCartridge(Path cartridge,ProjectReference p,ProjectLocalStudioSetup s,java.util.function.Consumer<p.studio.api.runtime.RuntimeLogEntry> logs,PlayOptions o,String runId,ExecutionSources sources,java.util.function.Consumer<RuntimeDiagnostic> diagnostics)throws Exception {
                    var run=new p.studio.app.runtime.studio.StudioPlayProcessTest.Native(cartridge,null,logs);runs.add(run);return run.connection();
                }
            };
            var executions = new p.studio.core.execution.DefaultExecutionControllerFactory(
                    app.getBean(p.studio.api.shipper.Shipper.class),
                    realHost,
                    app.getBean(p.studio.api.operation.OperationExecutor.class),
                    app.getBean(ProjectAccessRegistry.class));
            try (var h = new StudioProjectsDesktopTest().launch(catalog, known, setups, windows, runtimes,
                    executions, app.getBean(ProjectSessionFactory.class))) {
                StudioProjectsDesktopTest.openCode(h, ref);
                fx(() -> {
                    var debug = h.stage().getScene().lookup("#play-debug");
                    var play = h.stage().getScene().lookup("#play");
                    assertSame(debug.getParent(), play.getParent());
                    var row = (javafx.scene.layout.HBox) play.getParent();
                    assertTrue(row.getChildren().indexOf(debug) < row.getChildren().indexOf(play));
                    return null;
                });
                var tree = StudioProjectsDesktopTest.showFilesForOpening(h);
                var openLeaf = StudioProjectsDesktopTest.class.getDeclaredMethod("openDocumentLeaf", TreeView.class, String.class);
                openLeaf.setAccessible(true);
                openLeaf.invoke(null, tree, "main.pbs");
                await(() -> fx(() -> h.stage().getScene().lookup(".code-editor") instanceof org.fxmisc.richtext.CodeArea));
                fx(() -> { var area=(org.fxmisc.richtext.CodeArea)h.stage().getScene().lookup(".code-editor"); area.moveTo(firstBreakpoint - 1,0);area.requestFollowCaret();return null; });
                await(() -> fx(() -> h.stage().getScene().lookup("#code-breakpoint-" + firstBreakpoint) instanceof Button button && !button.isDisabled()));
                fire(h.stage(), "code-breakpoint-" + firstBreakpoint);
                fx(() -> { var area=(org.fxmisc.richtext.CodeArea)h.stage().getScene().lookup(".code-editor");area.moveTo(callBreakpoint - 1,0);area.requestFollowCaret();return null; });
                await(() -> fx(() -> h.stage().getScene().lookup("#code-breakpoint-" + callBreakpoint) instanceof Button button && !button.isDisabled()));
                fire(h.stage(), "code-breakpoint-" + callBreakpoint);
                fx(() -> { for(var node:h.stage().getScene().getRoot().lookupAll(".tab-pane")) { var pane=(TabPane)node; for(var tab:pane.getTabs()) if("main.pbs".equals(tab.getText())) { tab.getOnCloseRequest().handle(new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)); return null; }} throw new AssertionError("source tab not found"); });
                await(() -> fx(() -> h.stage().getScene().lookup(".code-editor")==null));
                if (openFromSolution) {
                    fire(h.stage(), "code-show-solution");
                    var awaitTree=StudioProjectsDesktopTest.class.getDeclaredMethod("awaitDocumentTree", StudioProjectsDesktopTest.Harness.class, String.class, String.class);
                    awaitTree.setAccessible(true);
                    var solution=(TreeView<?>)awaitTree.invoke(null,h,"code-sources-tree","solution");
                    openLeaf.invoke(null,solution,"main.pbs");
                    await(() -> fx(() -> h.stage().getScene().lookup(".code-editor") != null));
                }
                fire(h.stage(), "play-debug");
                fx(() -> { h.stage().toFront(); h.stage().requestFocus(); return null; });
                fire(h.stage(), "play");
                try { await(() -> fx(() -> h.window().projectSession().executionSession().snapshot().state() == ExecutionState.PAUSED)); }
                catch (AssertionError failure) { System.err.println("DEBUG SNAPSHOT: " + h.window().projectSession().executionSession().snapshot()); System.err.println("NOTICE: " + fx(() -> ((Label)h.stage().getScene().lookup("#studio-notice")).getText())); throw failure; }
                if (h.window().projectSession().executionSession().snapshot().breakpoints().stream()
                        .noneMatch(b -> b.status() == DebugBreakpointBinding.Status.HIT)) {
                    fx(() -> { h.stage().toFront(); h.stage().requestFocus(); return null; });
                    await(() -> fx(() -> h.stage().getScene().lookup("#pause") instanceof ButtonBase button && !button.isDisabled()));
                    fire(h.stage(), "pause");
                }
                await(() -> h.window().projectSession().executionSession().snapshot().breakpoints().stream()
                        .anyMatch(b -> b.status() == DebugBreakpointBinding.Status.HIT));
                await(() -> fx(() -> "code-tab".equals(((TabPane)h.stage().getScene().lookup("#project-tabs")).getSelectionModel().getSelectedItem().getId())));
                await(() -> fx(() -> h.stage().getScene().lookup("#debug-frames") != null));
                await(() -> fx(() -> source(h.stage()).contains("main.pbs:" + firstBreakpoint + ":")));
                try { await(() -> fx(() -> h.stage().getScene().lookup(".code-editor") != null)); } catch (AssertionError failure) { System.err.println("VISIBLE LABELS="+fx(() -> h.stage().getScene().getRoot().lookupAll(".label").stream().filter(n->n.isVisible() && n instanceof Label).map(n->((Label)n).getText()).filter(t->t!=null&&!t.isBlank()).toList())); throw failure; }
                await(() -> fx(() -> h.stage().getScene().lookup("#code-breakpoint-" + firstBreakpoint) instanceof Button button
                        && button.getStyleClass().contains("breakpoint-hit") && button.getGraphic()!=null));
                await(() -> fx(() -> hasContext((org.fxmisc.richtext.CodeArea)h.stage().getScene().lookup(".code-editor"), firstBreakpoint - 1)));
                for(int i=0;i<lastStep-firstBreakpoint;i++) {
                    String previous=fx(() -> source(h.stage()));
                    fx(() -> { h.stage().getScene().getRoot().fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",javafx.scene.input.KeyCode.F6,false,false,false,false)); return null; });
                    await(() -> fx(() -> !source(h.stage()).isEmpty() && !source(h.stage()).equals(previous)));
                }
                await(() -> fx(() -> source(h.stage()).contains("main.pbs:" + lastStep + ":")));
                var area=fx(() -> (org.fxmisc.richtext.CodeArea)h.stage().getScene().lookup(".code-editor"));
                await(() -> fx(() -> area.getParagraph(lastStep - 1).getParagraphStyle().contains("debug-execution-line")));
                await(() -> fx(() -> h.stage().getScene().getRoot().lookupAll(".paragraph-box").stream().anyMatch(n -> n.getPseudoClassStates().contains(javafx.css.PseudoClass.getPseudoClass("debug-execution")))));
                fx(() -> { h.stage().getScene().getRoot().fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",javafx.scene.input.KeyCode.F9,false,false,false,false)); return null; });
                await(() -> fx(() -> source(h.stage()).contains("main.pbs:" + callBreakpoint + ":")));
                await(() -> fx(() -> area.getParagraph(callBreakpoint - 1).getParagraphStyle().contains("debug-execution-line")));
                await(() -> fx(() -> h.stage().getScene().lookup("#code-breakpoint-" + callBreakpoint) instanceof Button button
                        && button.getStyleClass().contains("breakpoint-hit") && button.getGraphic()!=null));
                StudioPlayDesktopTest.capture(h.stage(),"debug-breakpoint-pixel.png");
                String before=fx(area::getText);
                fx(() -> { assertFalse(area.isEditable()); area.requestFocus(); area.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_TYPED,"x","x",javafx.scene.input.KeyCode.UNDEFINED,false,false,false,false)); return null; });
                assertEquals(before,fx(area::getText));
                assertTrue(fx(() -> area.getParagraph(callBreakpoint - 1).getParagraphStyle().contains("debug-execution-line")));
                fx(() -> { h.stage().getScene().getRoot().fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",javafx.scene.input.KeyCode.F7,false,false,false,false)); return null; });
                await(() -> fx(() -> !source(h.stage()).isEmpty() && !source(h.stage()).contains("main.pbs:" + callBreakpoint + ":")));
                try { await(() -> fx(() -> hasContext(area,area.getCurrentParagraph()))); }
                catch (AssertionError failure) {
                    System.err.println("CONTEXT " + fx(() -> "line=" + area.getCurrentParagraph() + " first="
                            + area.firstVisibleParToAllParIndex() + " count=" + area.getVisibleParagraphs().size()
                            + " source=" + source(h.stage())));
                    throw failure;
                }
                fx(() -> { h.stage().getScene().getRoot().fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",javafx.scene.input.KeyCode.F8,false,false,false,false)); return null; });
                try {
                    await(() -> fx(() -> source(h.stage()).contains("main.pbs:" + callBreakpoint + ":")
                            || source(h.stage()).contains("main.pbs:" + (callBreakpoint + 1) + ":")
                            || source(h.stage()).contains("main.pbs:" + updateDeclaration + ":")));
                } catch (AssertionError failure) {
                    System.err.println("STEP OUT SOURCE: " + fx(() -> source(h.stage())));
                    throw failure;
                }
                fire(h.stage(), "play");
                await(() -> fx(() -> h.stage().getScene().lookup(".code-editor") instanceof org.fxmisc.richtext.CodeArea current && current.isEditable()));

            }
            for(var run:runs)run.close();
        }
    }
    private static int lineContaining(java.util.List<String> lines, String statement) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(statement)) return i + 1;
        }
        throw new AssertionError("Pong source does not contain " + statement);
    }

    private static boolean hasContext(org.fxmisc.richtext.CodeArea area, int line) {
        if (area==null || area.getVisibleParagraphs().size()<7) return false;
        int first=area.visibleParToAllParIndex(0);
        int last=area.visibleParToAllParIndex(area.getVisibleParagraphs().size()-1);
        return line-first>=Math.min(3,line) && last-line>=Math.min(3,area.getParagraphs().size()-1-line);
    }
}
