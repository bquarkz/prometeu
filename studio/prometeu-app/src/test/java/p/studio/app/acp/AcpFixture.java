package p.studio.app.acp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * A real stdio peer, deliberately independent from the production client. No model or credentials.
 */
public final class AcpFixture {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static String pendingPrompt, session;
    private static int sessions;
    private static String mode;

    public static void main(String[] args) throws Exception {
        mode = args.length == 0 ? "normal" : args[0];
        if (mode.equals("child")) {
            Thread.sleep(600_000);
            return;
        }
        Files.writeString(Path.of("parent.pid"), "" + ProcessHandle.current().pid());
        if (mode.equals("tree")) {
            var child =
                    new ProcessBuilder(javaCommand("child"))
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
            Files.writeString(Path.of("child.pid"), "" + child.pid());
        }
        try (var input = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = input.readLine()) != null; ) {
                JsonNode message = JSON.readTree(line);
                String method = message.path("method").asText();
                var p = message.path("params");
                String id = message.path("id").asText();
                switch (method) {
                    case "initialize" -> {
                        var result =
                                JSON.createObjectNode()
                                        .put(
                                                "protocolVersion",
                                                mode.equals("incompatible") ? 2 : 1);
                        result.putArray("authMethods")
                                .addObject()
                                .put("id", mode.equals("api-only") ? "api-key" : "chat-gpt")
                                .put("name", "ChatGPT");
                        reply(id, result);
                    }
                    case "auth/status" -> {
                        var result =
                                JSON.createObjectNode()
                                        .put(
                                                "state",
                                                mode.startsWith("login")
                                                        ? "unauthenticated"
                                                        : "authenticated");
                        result.putArray("accounts")
                                .addObject()
                                .put("label", "ChatGPT Pro")
                                .put("active", true);
                        reply(id, result);
                    }
                    case "authenticate" -> {
                        if (!p.path("methodId").asText().equals("chat-gpt"))
                            throw new AssertionError("Only ChatGPT login");
                        mode = mode.equals("login-delayed-cancel") ? "delayed-cancel" : "normal";
                        reply(id, JSON.createObjectNode());
                    }
                    case "session/new" -> {
                        if (!Path.of(p.path("cwd").asText())
                                .toRealPath()
                                .equals(Path.of("").toRealPath())) throw new AssertionError("cwd");
                        var result = JSON.createObjectNode().put("sessionId", "s" + (++sessions));
                        result.putObject("modes")
                                .putArray("availableModes")
                                .addObject()
                                .put("id", "workspace-write");
                        reply(id, result);
                    }
                    case "session/set_mode" -> {
                        if (!p.path("modeId").asText().equals("workspace-write"))
                            throw new AssertionError("Agent must use workspace-write/on-request");
                        Files.writeString(
                                Path.of(p.path("sessionId").asText() + ".mode"),
                                p.path("modeId").asText());
                        reply(id, JSON.createObjectNode());
                    }
                    case "session/prompt" -> {
                        session = p.path("sessionId").asText();
                        String text = p.path("prompt").get(0).path("text").asText();
                        if (!Files.exists(Path.of(session + ".mode")))
                            throw new AssertionError("Mode must be selected before prompt");
                        if (text.equals("reject")) {
                            error(id, "fixture rejection");
                            break;
                        }
                        if (text.equals("crash")) {
                            System.exit(3);
                        }
                        if (text.equals("malformed")) {
                            System.out.println("not json");
                            System.out.flush();
                            break;
                        }
                        if (text.equals("permission")) {
                            pendingPrompt = id;
                            var request =
                                    JSON.createObjectNode()
                                            .put("jsonrpc", "2.0")
                                            .put("method", "session/request_permission")
                                            .put("id", "permit");
                            var params = request.putObject("params").put("sessionId", session);
                            params.putObject("toolCall")
                                    .put("title", "Run fixture action sk-ARTIFICIAL_SENTINEL")
                                    .put("rawInput", "Bearer ARTIFICIAL_SENTINEL");
                            params.putArray("options")
                                    .addObject()
                                    .put("optionId", "yes")
                                    .put("name", "Allow once")
                                    .put("kind", "allow_once");
                            send(request);
                            break;
                        }
                        if (text.equals("tools")) {
                            chunk(
                                    session,
                                    "agent_message_chunk",
                                    "# Inspection\n\nReading the **configuration**.");
                            tool(
                                    session,
                                    JSON.createObjectNode()
                                            .put("sessionUpdate", "tool_call")
                                            .put("toolCallId", "t1")
                                            .put("title", "Read config")
                                            .put("kind", "read")
                                            .put("status", "pending")
                                            .put("rawInput", "config.json"));
                            tool(
                                    session,
                                    JSON.createObjectNode()
                                            .put("sessionUpdate", "tool_call_update")
                                            .put("toolCallId", "t1")
                                            .put("status", "in_progress"));
                            var update =
                                    JSON.createObjectNode()
                                            .put("sessionUpdate", "tool_call_update")
                                            .put("toolCallId", "t1")
                                            .put("status", "completed");
                            update.putArray("content")
                                    .addObject()
                                    .put("type", "content")
                                    .putObject("content")
                                    .put("type", "text")
                                    .put("text", "configuration");
                            update.put("rawOutput", "result");
                            tool(session, update);
                            chunk(session, "agent_message_chunk", "The configuration is ready.");
                            reply(id, JSON.createObjectNode().put("stopReason", "end_turn"));
                            break;
                        }
                        chunk(session, "agent_message_chunk", "first ");
                        if (text.equals("hold")) {
                            pendingPrompt = id;
                            break;
                        }
                        chunk(session, "agent_thought_chunk", "PRIVATE_THOUGHT_MUST_NOT_ESCAPE");
                        chunk(session, "agent_message_chunk", "second");
                        reply(id, JSON.createObjectNode().put("stopReason", "end_turn"));
                    }
                    case "session/cancel" -> {
                        if (mode.equals("ignore-cancel")) break;
                        if (mode.equals("delayed-cancel")) {
                            Files.writeString(Path.of("cancel.requested"), "waiting");
                            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                            while (!Files.exists(Path.of("release.cancel"))
                                    && System.nanoTime() < end) Thread.sleep(20);
                            Files.deleteIfExists(Path.of("release.cancel"));
                            Files.deleteIfExists(Path.of("cancel.requested"));
                        }
                        if (pendingPrompt != null) {
                            reply(
                                    pendingPrompt,
                                    JSON.createObjectNode().put("stopReason", "cancelled"));
                            pendingPrompt = null;
                        }
                    }
                    case "" -> {
                        if (id.equals("permit")) {
                            Files.writeString(
                                    Path.of("permission.json"), message.path("result").toString());
                            if (pendingPrompt != null) {
                                chunk(session, "agent_message_chunk", "permission answered");
                                reply(
                                        pendingPrompt,
                                        JSON.createObjectNode().put("stopReason", "end_turn"));
                                pendingPrompt = null;
                            }
                        }
                    }
                    default -> error(id, "Unknown fixture method");
                }
            }
        }
    }

    static List<String> javaCommand(String mode) {
        return List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("studio.test.classpath", System.getProperty("java.class.path")),
                AcpFixture.class.getName(),
                mode);
    }

    private static void tool(String session, ObjectNode update) throws Exception {
        var frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
        frame.putObject("params").put("sessionId", session).set("update", update);
        send(frame);
    }

    private static void chunk(String session, String kind, String value) throws Exception {
        var frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
        frame.putObject("params")
                .put("sessionId", session)
                .putObject("update")
                .put("sessionUpdate", kind)
                .putObject("content")
                .put("type", "text")
                .put("text", value);
        send(frame);
    }

    private static void reply(String id, JsonNode result) throws Exception {
        send(JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).set("result", result));
    }

    private static void error(String id, String message) throws Exception {
        var frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
        frame.putObject("error").put("code", -32603).put("message", message);
        send(frame);
    }

    private static void send(JsonNode value) throws Exception {
        System.out.println(JSON.writeValueAsString(value));
        System.out.flush();
    }
}
