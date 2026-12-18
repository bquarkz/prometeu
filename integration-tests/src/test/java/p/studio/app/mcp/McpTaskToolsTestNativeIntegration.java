package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.junit.jupiter.api.*;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.api.shipper.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.*;

@org.junit.jupiter.api.Tag("integration")
class McpTaskToolsTestNativeIntegration extends McpTaskFixture {
    @Test
    void realHttpBuildUsesExistingCompilerAndPackerAndRecoversReceiptByClientId() throws Exception {
        var docs =
                p.studio.compiler.FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, p.studio.AppMode.Game);
        for (var reference : docs)
            if (reference.id().startsWith("pbs:example:game:1:")) {
                Path file = root.resolve(reference.id().substring("pbs:example:game:1:".length()));
                Files.createDirectories(file.getParent());
                Files.writeString(file, reference.text());
            }
        try (var packer = p.packer.Packer.bootstrap(mapper, ignored -> {})) {
            var shipper =
                    new p.studio.core.shipper.StudioShipperService(
                                    p.studio.app.compiler.InstalledCompilerGateway.create(null),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers),
                                    access)
                            .withPackExecution(
                                    p.studio.app.packer.InstalledNativePacker.create(
                                            packer.workspaceService(), mapper))
                            .withManifestExecution(
                                    p.studio.app.packer.InstalledNativePacker.manifest());
            compose(shipper);
            try (var server = new LocalMcpServer(mapper, tools);
                    var client = java.net.http.HttpClient.newHttpClient()) {
                server.start();
                var credential = server.credentials().prepare(root.toRealPath());
                credential.activate();
                httpAuthorization = "Bearer " + credential.secret();
                var initialize =
                        mapper.createObjectNode()
                                .put("jsonrpc", "2.0")
                                .put("id", 1)
                                .put("method", "initialize");
                var params = initialize.putObject("params").put("protocolVersion", "2025-06-18");
                params.putObject("capabilities");
                params.putObject("clientInfo").put("name", "task-test").put("version", "1");
                String connection =
                        post(client, server, null, initialize)
                                .headers()
                                .firstValue("Mcp-Session-Id")
                                .orElseThrow();
                post(
                        client,
                        server,
                        connection,
                        mapper.createObjectNode()
                                .put("jsonrpc", "2.0")
                                .put("method", "notifications/initialized"));
                error(
                        "NOT_GRANTED",
                        httpCall(client, server, connection, "studio_control_acquire", rootOnly()));
                session.grant(false).toCompletableFuture().join();
                task =
                        value(
                                        httpCall(
                                                client,
                                                server,
                                                connection,
                                                "studio_control_acquire",
                                                rootOnly()))
                                .path("taskId")
                                .asText();
                assertThrows(
                        ControlDeniedException.class,
                        () -> shipper.prepare(catalog.openProject(root), ignored -> {}));
                // Discard the initial response, as a client with a lost receipt would do.
                httpCall(
                        client,
                        server,
                        connection,
                        "studio_build_start",
                        args().put("clientRequestId", "http-build"));
                var result = completed("http-build");
                assertEquals(
                        "SUCCESS",
                        result.path("result").path("status").asText(),
                        result.toString());
                assertTrue(
                        Files.isRegularFile(
                                Path.of(result.path("result").path("manifestPath").asText())));
                var recovered =
                        value(
                                httpCall(
                                        client,
                                        server,
                                        connection,
                                        "studio_operation_get",
                                        args().put("clientRequestId", "http-build")));
                assertEquals(result.path("operationId"), recovered.path("operationId"));
                assertEquals(
                        result.path("operationId"),
                        value(
                                        httpCall(
                                                client,
                                                server,
                                                connection,
                                                "studio_build_start",
                                                args().put("clientRequestId", "http-build")))
                                .path("operationId"));
                value(httpCall(client, server, connection, "studio_control_release", args()));
                error(
                        "INVALID_TASK",
                        httpCall(
                                client,
                                server,
                                connection,
                                "studio_operation_get",
                                args().put("clientRequestId", "http-build")));
                assertTrue(session.snapshot().manualAllowed());
            }
        }
    }

    @Test
    void controlledInvalidCommonIrRetAndJoinSurviveTheRealBuildGatewayAndAuthenticatedMcp()
            throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"controlled\",\"version\":\"1\",\"language\":\"controlled-ir\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/probe.synth"), "x");
        var reports = mapper.createArrayNode();
        try (var packer = p.packer.Packer.bootstrap(mapper, ignored -> {})) {
            compose(
                    new p.studio.core.shipper.StudioShipperService(
                                    p.studio.app.compiler.InstalledCompilerGateway.create(null),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers),
                                    access)
                            .withPackExecution(
                                    p.studio.app.packer.InstalledNativePacker.create(
                                            packer.workspaceService(), mapper))
                            .withManifestExecution(
                                    p.studio.app.packer.InstalledNativePacker.manifest()));
            try (var server = new LocalMcpServer(mapper, tools);
                    var client = java.net.http.HttpClient.newHttpClient()) {
                server.start();
                var credential = server.credentials().prepare(root);
                credential.activate();
                httpAuthorization = "Bearer " + credential.secret();
                String connection = connect(client, server);
                session.grant(false).toCompletableFuture().join();
                task =
                        value(
                                        httpCall(
                                                client,
                                                server,
                                                connection,
                                                "studio_control_acquire",
                                                rootOnly()))
                                .path("taskId")
                                .asText();
                for (var variant : List.of("ret", "join", "ret-no-origin")) {
                    boolean ret = !variant.equals("join"), noOrigin = variant.endsWith("no-origin");
                    var frontend =
                            new p.studio.app.compiler.fixture.ControlledIrFrontend(ret, noOrigin);
                    p.studio.compiler.FrontendRegistryService.register(frontend);
                    try {
                        String request = variant + "-fixture";
                        value(
                                httpCall(
                                        client,
                                        server,
                                        connection,
                                        "studio_build_start",
                                        args().put("clientRequestId", request)));
                        var result = httpCompleted(client, server, connection, request);
                        var build = result.path("result");
                        assertEquals("FAILED", build.path("status").asText(), build.toString());
                        assertEquals(
                                "failed", build.path("summary").path("validationStatus").asText());
                        var issue = build.path("issues").get(0);
                        assertEquals(
                                ret
                                        ? "compiler.verify.ret-stack-height"
                                        : "compiler.verify.join-stack-height",
                                issue.path("checkId").asText(),
                                issue.toString());
                        assertEquals(
                                "available",
                                issue.path("explanation").path("availability").asText());
                        assertEquals(
                                "irvm-function",
                                issue.path("origin").path("verification").path("pcSpace").asText());
                        assertEquals(
                                "byte",
                                issue.path("origin").path("verification").path("pcUnit").asText());
                        assertEquals(
                                "lowering-output",
                                issue.path("origin")
                                        .path("verification")
                                        .path("validationPoint")
                                        .asText());
                        if (noOrigin) {
                            assertTrue(issue.path("origin").path("uri").isNull());
                            assertTrue(issue.path("origin").path("range").isNull());
                            assertEquals(
                                    "no-source-span",
                                    issue.path("origin")
                                            .path("attribution")
                                            .path("absenceReason")
                                            .asText());
                            assertFalse(issue.path("related").isEmpty());
                        } else
                            assertEquals(
                                    root.resolve("src/probe.synth").toUri().toString(),
                                    issue.path("origin").path("uri").asText());
                        assertTrue(
                                issue.path("facts").has(ret ? "expectedHeight" : "existingHeight"));
                        assertTrue(
                                issue.path("facts").has(ret ? "actualHeight" : "incomingHeight"));
                        reports.add(result);
                    } finally {
                        p.studio.compiler.FrontendRegistryService.unregister(
                                frontend.specification().getLanguageId());
                    }
                }
                value(httpCall(client, server, connection, "studio_control_release", args()));
            }
        }
        var report = Path.of("build/diagnostic-qualification/controlled-backend.json");
        Files.createDirectories(report.getParent());
        mapper.writerWithDefaultPrettyPrinter().writeValue(report.toFile(), reports);
    }
}
