package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectTarget;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendSourceTemplate;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;

class CompilerProjectSourceCreationTest {
    @Test
    void exposesOnlyTheSelectedFrontendsImmutableCreationCatalogue() {
        var language = "source-creation-fixture";
        var entries = new ArrayList<FrontendSourceTemplate>();
        entries.add(
                new FrontendSourceTemplate(
                        "component",
                        "Component",
                        "Novo componente",
                        "cmp",
                        false,
                        name -> "component \"" + name + "\"\n"));
        var frontend = FrontendSpec.builder().languageId(language).sourceTemplates(entries).build();
        entries.clear();
        assertThrows(
                UnsupportedOperationException.class, () -> frontend.getSourceTemplates().clear());
        register(frontend);
        try {
            var service =
                    CompilerProjectSourceCreation.forProject(reference(language)).orElseThrow();
            assertEquals(
                    List.of(
                            new ProjectSourceCreation.Kind(
                                    "component", "Component", "Novo componente", "cmp", false)),
                    service.kinds());
            assertEquals(
                    "component \"Ação inicial\"\n", service.render("component", "Ação inicial"));
            assertThrows(IllegalArgumentException.class, () -> service.render("source", "custom"));
            assertTrue(
                    CompilerProjectSourceCreation.forProject(
                                    reference("unregistered-creation-frontend"))
                            .isEmpty());
        } finally {
            FrontendRegistryService.unregister(language);
        }
    }

    @Test
    void leavesCreationUnavailableForARegisteredFrontendWithoutTemplates() {
        var language = "empty-creation-fixture";
        var frontend = FrontendSpec.builder().languageId(language).build();
        assertTrue(frontend.getSourceTemplates().isEmpty());
        register(frontend);
        try {
            assertTrue(CompilerProjectSourceCreation.forProject(reference(language)).isEmpty());
        } finally {
            FrontendRegistryService.unregister(language);
        }
    }

    @Test
    void rejectsAmbiguousTemplateIds() {
        var language = "duplicate-creation-fixture";
        var first = new FrontendSourceTemplate("source", "One", "one", "ext", false, name -> "one");
        var second =
                new FrontendSourceTemplate("source", "Two", "two", "ext", false, name -> "two");
        var frontend =
                FrontendSpec.builder()
                        .languageId(language)
                        .sourceTemplate(first)
                        .sourceTemplate(second)
                        .build();
        register(frontend);
        try {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> CompilerProjectSourceCreation.forProject(reference(language)));
        } finally {
            FrontendRegistryService.unregister(language);
        }
    }

    private static void register(FrontendSpec frontend) {
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return frontend;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError("Creation catalogues do not require a compiler");
                    }
                });
    }

    private static ProjectReference reference(String language) {
        return new ProjectReference(
                "fixture", "1.0", language, 1, ProjectTarget.Game, Path.of("."));
    }
}
