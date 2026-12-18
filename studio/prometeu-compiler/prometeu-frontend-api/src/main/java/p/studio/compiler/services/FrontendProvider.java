package p.studio.compiler.services;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import p.assets.DataModel;
import p.studio.AppMode;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSpec;

public interface FrontendProvider {
    FrontendSpec specification();

    FrontendPhaseService compiler();

    default FESurfaceContext projectAuthoredRom(Path projectRoot, FESurfaceContext surface) {
        throw new IllegalArgumentException(
                "Frontend "
                        + specification().getLanguageId()
                        + " does not provide a ROM authoring adapter");
    }

    default List<DataModel> dataModels(List<Path> projects, int stdlib, AppMode target) {
        return List.of();
    }

    default Optional<FrontendLanguageService> languageService() {
        return Optional.empty();
    }

    default Optional<FrontendReferenceProvider> documentation() {
        return Optional.empty();
    }

    /** Publish a versioned project directory for consumption by the dependency resolver. */
    default void publishProject(Path project, Path destination) throws IOException {
        throw new UnsupportedOperationException(
                "Frontend " + specification().getLanguageId() + " does not publish projects");
    }

    default void publishProject(Path project, Path destination, List<Path> sourceRoots)
            throws IOException {
        throw new UnsupportedOperationException(
                "Frontend "
                        + specification().getLanguageId()
                        + " does not publish explicit source roots");
    }

    default Optional<FrontendAuthoringResources> authoringResources(
            Path project, List<Path> dependencies, int stdlib) {
        return Optional.empty();
    }

    default Optional<FrontendAuthoringResources> authoringResources(
            Path project, List<Path> dependencies, int stdlib, Map<Path, List<Path>> sourceRoots) {
        return authoringResources(project, dependencies, stdlib);
    }
}
