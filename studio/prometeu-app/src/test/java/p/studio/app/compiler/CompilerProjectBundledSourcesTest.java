package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader.InstalledSource;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.project.ProjectTarget;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;

class CompilerProjectBundledSourcesTest {
    @TempDir Path root;

    @Test
    void runtimeGatewayResolvesActualInstalledCoreAndSdkMembersByOpaqueIdentity() {
        var project = reference("pbs", 1, ProjectTarget.Game);
        var service = new CompilerProjectBundledSources(project);
        var gateway = new StudioRuntimeGateway(new ObjectMapper());
        var snapshot = service.scan(() -> false);
        for (var family : ProjectBundledSources.Family.values()) {
            var coordinates = family == ProjectBundledSources.Family.CORE ? "color" : "gfx";
            var familyName = family.name().toLowerCase(Locale.ROOT);
            var module =
                    snapshot.roots().stream()
                            .filter(item -> item.family() == family)
                            .findFirst()
                            .orElseThrow()
                            .modules()
                            .stream()
                            .filter(item -> item.pathSegments().equals(List.of(coordinates)))
                            .findFirst()
                            .orElseThrow();
            var sourceId =
                    module.sources().stream()
                            .filter(item -> item.name().equals("main.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .id();
            assertEquals(
                    sourceId,
                    service.debugSourceId(Path.of("@stdlib", familyName, coordinates, "main.pbs"))
                            .orElseThrow());
            var ref = new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, sourceId);
            var identity = gateway.resolveInstalledSource(project, ref, () -> false).orElseThrow();
            assertEquals(
                    Path.of("/virtual/stdlib", familyName, coordinates, "main.pbs"),
                    identity.path());
            try (var reader = new CompilerProjectSourceReader(project)) {
                var viewer =
                        assertInstanceOf(
                                Snapshot.class,
                                reader.read(new InstalledSource(sourceId), () -> false));
                assertEquals(viewer.format().sha256(), identity.revision());
            }
            assertTrue(
                    gateway.resolveInstalledSource(
                                    reference("pbs", 2, ProjectTarget.Game), ref, () -> false)
                            .isEmpty());
        }
    }

    @Test
    void installedDocumentationHasOpaqueIdentityAndVersionedVfsContent() throws Exception {
        var languageId = "resource-catalogue-fixture";
        var text = new AtomicReference<>("first");
        var spec =
                FrontendSpec.builder()
                        .languageId(languageId)
                        .bundledSources(
                                Optional.of((major, target, check) ->
                                        List.of(
                                                new FrontendBundledSources.Module(
                                                        FrontendBundledSources.Family.CORE,
                                                        List.of("color"),
                                                        List.of(
                                                                new FrontendBundledSources.Source(
                                                                        "main.pbs",
                                                                        FrontendBundledSources.Role
                                                                                .SOURCE)),
                                                        List.of(
                                                                new FrontendBundledSources.Source(
                                                                        "i18n/pt.properties",
                                                                        FrontendBundledSources.Role
                                                                                .SOURCE,
                                                                        Optional.of(() ->
                                                                                new ByteArrayInputStream(
                                                                                        text.get()
                                                                                                .getBytes(
                                                                                                        StandardCharsets
                                                                                                                .UTF_8)))))))))
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    public FrontendSpec specification() {
                        return spec;
                    }

                    public FrontendPhaseService compiler() {
                        throw new AssertionError();
                    }
                });
        try {
            var project = reference(languageId, 1, ProjectTarget.Game);
            var module =
                    new CompilerProjectBundledSources(project)
                            .scan(() -> false)
                            .roots()
                            .getLast()
                            .modules()
                            .getFirst();
            assertEquals(1, module.resources().size());
            var id = module.resources().getFirst().id();
            try (var vfs = new CompilerInstalledSourceVfs(project)) {
                vfs.register(id);
                vfs.refresh();
                var before = vfs.read(id).orElseThrow();
                assertEquals("first", new String(before.bytes(), StandardCharsets.UTF_8));
                text.set("second");
                vfs.refresh();
                var after = vfs.read(id).orElseThrow();
                assertEquals("second", new String(after.bytes(), StandardCharsets.UTF_8));
                assertNotEquals(before.entry().revision(), after.entry().revision());
            }
        } finally {
            FrontendRegistryService.unregister(languageId);
        }
    }

    @Test
    void batchResolvesMembersWithOneCatalogueLoadAndObservesReplacement() throws Exception {
        var languageId = "batch-catalogue-fixture";
        var loads = new AtomicInteger();
        var version = new AtomicReference<>("first");
        var spec =
                FrontendSpec.builder()
                        .languageId(languageId)
                        .bundledSources(
                                Optional.of((major, target, check) -> {
                                    loads.incrementAndGet();
                                    var value = version.get();
                                    var source =
                                            new FrontendBundledSources.Source(
                                                    "main.pbs",
                                                    FrontendBundledSources.Role.SOURCE,
                                                    Optional.of(() ->
                                                            new ByteArrayInputStream(
                                                                    value.getBytes(
                                                                            StandardCharsets
                                                                                    .UTF_8))));
                                    var barrel =
                                            new FrontendBundledSources.Source(
                                                    "mod.barrel",
                                                    FrontendBundledSources.Role.MODULE_SURFACE);
                                    return List.of(
                                            new FrontendBundledSources.Module(
                                                    FrontendBundledSources.Family.CORE,
                                                    List.of("color"),
                                                    List.of(source, barrel)));
                                }))
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    public FrontendSpec specification() {
                        return spec;
                    }

                    public FrontendPhaseService compiler() {
                        throw new AssertionError();
                    }
                });
        try {
            var service =
                    new CompilerProjectBundledSources(reference(languageId, 1, ProjectTarget.Game));
            var ids =
                    service
                            .scan(() -> false)
                            .roots()
                            .getLast()
                            .modules()
                            .getFirst()
                            .sources()
                            .stream()
                            .map(ProjectBundledSources.Source::id)
                            .collect(Collectors.toSet());
            loads.set(0);
            var first = service.findSources(ids, () -> {});
            assertEquals(1, loads.get());
            assertEquals(2, first.size());
            version.set("second");
            var second = service.findSources(ids, () -> {});
            assertEquals(2, loads.get());
            var member =
                    second.values().stream()
                            .filter(m -> m.opener().isPresent())
                            .findFirst()
                            .orElseThrow();
            try (var stream = member.opener().orElseThrow().open()) {
                assertEquals("second", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        } finally {
            FrontendRegistryService.unregister(languageId);
        }
    }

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
