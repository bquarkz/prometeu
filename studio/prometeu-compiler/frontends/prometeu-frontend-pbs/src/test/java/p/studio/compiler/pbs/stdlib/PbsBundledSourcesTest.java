package p.studio.compiler.pbs.stdlib;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.PbsDefinitions;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.utilities.structures.ReadOnlyList;

class PbsBundledSourcesTest {
    @Test
    void publishesBundledDocumentationAsSeparateResources() throws IOException {
        var modules = new PbsBundledSources().modules(1, AppMode.Game, () -> {});
        var color =
                modules.stream()
                        .filter(m ->
                                m.family() == FrontendBundledSources.Family.CORE
                                        && m.pathSegments().equals(List.of("color")))
                        .findFirst()
                        .orElseThrow();
        var properties =
                color.resources().stream()
                        .filter(r -> r.name().equals("i18n/pt.properties"))
                        .findFirst()
                        .orElseThrow();
        try (var stream = properties.opener().orElseThrow().open()) {
            assertTrue(stream.readAllBytes().length > 0);
        }
        assertTrue(
                color.resources().stream()
                        .anyMatch(r -> r.name().equals("i18n/original/colors.md")));
        assertTrue(color.sources().stream().noneMatch(r -> r.name().startsWith("i18n/")));
    }

    @Test
    void installedDocumentationRejectsSymlinkReplacement(@TempDir Path temp) throws Exception {
        var root = temp.resolve("game/stdlib/1/core/color");
        Files.createDirectories(root.resolve("i18n"));
        Files.writeString(root.resolve("main.pbs"), "fn foo() {}");
        Files.writeString(root.resolve("mod.barrel"), "pub fn foo();");
        var document = root.resolve("i18n/doc.md");
        Files.writeString(document, "safe");
        var outside = temp.resolve("outside.md");
        Files.writeString(outside, "outside");
        try (var loader = new URLClassLoader(new URL[] {temp.toUri().toURL()}, null)) {
            var modules =
                    new PbsBundledSources(new ResourceStdlibEnvironmentResolver(loader))
                            .modules(1, AppMode.Game, () -> {});
            var item =
                    modules.getFirst().resources().stream()
                            .filter(r -> r.name().equals("i18n/doc.md"))
                            .findFirst()
                            .orElseThrow();
            try (var stream = item.opener().orElseThrow().open()) {
                assertEquals("safe", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
            Files.delete(document);
            Files.createSymbolicLink(document, outside);
            assertThrows(IOException.class, () -> item.opener().orElseThrow().open());
        }
    }

    @Test
    void publishesMetadataForTheSameInstalledPairsUsedByTheCompiler() throws IOException {
        final var resolver = new ResourceStdlibEnvironmentResolver();
        final var environment = resolver.resolve(1, AppMode.Game);
        final var catalogue = PbsDefinitions.PBS.getBundledSources().orElseThrow();
        final var modules = catalogue.modules(1, AppMode.Game, () -> {});
        assertEquals(
                Set.of(FrontendBundledSources.Family.SDK, FrontendBundledSources.Family.CORE),
                modules.stream()
                        .map(FrontendBundledSources.Module::family)
                        .collect(Collectors.toSet()));
        assertEquals(environment.modules().size(), modules.size());

        for (final var module : modules) {
            final var installed =
                    environment
                            .resolveModule(
                                    module.family() == FrontendBundledSources.Family.SDK
                                            ? "sdk"
                                            : "core",
                                    ReadOnlyList.wrap(module.pathSegments()))
                            .orElseThrow();
            assertEquals(installed.sourceFiles().size() + 1, module.sources().size());
            for (int i = 0; i < installed.sourceFiles().size(); i++) {
                final var installedSource = installed.sourceFiles().get(i);
                final var source = module.sources().get(i);
                assertEquals(installedSource.logicalPath(), source.name());
                assertEquals(FrontendBundledSources.Role.SOURCE, source.role());
                try (var stream = source.opener().orElseThrow().open()) {
                    assertArrayEquals(
                            installedSource.source().getBytes(StandardCharsets.UTF_8),
                            stream.readAllBytes());
                }
            }
            final var barrel = module.sources().getLast();
            assertEquals("mod.barrel", barrel.name());
            try (var stream = barrel.opener().orElseThrow().open()) {
                assertArrayEquals(
                        installed.barrelSource().getBytes(StandardCharsets.UTF_8),
                        stream.readAllBytes());
            }
        }
        assertTrue(
                modules.stream()
                        .anyMatch(module ->
                                module.family() == FrontendBundledSources.Family.CORE
                                        && module.pathSegments().equals(List.of("scene"))));
        assertTrue(
                modules.stream()
                        .anyMatch(module ->
                                module.family() == FrontendBundledSources.Family.CORE
                                        && module.pathSegments()
                                                .equals(List.of("scene", "arena"))));
        assertTrue(
                modules.stream()
                        .anyMatch(module ->
                                module.family() == FrontendBundledSources.Family.CORE
                                        && module.pathSegments().equals(List.of("scene", "ui"))));
        for (final var retired :
                List.of(
                        List.of("scene", "lifecycle"),
                        List.of("scene", "live"),
                        List.of("scene", "play"),
                        List.of("scene", "arena", "live"),
                        List.of("scene", "arena", "banks"))) {
            assertFalse(
                    modules.stream()
                            .anyMatch(module ->
                                    module.family() == FrontendBundledSources.Family.CORE
                                            && module.pathSegments().equals(retired)),
                    retired.toString());
        }
        assertFalse(
                modules.stream()
                        .anyMatch(module -> module.pathSegments().equals(List.of("behaviour"))));
        assertFalse(
                modules.stream()
                        .anyMatch(module ->
                                module.pathSegments().equals(List.of("scene", "bindings"))));
    }

    @Test
    void discoversDirectSiblingsInDirectoriesAndJars(@TempDir Path temp) throws Exception {
        final var root = temp.resolve("files/game/stdlib/1/core/scene");
        Files.createDirectories(root.resolve("child"));
        for (final var name :
                List.of(
                        "main.pbs",
                        "contracts.pbs",
                        "z.pbs",
                        "mod.barrel",
                        "child/main.pbs",
                        "child/mod.barrel")) {
            Files.writeString(root.resolve(name), name);
        }
        final var jarPath = temp.resolve("sources.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jar.putNextEntry(new JarEntry("game/stdlib/1/"));
            jar.closeEntry();
            for (final var name :
                    List.of(
                            "child/mod.barrel",
                            "z.pbs",
                            "main.pbs",
                            "contracts.pbs",
                            "child/main.pbs",
                            "mod.barrel")) {
                jar.putNextEntry(new JarEntry("game/stdlib/1/core/scene/" + name));
                jar.write(name.getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        for (final var url :
                List.of(temp.resolve("files").toUri().toURL(), jarPath.toUri().toURL())) {
            try (var loader = new URLClassLoader(new URL[] {url}, null)) {
                final var resolver = new ResourceStdlibEnvironmentResolver(loader);
                final var modules =
                        new PbsBundledSources(resolver).modules(1, AppMode.Game, () -> {});
                assertEquals(
                        List.of(List.of("scene"), List.of("scene", "child")),
                        modules.stream().map(FrontendBundledSources.Module::pathSegments).toList());
                final var scene = modules.getFirst();
                assertEquals(
                        List.of("main.pbs", "contracts.pbs", "z.pbs", "mod.barrel"),
                        scene.sources().stream().map(FrontendBundledSources.Source::name).toList());
                final var resolved =
                        resolver.resolve(1, AppMode.Game)
                                .resolveModule("core", ReadOnlyList.wrap(List.of("scene")))
                                .orElseThrow();
                assertEquals(
                        List.of("main.pbs", "contracts.pbs", "z.pbs"),
                        resolved.sourceFiles().stream()
                                .map(StdlibModuleSource.SourceFile::logicalPath)
                                .toList());
                for (final var source : scene.sources()) {
                    try (var stream = source.opener().orElseThrow().open()) {
                        assertEquals(
                                source.name(),
                                new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
        }
    }

    @Test
    void resolvesAndCataloguesModulesAcrossRootsWithoutMixingTheirFiles(@TempDir Path temp)
            throws Exception {
        final var root = temp.resolve("files/game/stdlib/1/core");
        Files.createDirectories(root.resolve("preferred"));
        Files.writeString(root.resolve("preferred/main.pbs"), "first main");
        Files.writeString(root.resolve("preferred/only-first.pbs"), "first sibling");
        Files.writeString(root.resolve("preferred/mod.barrel"), "first barrel");
        Files.createDirectories(root.resolve("fallback"));
        Files.writeString(root.resolve("fallback/main.pbs"), "incomplete main");

        final var jarPath = temp.resolve("sources.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jar.putNextEntry(new JarEntry("game/stdlib/1/"));
            jar.closeEntry();
            for (final var name :
                    List.of(
                            "preferred/main.pbs",
                            "preferred/only-second.pbs",
                            "preferred/mod.barrel",
                            "fallback/main.pbs",
                            "fallback/extra.pbs",
                            "fallback/mod.barrel")) {
                jar.putNextEntry(new JarEntry("game/stdlib/1/core/" + name));
                jar.write(("jar " + name).getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        try (var loader =
                new URLClassLoader(
                        new URL[] {temp.resolve("files").toUri().toURL(), jarPath.toUri().toURL()},
                        null)) {
            final var resolver = new ResourceStdlibEnvironmentResolver(loader);
            final var environment = resolver.resolve(1, AppMode.Game);
            final var modules = new PbsBundledSources(resolver).modules(1, AppMode.Game, () -> {});
            assertEquals(
                    List.of(List.of("fallback"), List.of("preferred")),
                    modules.stream().map(FrontendBundledSources.Module::pathSegments).toList());
            for (final var module : modules) {
                final var resolved =
                        environment
                                .resolveModule("core", ReadOnlyList.wrap(module.pathSegments()))
                                .orElseThrow();
                assertEquals(resolved.sourceFiles().size() + 1, module.sources().size());
                for (int i = 0; i < resolved.sourceFiles().size(); i++) {
                    try (var stream = module.sources().get(i).opener().orElseThrow().open()) {
                        assertEquals(
                                resolved.sourceFiles().get(i).source(),
                                new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
                try (var stream = module.sources().getLast().opener().orElseThrow().open()) {
                    assertEquals(
                            resolved.barrelSource(),
                            new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            final var preferred =
                    environment.resolveModule("core", ReadOnlyList.from("preferred")).orElseThrow();
            assertEquals(
                    List.of("main.pbs", "only-first.pbs"),
                    preferred.sourceFiles().stream()
                            .map(StdlibModuleSource.SourceFile::logicalPath)
                            .toList());
            assertEquals("first main", preferred.sourceFiles().getFirst().source());
            assertEquals("first barrel", preferred.barrelSource());
            final var fallback =
                    environment.resolveModule("core", ReadOnlyList.from("fallback")).orElseThrow();
            assertEquals(
                    List.of("main.pbs", "extra.pbs"),
                    fallback.sourceFiles().stream()
                            .map(StdlibModuleSource.SourceFile::logicalPath)
                            .toList());
            assertEquals("jar fallback/main.pbs", fallback.sourceFiles().getFirst().source());
            assertEquals("jar fallback/mod.barrel", fallback.barrelSource());
            assertEquals(2, environment.modules().size());
        }
    }

    @Test
    void strictDiscoveryReportsMissingSelectionAndPropagatesCancellation() {
        final var resolver = new ResourceStdlibEnvironmentResolver();
        assertThrows(
                IOException.class, () -> resolver.moduleLocations(9999, AppMode.Game, () -> {}));
        assertTrue(resolver.resolve(9999, AppMode.Game).modules().isEmpty());

        final var visits = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        resolver.moduleLocations(
                                1,
                                AppMode.Game,
                                () -> {
                                    if (visits.incrementAndGet() == 3) {
                                        throw new CancellationException();
                                    }
                                }));
    }
}
