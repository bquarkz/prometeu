package p.studio.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.project.ProjectReference;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.project.ProjectLocalStudioSetupStore;

class ProjectCatalogLanguageFallbackTest {
    @ParameterizedTest
    @ValueSource(
            strings = {"", "\"language\":\"\",", "\"language\":\"   \",", "\"language\":\"pbs\","})
    void studioOpensProjectsWithTheCanonicalLanguage(String languageField, @TempDir Path root)
            throws IOException {
        var project = openProject(root, languageField);
        assertEquals(
                FrontendRegistryService.getDefaultProvider().specification().getLanguageId(),
                project.languageId());
    }

    @Test
    void unknownLanguageRemainsExplicitAndFailsProviderLookup(@TempDir Path root)
            throws IOException {
        var project = openProject(root, "\"language\":\"custom-unknown\",");
        assertEquals("custom-unknown", project.languageId());
        assertThrows(
                IllegalArgumentException.class,
                () -> FrontendRegistryService.require(project.languageId()));
    }

    private ProjectReference openProject(Path root, String languageField) throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"demo","version":"1.0.0",%s"stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """
                        .formatted(languageField));
        var mapper = new ObjectMapper();
        var catalog =
                new StudioApplicationConfiguration()
                        .projectCatalog(
                                mapper,
                                new ProjectLocalStudioSetupStore(mapper),
                                AgentIntegrationPreparation.unavailable());
        return catalog.openProject(root);
    }
}
