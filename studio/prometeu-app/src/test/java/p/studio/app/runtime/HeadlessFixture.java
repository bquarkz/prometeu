package p.studio.app.runtime;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Deliberately adversarial child process. Never packaged into production. */
public final class HeadlessFixture {
    static final ObjectMapper MAPPER = new ObjectMapper();

    // A cold child JVM must load Jackson before sending hello; allow CI startup
    // headroom independently of production limits and deliberate timeout cases.
    static HeadlessLimits limits(String mode) {
        boolean hungCall = mode.equals("hang-call") || mode.equals("hang-cancel");
        boolean hungShutdown = hungCall || mode.equals("descendant");
        return new HeadlessLimits(
                600,
                4096,
                4096,
                mode.equals("no-hello") ? 500 : 30000,
                hungCall ? 500 : 5000,
                hungShutdown ? 150 : 2000);
    }

    static String mode;

    static void emit(JsonNode value) throws Exception {
        byte[] bytes = (value.toString() + "\r\n").getBytes(StandardCharsets.UTF_8);
        for (int at = 0; at < bytes.length; at += 7) {
            System.out.write(bytes, at, Math.min(7, bytes.length - at));
            System.out.flush();
        }
    }

    static JsonNode state() {
        return MAPPER.createObjectNode()
                .put("pc", 0)
                .put("logicalFrameIndex", new BigInteger("18446744073709551615"))
                .put("tickIndex", new BigInteger("18446744073709551615"))
                .put("appId", "00000000-0000-4000-8000-000000000001")
                .put("status", "paused")
                .set("stackTop", MAPPER.createArrayNode());
    }

    static void response(String id, JsonNode result) throws Exception {
        emit(
                MAPPER.createObjectNode()
                        .put("type", "response")
                        .put("sessionId", mode.equals("wrong-session") ? "alien" : "fixture")
                        .put("requestId", id)
                        .set("result", result));
    }

    public static void main(String[] args) throws Exception {
        mode = args[0];
        if (mode.equals("child") || mode.equals("no-hello")) {
            Thread.sleep(60000);
            return;
        }
        if (mode.equals("malformed")) {
            System.out.println("not json");
            Thread.sleep(60000);
            return;
        }
        if (mode.equals("oversized")) {
            System.out.print("x".repeat(5000));
            System.out.flush();
            Thread.sleep(60000);
            return;
        }
        if (mode.equals("utf8")) {
            System.out.write(new byte[] {(byte) 0xff, 10});
            System.out.flush();
            Thread.sleep(60000);
            return;
        }
        var hello =
                MAPPER.createObjectNode()
                        .put("type", "hello")
                        .put("sessionId", "fixture")
                        .put("runtimeVersion", "fixture-only");
        hello.putObject("protocolVersion")
                .put("major", mode.equals("major") ? 1 : 2)
                .put("minor", 0);
        var caps = new HashSet<>(HeadlessWire.CAPABILITIES);
        if (mode.startsWith("memcard")) caps.add("memcard");
        if (mode.contains("structured")) caps.addAll(Set.of("log_read", "structured_logs_v1"));
        if (mode.equals("legacy-log-read")) caps.add("log_read");
        hello.set(
                "capabilities",
                MAPPER.valueToTree(mode.equals("capabilities") ? Set.of("boot") : caps));
        hello.set("limits", MAPPER.valueToTree(limits(mode)));
        if (mode.equals("limits")) ((ObjectNode) hello.path("limits")).put("maxFrames", 900);
        emit(hello);
        if (mode.equals("descendant")) {
            var child =
                    new ProcessBuilder(
                                    java(),
                                    "-cp",
                                    System.getProperty("java.class.path"),
                                    HeadlessFixture.class.getName(),
                                    "child")
                            .start();
            Files.writeString(Path.of("descendant.pid"), Long.toString(child.pid()));
        }
        System.err.println("fixture stderr is not JSONL");
        String active = null;
        long frames = 0;
        var reader = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = reader.readLine()) != null; ) {
            var request = MAPPER.readTree(line);
            String id = request.path("requestId").asText(),
                    command = request.path("command").asText();
            Files.writeString(
                    Path.of("requests.jsonl"),
                    line + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            switch (command) {
                case "initialize" -> {
                    var version = request.path("params").path("protocolVersion").deepCopy();
                    if (mode.equals("memcard-negotiation")) ((ObjectNode) version).put("major", 1);
                    response(
                            id,
                            MAPPER.createObjectNode()
                                    .setAll(
                                            Map.of(
                                                    "protocolVersion",
                                                    version,
                                                    "capabilities",
                                                    hello.path("capabilities"))));
                }
                case "boot", "reset" -> {
                    if (mode.startsWith("load-fault-")) {
                        var resource =
                                "/runtime/fault-"
                                        + mode.substring("load-fault-".length())
                                        + ".json";
                        var fault =
                                MAPPER.readTree(
                                        HeadlessFixture.class.getResourceAsStream(resource));
                        var error =
                                MAPPER.createObjectNode()
                                        .put("code", "boot_failed")
                                        .put("message", "Runtime rejected cartridge");
                        error.putObject("details").set("fault", fault);
                        emit(
                                MAPPER.createObjectNode()
                                        .put("type", "response")
                                        .put("sessionId", "fixture")
                                        .put("requestId", id)
                                        .set("error", error));
                    } else response(id, state());
                }
                case "get_state" -> {
                    if (mode.equals("watchdog-inspection-fails")) {
                        var error =
                                MAPPER.createObjectNode()
                                        .put("code", "busy")
                                        .put("message", "Inspection unavailable");
                        error.putObject("details");
                        emit(
                                MAPPER.createObjectNode()
                                        .put("type", "response")
                                        .put("sessionId", "fixture")
                                        .put("requestId", id)
                                        .set("error", error));
                    } else if (!mode.equals("hang-call")) response(id, state());
                }
                case "get_fault" -> response(id, MAPPER.nullNode());
                case "get_memcard_state",
                        "memcard_mount",
                        "memcard_unmount",
                        "memcard_reconcile",
                        "memcard_continue_in_memory" ->
                        response(id, memcardState());
                case "advance" -> {
                    active = id;
                    frames = request.path("params").path("frames").longValue();
                    if (mode.startsWith("watchdog")) {
                        var result =
                                MAPPER.createObjectNode()
                                        .put("requested", frames)
                                        .put("completed", 0)
                                        .put("stop", "host_error");
                        result.putObject("error")
                                .put("code", "host_tick_watchdog")
                                .put("message", "Controlled watchdog")
                                .putObject("details")
                                .put("hostTickLimit", 7);
                        response(id, result);
                        continue;
                    }
                    emit(
                            MAPPER.createObjectNode()
                                    .put("type", "progress")
                                    .put("sessionId", "fixture")
                                    .put("requestId", id)
                                    .put("requested", frames)
                                    .put(
                                            "completed",
                                            mode.equals("bad-progress") ? frames + 1 : 2));
                    if (mode.equals("crash")) System.exit(23);
                    if (mode.equals("hang-cancel")
                            || mode.equals("cooperative")
                            || mode.equals("descendant")) continue;
                    response(
                            id,
                            MAPPER.createObjectNode()
                                    .put("requested", frames)
                                    .put("completed", frames)
                                    .put(
                                            "stop",
                                            mode.equals("memcard-action")
                                                    ? "action_required"
                                                    : "completed"));
                }
                case "cancel" -> {
                    if (mode.equals("hang-cancel") || mode.equals("descendant")) continue;
                    response(
                            id,
                            MAPPER.createObjectNode()
                                    .put("requested", true)
                                    .put("targetRequestId", active));
                    response(
                            active,
                            MAPPER.createObjectNode()
                                    .put("requested", frames)
                                    .put("completed", 2)
                                    .put("stop", "canceled"));
                }
                case "capture" -> {
                    if (mode.startsWith("watchdog")) {
                        var error =
                                MAPPER.createObjectNode()
                                        .put("code", "no_frame_available")
                                        .put("message", "No completed frame");
                        error.putObject("details");
                        emit(
                                MAPPER.createObjectNode()
                                        .put("type", "response")
                                        .put("sessionId", "fixture")
                                        .put("requestId", id)
                                        .set("error", error));
                        continue;
                    }
                    var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                    image.setRGB(0, 0, 0xff123456);
                    var bytes = new ByteArrayOutputStream();
                    ImageIO.write(image, "png", bytes);
                    response(
                            id,
                            MAPPER.createObjectNode()
                                    .put("mimeType", "image/png")
                                    .put("encoding", "base64")
                                    .put("pixelFormat", "RGBA8888")
                                    .put("width", 1)
                                    .put("height", 1)
                                    .put("stridePixels", 3)
                                    .put(
                                            "logicalFrameIndex",
                                            new BigInteger("18446744073709551615"))
                                    .put("frameId", new BigInteger("9223372036854775808"))
                                    .put(
                                            "data",
                                            mode.equals("bad-png")
                                                    ? "broken"
                                                    : Base64.getEncoder()
                                                            .encodeToString(bytes.toByteArray())));
                }
                case "shutdown" -> {
                    if (mode.equals("descendant")) continue;
                    if (mode.startsWith("memcard")
                            && !request.path("params").path("discardUnsaved").asBoolean(false)) {
                        var error =
                                MAPPER.createObjectNode()
                                        .put("code", "memcard_error")
                                        .put("message", "Unsaved changes");
                        error.putObject("details")
                                .put("operation", "shutdown")
                                .put("reason", "unsaved_changes")
                                .set("state", memcardState());
                        emit(
                                MAPPER.createObjectNode()
                                        .put("type", "response")
                                        .put("sessionId", "fixture")
                                        .put("requestId", id)
                                        .set("error", error));
                        continue;
                    }
                    var closed = MAPPER.createObjectNode().put("closed", true);
                    if (mode.startsWith("memcard")) closed.set("memcard", memcardState());
                    response(id, closed);
                    return;
                }
                default -> response(id, MAPPER.createObjectNode());
            }
        }
    }

    static JsonNode memcardState() throws Exception {
        var state =
                MAPPER.readTree(
                        HeadlessFixture.class.getResourceAsStream("/runtime/memcard-state.json"));
        if (mode.equals("memcard-malformed")) ((ObjectNode) state.path("request")).put("id", -1);
        return state;
    }

    static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }
}
