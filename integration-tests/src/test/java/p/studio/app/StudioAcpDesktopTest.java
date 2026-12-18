package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.window.*;

/** ACP settings and chat lifecycle desktop scenario. */
@Tag("integration")
final class StudioAcpDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    private static void altEnter(TextArea prompt) {
        prompt.requestFocus();
        prompt.fireEvent(
                new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, true, false));
    }

    @Test
    void acpSettingsLoginSendPermissionsDeleteAndCloseFollowTheSelectedChat() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "ACP Game",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        known.remember(project);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String path) {}
                };
        var connection = new AtomicReference<p.studio.app.acp.CodexAcpConnection>();
        Path globalFile = temporary.resolve("ai-settings.json");
        var globals =
                new p.studio.core.project.preferences.JsonAgentSettingsStore(globalFile, mapper);
        var command =
                List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        System.getProperty("studio.test.classpath"),
                        p.studio.app.acp.AcpFixture.class.getName(),
                        "login-delayed-cancel");
        var legacy =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        mapper.readTree(project.rootPath().resolve(".studio/setup.json").toFile());
        legacy.putObject("acp").put("executable", "/obsolete/npx").putArray("arguments");
        mapper.writeValue(project.rootPath().resolve(".studio/setup.json").toFile(), legacy);
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            var initial = globals.load();
            fx(() -> {
                h.window.setAgentSettings(globals, initial);
                h.window.setAgentConnections(root -> {
                    var c = new p.studio.app.acp.CodexAcpConnection(root, mapper);
                    connection.set(c);
                    return c;
                });
                h.window.openPreferences();
                return null;
            });
            var cancelled = settings();
            fx(() -> {
                assertTrue(cancelled.getScene().lookup("#ai-connect").isDisabled());
                ((TextField) cancelled.getScene().lookup("#ai-executable")).setText("do-not-save");
                return null;
            });
            fire(cancelled, "settings-cancel");
            assertEquals(initial, globals.load());
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var draft = settings();
            fx(() -> {
                ((TextField) draft.getScene().lookup("#ai-executable")).setText(command.getFirst());
                ((TextArea) draft.getScene().lookup("#ai-arguments"))
                        .setText(String.join("\n", command.subList(1, command.size())));
                return null;
            });
            fire(draft, "settings-apply");
            await(() -> fx(() -> !draft.isShowing()));
            open(h, project);
            await(() ->
                    connection.get().status().state()
                            == p.studio.api.ai.AgentConnection.State.CONNECTED);
            fx(() -> {
                h.window.openProjectSettings(false);
                return null;
            });
            var projectSettings = settings();
            assertNull(
                    fx(() -> projectSettings.getScene().lookup("#ai-executable")),
                    "ACP must not be configured per project");
            fire(projectSettings, "settings-cancel");
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var configuration = settings();
            await(() -> fx(() -> !configuration.getScene().lookup("#ai-login").isDisabled()));
            fire(configuration, "ai-login");
            await(() ->
                    connection.get().status().state()
                            == p.studio.api.ai.AgentConnection.State.READY);
            assertEquals(command.getFirst(), globals.load().executable());
            fx(() -> {
                ((ScrollPane)
                                ((javafx.scene.layout.BorderPane)
                                                configuration.getScene().getRoot())
                                        .getCenter())
                        .setVvalue(1);
                return null;
            });
            capture(configuration, "acp-connected-settings");
            fire(configuration, "settings-cancel");
            fire(h.stage, "ai-prompt-toggle");
            fire(h.stage, "ai-compact-new-chat");
            var selector =
                    fx(() -> (ComboBox<Object>) h.stage.getScene().lookup("#ai-chat-select"));
            var a = fx(selector::getValue);
            var prompt = fx(() -> (TextArea) h.stage.getScene().lookup("#ai-prompt"));
            fx(() -> {
                prompt.setText("first line");
                prompt.positionCaret(prompt.getLength());
                prompt.fireEvent(
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertEquals("first line\n", prompt.getText(), "Enter remains a newline");
                assertTrue(
                        ((Button) h.stage.getScene().lookup("#ai-send"))
                                .getTooltip()
                                .getText()
                                .contains("Alt+Enter"));
                prompt.setText("draft A · personagem");
                return null;
            });
            fire(h.stage, "ai-compact-new-chat");
            var b = fx(selector::getValue);
            fx(() -> {
                prompt.setText("hold");
                altEnter(prompt);
                return null;
            });
            var tabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            await(() ->
                    fx(() ->
                            "ai-tab".equals(tabs.getSelectionModel().getSelectedItem().getId())
                                    && prompt.getText().isEmpty()));
            fx(() -> {
                selector.setValue(a);
                return null;
            });
            assertEquals("draft A · personagem", fx(prompt::getText));
            fx(() -> {
                altEnter(prompt);
                assertEquals(
                        "draft A · personagem",
                        prompt.getText(),
                        "Unavailable send must preserve the draft without a newline");
                return null;
            });
            assertTrue(
                    fx(() ->
                            ((p.studio.ui.javafx.components.StudioConversation)
                                            h.stage.getScene().lookup("#ai-conversation"))
                                    .conversation()
                                    .items()
                                    .isEmpty()));
            assertTrue(
                    fx(() ->
                            ((Label) h.stage.getScene().lookup("#ai-connection-status"))
                                    .getText()
                                    .contains("Chat 2")));
            fire(h.stage, "ai-cancel");
            await(() -> Files.exists(project.rootPath().resolve("cancel.requested")));
            assertFalse(fx(() -> h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            Files.writeString(project.rootPath().resolve("release.cancel"), "continue");
            await(() -> fx(() -> h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            fx(() -> {
                selector.setValue(b);
                return null;
            });
            assertEquals("", fx(prompt::getText));
            assertTrue(
                    fx(() ->
                            ((p.studio.ui.javafx.components.StudioConversation)
                                            h.stage.getScene().lookup("#ai-conversation"))
                                    .conversation().items().stream()
                                            .anyMatch(i -> i.state().equals("cancelled"))));
            fx(() -> {
                altEnter(prompt);
                assertEquals("", prompt.getText(), "Empty prompt stays empty");
                assertTrue(h.stage.getScene().lookup("#ai-cancel").isDisabled());
                prompt.setText("reject");
                altEnter(prompt);
                return null;
            });
            await(() ->
                    fx(() ->
                            ((Label) h.stage.getScene().lookup("#ai-activity"))
                                    .getText()
                                    .contains("fixture rejection")));
            assertEquals("reject", fx(prompt::getText));
            fx(() -> {
                prompt.setText("permission");
                return null;
            });
            fire(h.stage, "ai-send");
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .anyMatch(w ->
                                            w.isShowing()
                                                    && w.getScene().lookup("#ai-permission-dialog")
                                                            != null)));
            var permission = chatDialog("ai-permission-dialog");
            capture(permission, "acp-explicit-permission");
            fx(() -> {
                var pane = (DialogPane) permission.getScene().lookup("#ai-permission-dialog");
                ((Button) pane.lookupButton(ButtonType.CANCEL)).fire();
                return null;
            });
            await(() -> fx(() -> h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            assertTrue(
                    Files.readString(project.rootPath().resolve("permission.json"))
                            .contains("cancelled"));
            fx(() -> {
                prompt.setText("tools");
                return null;
            });
            fire(h.stage, "ai-send");
            await(() -> fx(() -> h.stage.getScene().lookup("#ai-cancel").isDisabled()));
            await(() ->
                    fx(() -> {
                        var conversation =
                                (p.studio.ui.javafx.components.StudioConversation)
                                        h.stage.getScene().lookup("#ai-conversation");
                        return conversation.conversation().items().stream()
                                .anyMatch(i ->
                                        i.toolId().equals("t1")
                                                && i.state().equals("completed")
                                                && i.title().equals("Read config")
                                                && i.text().equals("configuration"));
                    }));
            capture(h.stage, "acp-structured-conversation-fixture");
            fx(() -> {
                prompt.setText("hold");
                return null;
            });
            fire(h.stage, "ai-send");
            await(() -> fx(() -> prompt.getText().isEmpty()));
            chatAction(h.stage, "ai-compact-delete-chat");
            fire(chatDialog("ai-delete-dialog"), "ai-dialog-confirm");
            await(() -> Files.exists(project.rootPath().resolve("cancel.requested")));
            assertEquals(
                    2,
                    fx(() -> selector.getItems().size()),
                    "Delete must wait for cancellation to finish");
            Files.writeString(project.rootPath().resolve("release.cancel"), "continue");
            await(() -> fx(() -> selector.getItems().size() == 1));
            assertEquals(a, fx(selector::getValue));
            assertEquals("draft A · personagem", fx(prompt::getText));
            fx(() -> {
                prompt.setText("hold");
                return null;
            });
            fire(h.stage, "ai-send");
            await(() -> fx(() -> prompt.getText().isEmpty()));
            capture(h.stage, "acp-live-conversation-fixture");
            fx(() -> {
                h.window.requestCloseProject();
                return null;
            });
            await(() -> Files.exists(project.rootPath().resolve("cancel.requested")));
            assertNotNull(
                    fx(h.window::projectSession), "Project stays owned until the agent stops");
            Files.writeString(project.rootPath().resolve("release.cancel"), "continue");
            await(() ->
                    fx(() ->
                            h.window.projectSession() == null
                                    && h.window.launcherStage().isShowing()));
            assertEquals(
                    p.studio.api.ai.AgentConnection.State.CLOSED,
                    connection.get().status().state());
            assertFalse(
                    ProcessHandle.of(
                                    Long.parseLong(
                                            Files.readString(
                                                    project.rootPath().resolve("parent.pid"))))
                            .map(ProcessHandle::isAlive)
                            .orElse(false));
            open(h, project);
            fire(h.stage, "ai-prompt-toggle");
            assertEquals(
                    0,
                    fx(() ->
                            ((ComboBox<?>) h.stage.getScene().lookup("#ai-chat-select"))
                                    .getItems()
                                    .size()));
            assertEquals(command.getFirst(), globals.load().executable());
            closeProject(h);
            var second =
                    catalog.createProject(
                            new ProjectCreationRequest(
                                    "Second ACP Game",
                                    catalog.projectsRoot(),
                                    "pbs",
                                    1,
                                    ProjectTarget.Game,
                                    "src",
                                    4,
                                    null));
            open(h, second);
            await(() ->
                    connection.get().status().state()
                            == p.studio.api.ai.AgentConnection.State.CONNECTED);
            assertFalse(
                    mapper.readTree(second.rootPath().resolve(".studio/setup.json").toFile())
                            .has("acp"));
            assertEquals(command.getFirst(), globals.load().executable());
        }
        try (var restarted = harness(catalog, known, setups, windows, runtimes)) {
            var reloaded =
                    new p.studio.core.project.preferences.JsonAgentSettingsStore(
                            globalFile, mapper);
            var initial = reloaded.load();
            fx(() -> {
                restarted.window.setAgentSettings(reloaded, initial);
                restarted.window.setAgentConnections(root -> {
                    var c = new p.studio.app.acp.CodexAcpConnection(root, mapper);
                    connection.set(c);
                    return c;
                });
                return null;
            });
            open(restarted, project);
            await(() ->
                    connection.get().status().state()
                            == p.studio.api.ai.AgentConnection.State.CONNECTED);
            assertEquals(command.getFirst(), reloaded.load().executable());
        }
    }
}
