package p.studio.core.project;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import p.studio.api.project.ScenePlayComposition;
import p.studio.api.project.ScenePlayCompositions;

/** Persists the ordered Play composition in the project. */
public final class ScenePlayCompositionFiles {
    @JsonIgnoreProperties("backgroundRgb")
    private interface LegacyCompositionFields {}

    private static final ObjectMapper JSON =
            new ObjectMapper().addMixIn(ScenePlayComposition.class, LegacyCompositionFields.class);
    private static final Path FILE = Path.of("scenes", ".play.json");

    private ScenePlayCompositionFiles() {}

    public static boolean configured(Path root) {
        return Files.isRegularFile(root.resolve(FILE));
    }

    public static ScenePlayComposition read(Path root) {
        try {
            return JSON.readValue(root.resolve(FILE).toFile(), ScenePlayComposition.class);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Resolves the arena composition used by Play for the current project. */
    public static Optional<ScenePlayComposition> forPlay(Path root, String languageId) {
        if (!"pbs".equals(languageId)) {
            return Optional.empty();
        }
        if (configured(root)) {
            return Optional.of(read(root));
        }
        final var catalog = ProjectSceneFiles.list(root);
        return catalog.isEmpty()
                ? Optional.empty()
                : Optional.of(ScenePlayCompositions.fromCatalog(catalog));
    }

    public static void save(Path root, ScenePlayComposition composition) {
        var path = root.resolve(FILE);
        try {
            Files.createDirectories(path.getParent());
            ProjectSceneFiles.publish(path, JSON.valueToTree(composition), true);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
