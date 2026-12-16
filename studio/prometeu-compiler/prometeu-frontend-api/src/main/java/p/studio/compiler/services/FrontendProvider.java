package p.studio.compiler.services;

import p.studio.compiler.models.FrontendSpec;

import java.util.Optional;

public interface FrontendProvider {
    FrontendSpec specification();

    FrontendPhaseService compiler();

    default p.studio.compiler.messages.FESurfaceContext projectAuthoredRom(java.nio.file.Path projectRoot,
            p.studio.compiler.messages.FESurfaceContext surface) {
        throw new IllegalArgumentException("Frontend " + specification().getLanguageId() + " does not provide a ROM authoring adapter");
    }

    default java.util.List<p.assets.DataModel> dataModels(java.util.List<java.nio.file.Path> projects, int stdlib, p.studio.AppMode target) {
        return java.util.List.of();
    }

    default Optional<FrontendLanguageService> languageService() {
        return Optional.empty();
    }

    default Optional<FrontendReferenceProvider> documentation() {
        return Optional.empty();
    }

    /** Publish a versioned project directory for consumption by the dependency resolver. */
    default void publishProject(java.nio.file.Path project, java.nio.file.Path destination) throws java.io.IOException {
        throw new UnsupportedOperationException("Frontend " + specification().getLanguageId() + " does not publish projects");
    }

    default void publishProject(java.nio.file.Path project, java.nio.file.Path destination,
                                java.util.List<java.nio.file.Path> sourceRoots) throws java.io.IOException {
        throw new UnsupportedOperationException("Frontend " + specification().getLanguageId() + " does not publish explicit source roots");
    }

    default Optional<FrontendAuthoringResources> authoringResources(java.nio.file.Path project,
            java.util.List<java.nio.file.Path> dependencies, int stdlib) {
        return Optional.empty();
    }

    default Optional<FrontendAuthoringResources> authoringResources(java.nio.file.Path project,
            java.util.List<java.nio.file.Path> dependencies, int stdlib,
            java.util.Map<java.nio.file.Path, java.util.List<java.nio.file.Path>> sourceRoots) {
        return authoringResources(project, dependencies, stdlib);
    }
}
