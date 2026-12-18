package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationFailure;

class HeadlessHandshakeTest {
    @TempDir Path root;
    private final List<HeadlessProcessSession> sessions = new ArrayList<>();

    private HeadlessProcessSession start(String mode) throws Exception {
        var process =
                new ProcessBuilder(
                                HeadlessFixture.java(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                HeadlessFixture.class.getName(),
                                mode)
                        .directory(root.toFile())
                        .start();
        var session =
                new HeadlessProcessSession(
                        process, new ObjectMapper(), HeadlessFixture.limits(mode), "build");
        sessions.add(session);
        return session;
    }

    @AfterEach
    void cleanup() {
        sessions.forEach(session -> session.abort("test cleanup"));
    }

    @Test
    void structuredTestCapabilityRefusalHappensBeforeInitializeOrBoot() throws Exception {
        var session = start("legacy-log-read");
        var failure =
                assertThrows(
                        AutomationException.class,
                        () ->
                                session.initializeAndBoot(
                                        root,
                                        root,
                                        false,
                                        Map.of(),
                                        root.resolve("unused.pmc"),
                                        true));
        assertEquals(AutomationFailure.Code.RUNTIME_INCOMPATIBLE, failure.failure().code());
        assertFalse(
                Files.exists(root.resolve("requests.jsonl")),
                "Capability refusal must not execute the guest");
    }

    @Test
    void negotiatesOnlyTheProtocolsAndCapabilitiesUsedByEachSession() throws Exception {
        record Case(String fixture, boolean memcard, boolean logs, int minor) {}
        var cases =
                List.of(
                        new Case("normal", false, false, 0),
                        new Case("memcard", true, false, 0),
                        new Case("structured", false, true, 0),
                        new Case("memcard-structured", true, true, 0));
        var mapper = new ObjectMapper();
        var requests = root.resolve("requests.jsonl");
        for (var configuration : cases) {
            Files.deleteIfExists(requests);
            var session = start(configuration.fixture());
            var options =
                    configuration.memcard()
                            ? Map.<String, Object>of("memcardChoice", "memory_fresh")
                            : Map.<String, Object>of();
            session.initializeAndBoot(
                    root,
                    root,
                    configuration.memcard(),
                    options,
                    root.resolve("unused.pmc"),
                    configuration.logs());
            var params = mapper.readTree(Files.readAllLines(requests).getFirst()).path("params");
            assertEquals(
                    configuration.minor(),
                    params.path("protocolVersion").path("minor").intValue(),
                    configuration.fixture());
            var actual = new HashSet<String>();
            params.path("requiredCapabilities").forEach(item -> actual.add(item.textValue()));
            var expected =
                    new HashSet<>(
                            Set.of(
                                    "boot",
                                    "reset",
                                    "set_input",
                                    "clear_input",
                                    "advance",
                                    "capture",
                                    "get_state",
                                    "get_fault",
                                    "cancel",
                                    "shutdown"));
            if (configuration.memcard()) expected.add("memcard");
            if (configuration.logs()) expected.addAll(Set.of("log_read", "structured_logs_v1"));
            assertEquals(expected, actual, configuration.fixture());
            session.shutdown(configuration.memcard())
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
        }
    }
}
