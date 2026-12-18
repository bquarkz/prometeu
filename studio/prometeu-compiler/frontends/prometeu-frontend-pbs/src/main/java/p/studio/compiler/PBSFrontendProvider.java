package p.studio.compiler;

import java.nio.file.Path;
import java.util.Optional;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.pbs.PbsArenaBehaviours;
import p.studio.compiler.pbs.PbsArenaRomAuthoring;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.PBSFrontendPhaseService;

public final class PBSFrontendProvider implements FrontendProvider {
    @Override
    public void publishProject(java.nio.file.Path project, java.nio.file.Path destination)
            throws java.io.IOException {
        p.studio.compiler.pbs.PbsProjectPackage.publish(project, destination);
    }

    @Override
    public void publishProject(
            java.nio.file.Path project,
            java.nio.file.Path destination,
            java.util.List<java.nio.file.Path> sourceRoots)
            throws java.io.IOException {
        p.studio.compiler.pbs.PbsProjectPackage.publish(project, destination, sourceRoots);
    }

    @Override
    public java.util.Optional<p.studio.compiler.services.FrontendAuthoringResources>
            authoringResources(
                    java.nio.file.Path project,
                    java.util.List<java.nio.file.Path> dependencies,
                    int stdlib) {
        return java.util.Optional.of(
                new p.studio.compiler.pbs.PbsAuthoringResources(project, dependencies, stdlib));
    }

    @Override
    public java.util.Optional<p.studio.compiler.services.FrontendAuthoringResources>
            authoringResources(
                    java.nio.file.Path project,
                    java.util.List<java.nio.file.Path> dependencies,
                    int stdlib,
                    java.util.Map<java.nio.file.Path, java.util.List<java.nio.file.Path>> roots) {
        return java.util.Optional.of(
                new p.studio.compiler.pbs.PbsAuthoringResources(
                        project, dependencies, stdlib, roots));
    }

    private final FrontendPhaseService compiler;
    private final PBSFrontendLanguageService languageService;
    private final PbsArenaBehaviours arenaBehaviours = new PbsArenaBehaviours();
    private final p.studio.compiler.services.FrontendReferenceProvider documentation =
            new p.studio.compiler.pbs.documentation.PbsDocumentation();

    public PBSFrontendProvider() {
        this(new PBSFrontendPhaseService(), new PBSFrontendLanguageService());
    }

    PBSFrontendProvider(final FrontendPhaseService compiler) {
        this(compiler, new PBSFrontendLanguageService());
    }

    PBSFrontendProvider(
            final FrontendPhaseService compiler, final PBSFrontendLanguageService languageService) {
        this.compiler = compiler;
        this.languageService = languageService;
    }

    @Override
    public java.util.List<p.assets.DataModel> dataModels(
            java.util.List<Path> projects, int stdlib, p.studio.AppMode target) {
        return p.studio.compiler.pbs.PbsDataModels.discover(projects, stdlib, target);
    }

    @Override
    public FrontendSpec specification() {
        return PBSDefinitions.PBS;
    }

    @Override
    public FrontendPhaseService compiler() {
        return compiler;
    }

    @Override
    public FESurfaceContext projectAuthoredRom(Path root, FESurfaceContext surface) {
        return new PbsArenaRomAuthoring(root, surface, arenaBehaviours).project();
    }

    @Override
    public Optional<FrontendLanguageService> languageService() {
        return Optional.of(languageService);
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendReferenceProvider> documentation() {
        return Optional.of(documentation);
    }
}
