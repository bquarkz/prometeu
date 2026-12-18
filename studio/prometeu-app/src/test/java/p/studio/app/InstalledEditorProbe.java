package p.studio.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.PickResult;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.studio.api.automation.ControlResult;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.app.lsp.InProcessLanguageWorkspace;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.ProjectConnectionFiles;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.StudioWindowCoordinator;
import p.studio.ui.javafx.window.WindowResources;

/** Launched by the installed Java runtime with only installed JARs and these probe classes. */
public final class InstalledEditorProbe {
    private static final String ORIGINAL =
            """
            fn original() -> void {}
            [Frame] fn frame() -> void {}
            """;
    private static final String SAVED = ORIGINAL.replace("original", "savedExample");
    private static final String EDITED = SAVED.replace("savedExample", "editedExample");
    private static final String DRAFT = EDITED.replace("editedExample", "recoveredExample");
    private static final String SOURCE = "src/main.pbs";
    private static final String MOVED = "src/archive/main.pbs";
    private static final String RENAMED = "src/renamed.pbs";
    private static final Path PROJECT_MARKER = Path.of("qualification-project.txt");
    private static volatile Throwable failure;

    public static void main(String[] args) throws Exception {
        Path installation = Path.of(args[0]).toRealPath();
        Path jars = installation.resolve("lib");
        check(
                Path.of(System.getProperty("java.home"))
                        .toRealPath()
                        .equals(installation.resolve("runtime")),
                "Child must use installed Java");
        for (Class<?> product :
                new Class<?>[] {
                    StudioApplicationConfiguration.class,
                    StudioWindowCoordinator.class,
                    InProcessLanguageWorkspace.class,
                    ProjectLocalStudioSetupStore.class,
                    LocalMcpServer.class
                }) {
            Path code =
                    Path.of(product.getProtectionDomain().getCodeSource().getLocation().toURI())
                            .toRealPath();
            check(
                    code.startsWith(jars) && code.toString().endsWith(".jar"),
                    "Product code outside installed JARs: " + code);
        }
        check(
                !Files.exists(Path.of("settings.gradle.kts")) && !Files.exists(Path.of(".git")),
                "Child must run outside the checkout");
        Application.launch(Desktop.class, args);
        if (failure != null) {
            new AssertionError("Installed editor probe failed", failure).printStackTrace();
            System.exit(1);
        }
    }

    public static final class Desktop extends Application {
        private ConfigurableApplicationContext context;
        private StudioWindowCoordinator window;
        private Stage stage;

        @Override
        public void init() {
            context =
                    new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                            .web(WebApplicationType.NONE)
                            .headless(false)
                            .run();
        }

        @Override
        public void start(Stage primary) {
            Platform.setImplicitExit(false);
            stage = primary;
            var settings = PresentationSettings.defaults(Locale.ENGLISH);
            var resources = new WindowResources(settings, new MemorySettings(settings));
            var runtime = context.getBean(RuntimeSettingsStore.class);
            var executionFactory =
                    new p.studio.core.execution.DefaultExecutionControllerFactory(
                            context.getBean(p.studio.api.shipper.Shipper.class),
                            new p.studio.app.runtime.studio.StudioRuntimeGateway(
                                    context.getBean(ObjectMapper.class)),
                            context.getBean(p.studio.api.operation.OperationExecutor.class),
                            context.getBean(p.studio.core.project.ProjectAccessRegistry.class));
            window =
                    new StudioWindowCoordinator(
                            stage,
                            context.getBean(ProjectCatalog.class),
                            context.getBean(KnownProjects.class),
                            context.getBean(ProjectSessionFactory.class),
                            executionFactory,
                            context.getBean(ProjectLocalStudioSetupStore.class)::save,
                            context.getBean(ExecutorService.class),
                            resources,
                            context.getBean(ProjectLanguageCatalog.class),
                            context.getBean(WindowStateStore.class),
                            runtime,
                            runtime.load());
            window.showLauncher();
            Thread.ofPlatform()
                    .daemon()
                    .name("installed-editor-qualification")
                    .start(this::qualify);
        }

        @Override
        public void stop() {
            if (context != null) context.close();
        }

        private void qualify() {
            try {
                String phase = getParameters().getRaw().get(1);
                var catalog = context.getBean(ProjectCatalog.class);
                ProjectReference project;
                if (phase.equals("edit")) {
                    project =
                            catalog.createProject(
                                    new ProjectCreationRequest(
                                            "Installed editor qualification",
                                            catalog.projectsRoot(),
                                            "pbs",
                                            1,
                                            ProjectTarget.Game,
                                            "src",
                                            4,
                                            null));
                    Files.writeString(PROJECT_MARKER, project.rootPath().toString());
                    Files.writeString(project.rootPath().resolve(SOURCE), ORIGINAL);
                    Files.createDirectory(project.rootPath().resolve("src/archive"));
                    Files.writeString(
                            project.rootPath().resolve("src/mod.barrel"),
                            "pub fn frame() -> void;\n");
                } else {
                    project = catalog.openProject(Path.of(Files.readString(PROJECT_MARKER)));
                }
                open(project);
                switch (phase) {
                    case "edit" -> edit(project.rootPath(), project.rootPath().resolve(SOURCE));
                    case "checkpoint" -> checkpoint(project.rootPath());
                    case "recover" -> recover(project.rootPath());
                    default -> throw new AssertionError("Unknown phase: " + phase);
                }
                noForeignEditorFiles(project.rootPath());
                result(fx(window::closeAsync));
                check(
                        !Files.exists(project.rootPath().resolve(ProjectConnectionFiles.RELATIVE)),
                        "Closing the project must remove its MCP publication");
            } catch (Throwable problem) {
                failure = problem;
                try {
                    var closer = fx(() -> window.closeAsync());
                    fx(() -> {
                        var discard = visibleButton("#code-document-close-discard");
                        if (discard != null) discard.fire();
                        return null;
                    });
                    result(closer);
                } catch (Exception cleanup) {
                    problem.addSuppressed(cleanup);
                }
            } finally {
                Platform.exit();
            }
        }

        private void open(ProjectReference project) throws Exception {
            fx(() -> {
                window.openProject(project.rootPath());
                return null;
            });
            await(
                    () ->
                            fx(() ->
                                    window.projectSession() != null
                                            && stage.getScene().lookup("#project-tabs") != null),
                    "project shell");
            fx(() -> {
                stage.setWidth(1250);
                stage.setHeight(900);
                var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
                tabs.getSelectionModel()
                        .select(
                                tabs.getTabs().stream()
                                        .filter(tab -> "code-tab".equals(tab.getId()))
                                        .findFirst()
                                        .orElseThrow());
                return null;
            });
        }

        private void edit(Path root, Path source) throws Exception {
            openSource("code-sources-tree", "main.pbs", "main.pbs", "Project /");
            Node editor = fx(this::editor);
            await(() -> fx(() -> editable(editor)), "editable source");
            fx(() -> {
                replace(editor, ORIGINAL.length(), SAVED);
                check(text(editor).equals(SAVED), "Editor must contain the typed replacement");
                invoke(editor, "undo");
                check(text(editor).equals(ORIGINAL), "Undo must restore the original editor text");
                invoke(editor, "redo");
                check(text(editor).equals(SAVED), "Redo must restore the typed replacement");
                return null;
            });
            check(
                    Files.readString(source).equals(ORIGINAL),
                    "Editor changes must leave saved PBS bytes alone");

            var session = fx(window::projectSession);
            var symbols =
                    result(session.language().workspaceSymbolsEditor("savedExample", () -> false));
            check(
                    symbols.status() == ProjectLanguageService.SymbolStatus.READY
                            && symbols.symbols().stream()
                                    .anyMatch(symbol -> symbol.name().equals("savedExample")),
                    "Manual structural queries must see the editor overlay: " + symbols);
            var connections = context.getBean(LocalMcpServer.class);
            await(
                    () -> Files.isRegularFile(root.resolve(ProjectConnectionFiles.RELATIVE)),
                    "MCP publication");
            var connection = ProjectConnectionFiles.read(root, context.getBean(ObjectMapper.class));
            check(
                    connection.endpoint().equals(connections.connection().endpoint())
                            && connection.instanceId().equals(connections.instanceId()),
                    "Project publication must point to this installed Studio JVM");
            try (var mcp =
                    new McpClient(
                            context.getBean(ObjectMapper.class),
                            connection.endpoint(),
                            connection.credential())) {
                mcp.initialize();
                String denied =
                        mcp.tool("studio_control_acquire", Map.of("projectRoot", root.toString()))
                                .path("structuredContent")
                                .path("error")
                                .path("code")
                                .asText();
                check(denied.equals("NOT_GRANTED"), "Client must wait for manual grant: " + denied);
                check(
                        result(session.automation().grant(false)).status()
                                == ControlResult.Status.DIRTY_DOCUMENTS,
                        "Dirty buffer must block the handoff");
                check(
                        Files.readString(source).equals(ORIGINAL),
                        "Rejected grant must preserve saved PBS bytes");
                save(source, SAVED);
                var grant = result(session.automation().grant(false));
                check(grant.success(), "Saved buffer must allow the handoff: " + grant.status());
                String task =
                        value(
                                        mcp.tool(
                                                "studio_control_acquire",
                                                Map.of("projectRoot", root.toString())))
                                .path("taskId")
                                .asText();
                check(!task.isBlank(), "MCP must acquire a project task");
                await(() -> fx(() -> !editable(editor)), "editor read-only during MCP task");
                var query =
                        value(
                                mcp.tool(
                                        "studio_language_query",
                                        Map.of(
                                                "projectRoot",
                                                root.toString(),
                                                "taskId",
                                                task,
                                                "operation",
                                                "documentSymbols",
                                                "parameters",
                                                Map.of("uri", source.toUri().toString()))));
                check(
                        query.path("result").findValuesAsText("name").contains("savedExample"),
                        "MCP must see the saved symbol: " + query);
                check(
                        query.path("context")
                                .path("document")
                                .path("sha256")
                                .asText()
                                .equals(
                                        HexFormat.of()
                                                .formatHex(
                                                        MessageDigest.getInstance("SHA-256")
                                                                .digest(
                                                                        Files.readAllBytes(
                                                                                source)))),
                        "MCP query must identify the exact saved revision");
                value(
                        mcp.tool(
                                "studio_control_release",
                                Map.of("projectRoot", root.toString(), "taskId", task)));
                await(() -> fx(() -> editable(editor)), "editor returns to manual control");
            }

            relocateAndSave(session, root, source, editor);
            openSource("code-bundled-sources-tree", "SDK/gfx", "main.pbs", "SDK / gfx/main.pbs");
            var sdk = InstalledEditorProbe.class.getResource("/game/stdlib/1/sdk/gfx/main.pbs");
            check(
                    sdk != null && sdk.getProtocol().equals("jar"),
                    "SDK must resolve as an installed JAR resource");
            String sdkText;
            try (var bytes = sdk.openStream()) {
                sdkText = new String(bytes.readAllBytes(), StandardCharsets.UTF_8);
            }
            fx(() -> {
                var viewer = editor();
                check(!editable(viewer), "Installed SDK viewer must be read-only");
                check(
                        text(viewer).equals(sdkText),
                        "SDK viewer must show the exact installed bytes");
                check(
                        ((ButtonBase) stage.getScene().lookup("#code-command-save")).isDisabled(),
                        "Save must be unavailable for an installed document");
                return null;
            });
            System.out.println(
                    "Edit, undo, save, move, rename, MCP handoff and installed SDK verified");
        }

        private void relocateAndSave(ProjectSession session, Path root, Path source, Node editor)
                throws Exception {
            Tab tab = fx(this::activeTab);
            var buffer = openBuffer(session, SOURCE);
            fx(() -> {
                replace(editor, SAVED.length(), EDITED);
                return null;
            });
            var original = buffer.snapshot();
            check(
                    original.dirty() && original.text().equals(EDITED),
                    "Source operations require the actual dirty editor");

            awaitRecoveryCheckpoint(session);
            fileAction("main.pbs", "move");
            chooseFolder("src/archive");
            confirm("move");
            var moved = awaitRelocation(buffer, tab, editor, original, MOVED, true);
            check(
                    !Files.exists(source) && Files.readString(root.resolve(MOVED)).equals(SAVED),
                    "Move must publish only the existing disk bytes");

            fileAction("main.pbs", "undo");
            var restored = awaitRelocation(buffer, tab, editor, moved, SOURCE, true);
            check(
                    !Files.exists(root.resolve(MOVED)) && Files.readString(source).equals(SAVED),
                    "Move undo must restore the original path and saved bytes");
            fx(() -> {
                invoke(editor, "undo");
                check(
                        text(editor).equals(SAVED),
                        "Source relocation must preserve editor undo history");
                invoke(editor, "redo");
                check(
                        text(editor).equals(EDITED),
                        "Redo must restore the dirty text after relocation");
                return null;
            });

            awaitRecoveryCheckpoint(session);
            var beforeRename = buffer.snapshot();
            fileAction("main.pbs", "rename");
            chooseFilename("renamed.pbs");
            confirm("move");
            var renamed = awaitRelocation(buffer, tab, editor, beforeRename, RENAMED, true);
            check(
                    restored.id().equals(renamed.id())
                            && !Files.exists(source)
                            && Files.readString(root.resolve(RENAMED)).equals(SAVED),
                    "Rename must preserve editor identity and disk bytes");

            awaitRecoveryCheckpoint(session);
            check(
                    fx(() -> stage.getScene().lookup("#code-command-saveAs") == null),
                    "Unexpected Save As toolbar button");
            save(root.resolve(RENAMED), EDITED);
        }

        private ProjectDocuments.Document awaitRelocation(
                ProjectDocuments.Editor buffer,
                Tab tab,
                Node editor,
                ProjectDocuments.Document before,
                String path,
                boolean dirty)
                throws Exception {
            try {
                await(
                        () ->
                                path.equals(buffer.snapshot().path())
                                        && fx(() ->
                                                activeLocation().startsWith("Project / " + path)
                                                        && editable(editor)),
                        "rebound tab " + path);
            } catch (AssertionError timeout) {
                var state = buffer.snapshot();
                var feedback =
                        fx(() ->
                                "tab="
                                        + activeLocation()
                                        + ", editable="
                                        + editable(editor)
                                        + ", notice="
                                        + ((Label) stage.getScene().lookup("#studio-notice"))
                                                .getText());
                var root = fx(window::projectSession).projectReference().rootPath();
                throw new AssertionError(
                        "Relocation "
                                + before.path()
                                + " -> "
                                + path
                                + ": buffer ID="
                                + state.id()
                                + ", path="
                                + state.path()
                                + ", binding="
                                + state.binding()
                                + ", revision="
                                + state.revision()
                                + ", "
                                + feedback
                                + ", old path exists="
                                + Files.exists(root.resolve(before.path()))
                                + ", new path exists="
                                + Files.exists(root.resolve(path)),
                        timeout);
            }
            var after = buffer.snapshot();
            check(
                    after.id().equals(before.id())
                            && !after.binding().equals(before.binding())
                            && after.revision() == before.revision()
                            && after.text().equals(before.text())
                            && after.dirty() == dirty,
                    "Relocation must rotate the binding and preserve the document, revision and text");
            fx(() -> {
                check(
                        activeTab() == tab
                                && editor() == editor
                                && text(editor).equals(after.text()),
                        "Relocation must preserve the open tab, editor widget and text");
                return null;
            });
            return after;
        }

        private void awaitRecoveryCheckpoint(ProjectSession session) throws Exception {
            var recovery = session.documents().orElseThrow().recovery().orElseThrow();
            await(
                    () -> {
                        var status = recovery.status();
                        return status.state() == ProjectDocumentRecovery.State.DURABLE
                                && status.durableGeneration() == status.generation()
                                && fx(() ->
                                        stage.getScene().lookup("#code-document-recovery-status")
                                                        instanceof Label shown
                                                && "Recovery checkpoint confirmed"
                                                        .equals(shown.getAccessibleText()));
                    },
                    "durable editor checkpoint before file action");
        }

        private ButtonBase visibleButton(String selector) {
            return Window.getWindows().stream()
                    .filter(window -> window.isShowing() && window.getScene() != null)
                    .map(window -> window.getScene().lookup(selector))
                    .filter(ButtonBase.class::isInstance)
                    .map(ButtonBase.class::cast)
                    .findFirst()
                    .orElse(null);
        }

        private ProjectDocuments.Editor openBuffer(ProjectSession session, String path) {
            var documents = session.documents().orElseThrow();
            var file = new ProjectSourceReader.FileEntry(path);
            var read = session.sourceReader().orElseThrow().read(file, () -> false);
            check(
                    read instanceof ProjectSourceReader.Snapshot,
                    "Cannot read source for installed document admission");
            var prepared =
                    documents.prepare(file, (ProjectSourceReader.Snapshot) read, () -> false);
            check(
                    prepared instanceof ProjectDocuments.Prepared,
                    "Cannot admit installed document: " + prepared);
            return documents.open((ProjectDocuments.Prepared) prepared);
        }

        private void fileAction(String filename, String action) throws Exception {
            String id = "code-file-" + action;
            await(
                    () -> fx(() -> fileRow(tree("code-sources-tree"), filename) != null),
                    "source row for " + id);
            var item =
                    fx(() -> {
                        var cell = fileRow(tree("code-sources-tree"), filename);
                        double x = Math.min(24, cell.getLayoutBounds().getWidth() / 2);
                        double y = cell.getLayoutBounds().getHeight() / 2;
                        var screen = cell.localToScreen(x, y);
                        cell.fireEvent(
                                new ContextMenuEvent(
                                        ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                                        x,
                                        y,
                                        screen.getX(),
                                        screen.getY(),
                                        false,
                                        new PickResult(cell, x, y)));
                        var menu =
                                Window.getWindows().stream()
                                        .filter(ContextMenu.class::isInstance)
                                        .map(ContextMenu.class::cast)
                                        .filter(popup ->
                                                popup.isShowing()
                                                        && "code-file-actions"
                                                                .equals(popup.getId()))
                                        .findFirst()
                                        .orElseThrow();
                        var command =
                                menu.getItems().stream()
                                        .filter(entry -> id.equals(entry.getId()))
                                        .findFirst()
                                        .orElseThrow();
                        check(!command.isDisable(), "Source action is disabled: " + id);
                        menu.hide();
                        return command;
                    });
            Platform.runLater(item::fire);
        }

        private void chooseFolder(String path) throws Exception {
            var dialog = dialog("folder");
            fx(() -> {
                var choices = (TreeView<?>) dialog.getScene().lookup("#code-file-destination-tree");
                selectFolder(choices, path);
                return null;
            });
            confirm("folder");
        }

        private <T> void selectFolder(TreeView<T> choices, String path) {
            var folder = folder(choices.getRoot(), path);
            check(folder != null, "Missing writable destination folder " + path);
            for (var parent = folder.getParent(); parent != null; parent = parent.getParent()) {
                parent.setExpanded(true);
            }
            choices.getSelectionModel().select(choices.getRow(folder));
        }

        private <T> TreeItem<T> folder(TreeItem<T> item, String path) {
            if (item.getValue().toString().endsWith("path=" + path + "]")) return item;
            for (var child : item.getChildren()) {
                var match = folder(child, path);
                if (match != null) return match;
            }
            return null;
        }

        private void chooseFilename(String name) throws Exception {
            var dialog = dialog("filename");
            fx(() -> {
                ((TextField) dialog.getScene().lookup(".text-field")).setText(name);
                return null;
            });
            confirm("filename");
        }

        private void confirm(String purpose) throws Exception {
            var dialog = dialog(purpose);
            fx(() -> {
                var button =
                        (ButtonBase) dialog.getScene().lookup("#code-file-" + purpose + "-confirm");
                check(
                        button != null && !button.isDisabled(),
                        "Cannot confirm source action " + purpose);
                button.fire();
                return null;
            });
        }

        private Window dialog(String purpose) throws Exception {
            await(() -> fx(() -> visibleDialog(purpose) != null), purpose + " confirmation");
            return fx(() -> visibleDialog(purpose));
        }

        private Window visibleDialog(String purpose) {
            return Window.getWindows().stream()
                    .filter(window ->
                            window.isShowing()
                                    && window.getScene() != null
                                    && window.getScene().lookup("#code-file-" + purpose + "-dialog")
                                            != null)
                    .findFirst()
                    .orElse(null);
        }

        private void checkpoint(Path root) throws Exception {
            var source = root.resolve(RENAMED);
            check(
                    Files.readString(source).equals(EDITED),
                    "Saved changes must survive a new installed process");
            openSource("code-sources-tree", "renamed.pbs", "renamed.pbs", "Project / " + RENAMED);
            var recovery =
                    fx(window::projectSession).documents().orElseThrow().recovery().orElseThrow();
            var journal = root.resolve(".studio/document-recovery-v1.bin");
            var previous = recovery.status().durableGeneration();
            fx(() -> {
                Node editor = editor();
                check(text(editor).equals(EDITED), "Reopened editor must load the saved text");
                replace(editor, EDITED.length(), DRAFT);
                editor.getClass()
                        .getMethod("selectRange", int.class, int.class)
                        .invoke(editor, 4, 12);
                return null;
            });
            await(
                    () -> {
                        var status = recovery.status();
                        return status.state() == ProjectDocumentRecovery.State.DURABLE
                                && status.durableGeneration() > previous
                                && status.durableGeneration() == status.generation()
                                && Files.isRegularFile(journal);
                    },
                    "dirty recovery acknowledgement");
            check(
                    Files.getPosixFilePermissions(journal)
                            .equals(PosixFilePermissions.fromString("rw-------")),
                    "Recovery journal must be private");
            check(
                    Files.readString(source).equals(EDITED),
                    "Checkpoint must leave the renamed file unchanged");
            check(
                    !Files.readString(root.resolve(".studio/state.json"))
                            .contains("recoveredExample"),
                    "Ordinary Studio state must not contain the private draft");
            noForeignEditorFiles(root);
            System.out.println("Private dirty checkpoint acknowledged");
            System.out.flush();
            Runtime.getRuntime().halt(42);
        }

        private void recover(Path root) throws Exception {
            var source = root.resolve(RENAMED);
            check(
                    Files.readString(source).equals(EDITED),
                    "The crash must leave the renamed file unchanged");
            await(
                    () ->
                            fx(() ->
                                    editor() != null
                                            && text(editor()).equals(DRAFT)
                                            && editable(editor())),
                    "restored editable dirty buffer");
            fx(() -> {
                var recovered = editor();
                check(
                        activeLocation().startsWith("Project / " + RENAMED),
                        "Recovery must restore the rebound path");
                check(
                        invoke(recovered, "getCaretPosition").equals(12)
                                && invoke(recovered, "getAnchor").equals(4),
                        "Recovery must restore the editor selection");
                return null;
            });
            check(
                    Files.readString(source).equals(EDITED),
                    "Opening a recovery checkpoint must not save it");
            save(source, DRAFT);
            check(
                    !Files.exists(root.resolve(SOURCE)),
                    "Saving the recovered file must preserve its new path");
            System.out.println("Dirty text restored across installed JVMs and saved explicitly");
        }

        private void save(Path source, String expected) throws Exception {
            String path =
                    fx(window::projectSession)
                            .projectReference()
                            .rootPath()
                            .relativize(source)
                            .toString();
            await(
                    () -> fx(() -> !stage.getScene().lookup("#code-command-save").isDisabled()),
                    "Save command");
            fx(() -> {
                ((ButtonBase) stage.getScene().lookup("#code-command-save")).fire();
                return null;
            });
            await(
                    () ->
                            Files.readString(source).equals(expected)
                                    && fx(() ->
                                            stage.getScene()
                                                            .lookup("#code-command-save")
                                                            .isDisabled()
                                                    && activeLocation().equals("Project / " + path)
                                                    && editable(editor())),
                    "completed save");
        }

        private void openSource(String treeId, String query, String filename, String location)
                throws Exception {
            if (treeId.equals("code-sources-tree")) {
                fx(() -> {
                    var toggle =
                            (javafx.scene.control.ToggleButton)
                                    stage.getScene().lookup("#code-show-sources");
                    if (!toggle.isSelected()) toggle.fire();
                    return null;
                });
            }
            await(
                    () ->
                            fx(() ->
                                    tree(treeId) != null
                                            && tree(treeId).getRoot() != null
                                            && !tree(treeId).getRoot().getChildren().isEmpty()),
                    treeId);
            fx(() -> {
                var tree = tree(treeId);
                ((TextField) tree.getParent().lookup(".text-field")).setText(query);
                tree.scrollTo(0);
                return null;
            });
            await(() -> fx(() -> fileRow(tree(treeId), filename) != null), "source row " + query);
            fx(() -> {
                var tree = tree(treeId);
                tree.getSelectionModel().select(fileRow(tree, filename).getIndex());
                tree.requestFocus();
                tree.fireEvent(
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            await(
                    () -> fx(() -> activeLocation().startsWith(location) && editor() != null),
                    "source tab " + location);
        }

        private TreeView<?> tree(String id) {
            return (TreeView<?>) stage.getScene().lookup("#" + id);
        }

        private TreeCell<?> fileRow(TreeView<?> tree, String filename) {
            if (tree == null || tree.getScene() == null) return null;
            tree.getScene().getRoot().applyCss();
            tree.getScene().getRoot().layout();
            for (var node : tree.lookupAll(".tree-cell")) {
                if (node instanceof TreeCell<?> cell
                        && !cell.isEmpty()
                        && (filename.equals(cell.getText())
                                || (cell.getText() != null
                                        && cell.getText().endsWith("/" + filename)))) {
                    return cell;
                }
            }
            return null;
        }

        private Tab activeTab() {
            var tabs = (TabPane) stage.getScene().lookup("#code-document-tabs");
            return tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
        }

        private String activeLocation() {
            var tab = activeTab();
            return tab == null || tab.getTooltip() == null ? "" : tab.getTooltip().getText();
        }

        private Node editor() {
            var tab = activeTab();
            return tab == null || tab.getContent() == null
                    ? null
                    : tab.getContent().lookup(".code-editor");
        }
    }

    record MemorySettings(PresentationSettings load) implements SettingsStore {
        @Override
        public void save(PresentationSettings value) {}
    }

    static final class McpClient implements AutoCloseable {
        private final ObjectMapper mapper;
        private final URI endpoint;
        private final String credential;
        private final HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        private String session;
        private int requestId;

        McpClient(ObjectMapper mapper, URI endpoint, String credential) {
            this.mapper = mapper;
            this.endpoint = endpoint;
            this.credential = credential;
        }

        void initialize() throws Exception {
            var response =
                    send(
                            "initialize",
                            Map.of(
                                    "protocolVersion",
                                    LocalMcpServer.PROTOCOL_VERSION,
                                    "clientInfo",
                                    Map.of("name", "installed-editor-probe", "version", "1"),
                                    "capabilities",
                                    Map.of()),
                            false);
            session = response.headers().firstValue("Mcp-Session-Id").orElseThrow();
            check(
                    mapper.readTree(response.body())
                            .path("result")
                            .path("protocolVersion")
                            .asText()
                            .equals(LocalMcpServer.PROTOCOL_VERSION),
                    "Installed endpoint must negotiate MCP");
            send("notifications/initialized", Map.of(), true);
        }

        JsonNode tool(String name, Map<String, ?> arguments) throws Exception {
            return mapper.readTree(
                            send("tools/call", Map.of("name", name, "arguments", arguments), false)
                                    .body())
                    .path("result");
        }

        private HttpResponse<String> send(
                String method, Map<String, ?> parameters, boolean notification) throws Exception {
            var rpc = mapper.createObjectNode().put("jsonrpc", "2.0").put("method", method);
            if (!notification) rpc.put("id", ++requestId);
            rpc.set("params", mapper.valueToTree(parameters));
            var request =
                    HttpRequest.newBuilder(endpoint)
                            .timeout(Duration.ofSeconds(15))
                            .header("Accept", "application/json, text/event-stream")
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + credential)
                            .header("MCP-Protocol-Version", LocalMcpServer.PROTOCOL_VERSION);
            if (session != null) request.header("Mcp-Session-Id", session);
            var response =
                    client.send(
                            request.POST(HttpRequest.BodyPublishers.ofString(rpc.toString()))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            check(
                    response.statusCode() == (notification ? 202 : 200),
                    method + " HTTP " + response.statusCode());
            return response;
        }

        @Override
        public void close() {
            client.close();
        }
    }

    private static JsonNode value(JsonNode tool) {
        check(
                !tool.isMissingNode() && !tool.path("isError").asBoolean(),
                "MCP tool failed: " + tool);
        return tool.path("structuredContent").path("value");
    }

    private static void noForeignEditorFiles(Path root) throws Exception {
        try (var paths = Files.walk(root)) {
            check(
                    paths.noneMatch(path -> {
                        String name = path.getFileName().toString();
                        return name.equals(".vscode")
                                || name.endsWith(".code-workspace")
                                || path.equals(root.resolve(".studio/lsp.json"));
                    }),
                    "Studio must not generate LSP discovery or VS Code artifacts");
        }
    }

    private static void replace(Node editor, int length, String text) throws Exception {
        editor.getClass()
                .getMethod("replaceText", int.class, int.class, String.class)
                .invoke(editor, 0, length, text);
    }

    private static boolean editable(Node editor) throws Exception {
        return (boolean) invoke(editor, "isEditable");
    }

    private static String text(Node editor) throws Exception {
        return (String) invoke(editor, "getText");
    }

    private static Object invoke(Node editor, String method) throws Exception {
        return editor.getClass().getMethod(method).invoke(editor);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    private static <T> T result(CompletionStage<T> action) throws Exception {
        return action.toCompletableFuture().get(15, TimeUnit.SECONDS);
    }

    private static void await(Callable<Boolean> condition, String description) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            if (condition.call()) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
