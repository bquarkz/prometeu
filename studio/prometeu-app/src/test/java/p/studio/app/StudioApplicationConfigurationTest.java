package p.studio.app;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.packer.PackerWorkspaceService;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.McpToolRegistry;
import p.studio.app.runtime.HeadlessProcessGateway;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.session.LspLifecyclePort;
import p.studio.language.api.LanguageCatalog;

@Tag("integration")
class StudioApplicationConfigurationTest {
    @Test
    void bootsAndClosesWithoutAWebApplicationContext() {
        final ConfigurableApplicationContext context =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(true)
                        .run();
        final ExecutorService executor = context.getBean(ExecutorService.class);
        final var mcp = context.getBean(LocalMcpServer.class);
        try (context) {
            Assertions.assertEquals(1, context.getBeansOfType(LspLifecyclePort.class).size());
            assertNotNull(context.getBean(ProjectSessionFactory.class));
            assertNotNull(context.getBean(StudioUiFactory.class));
            var editorLanguages = context.getBean(LanguageCatalog.class);
            assertTrue(editorLanguages.find("pbs").isPresent());
            assertTrue(editorLanguages.find("unregistered-language").isEmpty());
            assertNotNull(context.getBean(PackerWorkspaceService.class));
            assertNotNull(context.getBean(OperationExecutor.class));
            assertFalse(context.getClass().getName().contains("WebServer"));
            assertFalse(executor.isShutdown());
            assertTrue(mcp.isRunning());
            var tools = context.getBean(McpToolRegistry.class).descriptors();
            Assertions.assertEquals(48, tools.size());
            assertTrue(context.getBean(HeadlessGateway.class) instanceof HeadlessProcessGateway);
            Assertions.assertEquals("studio_project_context", tools.get(0).path("name").asText());
            Assertions.assertEquals("studio_reference_read", tools.get(1).path("name").asText());
            assertTrue(tools.toString().contains("studio_language_query"));
            assertTrue(tools.toString().contains("studio_build_start"));
            assertTrue(tools.toString().contains("studio_headless_boot"));
        }
        assertTrue(executor.isShutdown());
        assertFalse(mcp.isRunning());
    }
}
