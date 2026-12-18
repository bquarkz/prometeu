package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;

class CompilerProjectBundledSourcesTest {
    @TempDir Path root;

    @Test
    void listsInstalledPbsWithoutReadingOrCreatingTheProjectWorkspace() {
        final var reference = reference("pbs", 1, ProjectTarget.Game);
        final var service = new CompilerProjectBundledSources(reference);
        final var snapshot = service.scan(() -> false);
        assertEquals(
                new ProjectBundledSources.Selection("pbs", 1, ProjectTarget.Game),
                snapshot.selection());
        assertEquals(
                List.of(ProjectBundledSources.Family.SDK, ProjectBundledSources.Family.CORE),
                snapshot.roots().stream().map(ProjectBundledSources.Root::family).toList());
        assertTrue(
                snapshot.roots().stream()
                        .allMatch(item -> item.state() == ProjectBundledSources.State.AVAILABLE));

        final var sdk = snapshot.roots().getFirst();
        final var gfx =
                sdk.modules().stream()
                        .filter(module -> module.pathSegments().equals(List.of("gfx")))
                        .findFirst()
                        .orElseThrow();
        final var core = snapshot.roots().getLast();
        final var color =
                core.modules().stream()
                        .filter(module -> module.pathSegments().equals(List.of("color")))
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                List.of("main.pbs", "mod.barrel"),
                gfx.sources().stream().map(ProjectBundledSources.Source::name).toList());
        assertEquals(
                List.of(
                        ProjectBundledSources.Role.SOURCE,
                        ProjectBundledSources.Role.MODULE_SURFACE),
                color.sources().stream().map(ProjectBundledSources.Source::role).toList());
        assertNotEquals(gfx.sources().getFirst().id(), color.sources().getFirst().id());
        assertEquals(snapshot, service.scan(() -> false));
        assertFalse(Files.exists(reference.rootPath()));
    }

    @Test
    void keepsBothUnavailableFamiliesForUnknownSelectionAndHonorsCancellation() {
        for (final var reference :
                List.of(
                        reference("pbs", 9999, ProjectTarget.Game),
                        reference("missing-language", 1, ProjectTarget.Game))) {
            final var service = new CompilerProjectBundledSources(reference);
            final var roots = service.scan(() -> false).roots();
            assertEquals(2, roots.size());
            assertTrue(
                    roots.stream()
                            .allMatch(root ->
                                    root.state() == ProjectBundledSources.State.UNAVAILABLE
                                            && root.modules().isEmpty()
                                            && root.diagnostic().isPresent()));
            assertThrows(CancellationException.class, () -> service.scan(() -> true));
        }
    }

    @Test
    void usesOnlyTheSelectedFrontendAndReportsTheMissingFamily() {
        final var languageId = "installed-sources-fixture";
        final var spec =
                FrontendSpec.builder()
                        .languageId(languageId)
                        .bundledSources(
                                Optional.of((major, target, checkCancelled) -> {
                                    assertEquals(7, major);
                                    assertEquals(AppMode.Shell, target);
                                    checkCancelled.run();
                                    return List.of(
                                            new FrontendBundledSources.Module(
                                                    FrontendBundledSources.Family.CORE,
                                                    List.of("foundation"),
                                                    List.of(
                                                            new FrontendBundledSources.Source(
                                                                    "foundation.ext",
                                                                    FrontendBundledSources.Role
                                                                            .SOURCE))));
                                }))
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return spec;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError(
                                "Installed source catalogues do not require a compiler");
                    }
                });
        try {
            final var snapshot =
                    new CompilerProjectBundledSources(reference(languageId, 7, ProjectTarget.Shell))
                            .scan(() -> false);
            assertEquals(
                    ProjectBundledSources.State.UNAVAILABLE, snapshot.roots().getFirst().state());
            final var core = snapshot.roots().getLast();
            assertEquals(ProjectBundledSources.State.AVAILABLE, core.state());
            assertEquals(List.of("foundation"), core.modules().getFirst().pathSegments());
            assertEquals("foundation.ext", core.modules().getFirst().sources().getFirst().name());
        } finally {
            FrontendRegistryService.unregister(languageId);
        }
    }

    private ProjectReference reference(String languageId, int major, ProjectTarget target) {
        return new ProjectReference(
                "fixture", "1.0", languageId, major, target, root.resolve("not-materialized"));
    }
}
