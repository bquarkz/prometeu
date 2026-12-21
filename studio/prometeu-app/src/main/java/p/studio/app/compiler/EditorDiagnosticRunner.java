package p.studio.app.compiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.*;
import p.studio.compiler.workspaces.AssetSurfaceContextLoader;
import p.studio.core.project.ScenePlayCompositionFiles;
import p.studio.language.api.DiagnosticSnapshot;
import p.studio.language.spi.FrontendDiagnosticRunner;

public final class EditorDiagnosticRunner implements FrontendDiagnosticRunner {
    private final java.util.Map<Object, EditorSurfaceCacheEntry> cache = new java.util.HashMap<>();
    private final FrontendProvider frontend;

    public EditorDiagnosticRunner(FrontendProvider frontend) {
        this.frontend = frontend;
    }

    @Override
    public FrontendDiagnosticResult analyze(
            FrontendDiagnosticProvider provider,
            FrontendDiagnosticSnapshot input,
            DiagnosticSnapshot snapshot,
            BooleanSupplier cancelled) {
        var inputs = snapshot.projectInputs().orElse(null);
        if (inputs == null || !snapshot.contextComplete() || cancelled.getAsBoolean())
            return provider.analyze(input, cancelled);
        EditorSurfaceCacheEntry entry;
        FESurfaceContext cached = null;
        synchronized (cache) {
            var session = inputs.sessionIdentity();
            entry = cache.get(session);
            if (entry == null) {
                entry = new EditorSurfaceCacheEntry();
                cache.put(session, entry);
                inputs.onClose(() -> {
                    synchronized (cache) {
                        cache.remove(session);
                    }
                });
            }
            entry.desiredIdentity = inputs.identity();
            entry.desiredSources = snapshot.sources();
            if (entry.surface != null
                    && inputs.identity().equals(entry.identity)
                    && (entry.sources == null || entry.sources.equals(snapshot.sources())))
                cached = entry.surface;
        }
        if (cached != null) return provider.analyze(withSurface(input, cached), cancelled);
        var files = inputs.files();
        boolean registry = files.contains(Path.of("assets/.prometeu/index.json"));
        boolean scenes =
                files.stream()
                        .anyMatch(p ->
                                p.getNameCount() == 2
                                        && p.startsWith("scenes")
                                        && p.toString().endsWith(".json"));
        if (inputs.symbolicLinks().stream()
                .anyMatch(p ->
                        Path.of("assets/.prometeu/index.json").startsWith(p)
                                || p.startsWith("scenes")))
            return provider.analyze(input, cancelled);
        if (!registry && !scenes)
            return provider.analyze(withSurface(input, FESurfaceContext.empty()), cancelled);
        Path root = null;
        try {
            FESurfaceContext surface;
            try {
                root = Files.createTempDirectory("prometeu-editor-surface-");
                for (var file : EditorSurfaceFiles.select(inputs)) {
                    if (cancelled.getAsBoolean()) return provider.analyze(input, cancelled);
                    if (file.isAbsolute() || file.normalize().startsWith(".."))
                        return provider.analyze(input, cancelled);
                    var dest = root.resolve(file);
                    Files.createDirectories(dest.getParent());
                    Files.write(dest, inputs.read(file));
                }
                var composition =
                        ScenePlayCompositionFiles.forPlay(root, snapshot.document().languageId())
                                .orElse(null);
                surface =
                        new AssetSurfaceContextLoader()
                                .loadForSourceDiagnostics(
                                        root, frontend, composition, input.sources());
            } catch (IOException | RuntimeException failure) {
                return provider.analyze(input, cancelled);
            }
            synchronized (cache) {
                if (cache.get(inputs.sessionIdentity()) == entry
                        && inputs.identity().equals(entry.desiredIdentity)
                        && snapshot.sources().equals(entry.desiredSources)) {
                    entry.identity = inputs.identity();
                    entry.sources =
                            scenes
                                            || surface.assets().stream()
                                                    .anyMatch(asset -> !asset.authoring().isEmpty())
                                    ? snapshot.sources()
                                    : null;
                    entry.surface = surface;
                }
            }
            return provider.analyze(withSurface(input, surface), cancelled);
        } finally {
            if (root != null)
                try (var paths = Files.walk(root)) {
                    paths.sorted(Comparator.reverseOrder())
                            .forEach(path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (IOException failure) {
                                    System.getLogger(EditorDiagnosticRunner.class.getName())
                                            .log(
                                                    System.Logger.Level.WARNING,
                                                    "Failed to remove editor surface file " + path,
                                                    failure);
                                }
                            });
                } catch (IOException failure) {
                    System.getLogger(EditorDiagnosticRunner.class.getName())
                            .log(
                                    System.Logger.Level.WARNING,
                                    "Failed to remove editor surface directory",
                                    failure);
                }
        }
    }

    private static FrontendDiagnosticSnapshot withSurface(
            FrontendDiagnosticSnapshot input, FESurfaceContext surface) {
        return new FrontendDiagnosticSnapshot(
                input.document(),
                input.sources(),
                input.contextIdentity(),
                input.contextComplete(),
                Optional.of(surface));
    }
}
