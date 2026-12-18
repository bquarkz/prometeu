package p.studio.app.compiler;

import java.nio.file.Path;
import java.util.function.Consumer;
import p.studio.api.automation.BuildSelection;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.core.shipper.CompilerBuildGateway;

/** Production compiler configured with the installation selected for the test run. */
public final class InstalledCompilerGateway implements CompilerBuildGateway {
    private final CompilerBuildGatewayAdapter delegate;
    private final ProjectLocalStudioSetup setup;

    private InstalledCompilerGateway(p.animation.GlyphBankLayoutSource layouts) {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        if (install.isBlank())
            throw new IllegalStateException("studio.test.runtimeInstall is required");
        delegate = new CompilerBuildGatewayAdapter(layouts);
        setup = new ProjectLocalStudioSetup(install, null);
    }

    public static InstalledCompilerGateway create(p.animation.GlyphBankLayoutSource layouts) {
        return new InstalledCompilerGateway(layouts);
    }

    @Override
    public CompilerBuildOutput compile(ProjectReference project, Consumer<String> log) {
        return compile(
                project,
                BuildSelection.productionBuild(),
                project.rootPath().resolve("build"),
                log,
                false,
                setup);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project, BuildSelection selection, Path output, Consumer<String> log) {
        return compile(project, selection, output, log, false, setup);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path output,
            Consumer<String> log,
            boolean nativeScene) {
        return compile(project, selection, output, log, nativeScene, setup);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path output,
            Consumer<String> log,
            boolean nativeScene,
            ProjectLocalStudioSetup selectedSetup) {
        if (selectedSetup == null) selectedSetup = setup;
        else if (selectedSetup.prometeuRuntimePath() == null)
            selectedSetup =
                    new ProjectLocalStudioSetup(
                            setup.prometeuRuntimePath(),
                            selectedSetup.editorIndentation(),
                            selectedSetup.agentIntegration(),
                            selectedSetup.memcardPath());
        return delegate.compile(project, selection, output, log, nativeScene, selectedSetup);
    }
}
