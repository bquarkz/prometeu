package p.studio.app;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import javafx.stage.Stage;
import p.studio.api.ai.AcpSettings;
import p.studio.api.ai.AgentConnectionFactory;
import p.studio.api.execution.ExecutionControllerFactory;
import p.studio.api.preferences.AgentSettingsStore;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.api.shipper.Shipper;
import p.studio.core.appearance.FileAppearanceLibrary;
import p.studio.language.api.LanguageCatalog;
import p.studio.ui.javafx.window.StudioWindowCoordinator;
import p.studio.ui.javafx.window.WindowResources;

public final class StudioUiFactory {
    private LanguageCatalog editorLanguages;
    private final ProjectCatalog projectCatalog;
    private final KnownProjects knownProjects;
    private final ProjectLanguageCatalog languageCatalog;
    private final ProjectSessionFactory projectSessionFactory;
    private final Executor executor;
    private final Shipper shipper;
    private final WindowStateStore windowStateStore;
    private ExecutionControllerFactory interactiveExecutions;
    private BiConsumer<ProjectReference, ProjectLocalStudioSetup> setupSaver;
    private WindowResources interactiveResources;
    private RuntimeSettingsStore runtimeSettings;
    private String initialRuntime;
    private AgentSettingsStore agentSettings;
    private AcpSettings initialAgent;
    private AgentConnectionFactory agentConnections;

    public StudioUiFactory(
            ProjectCatalog projectCatalog,
            KnownProjects knownProjects,
            ProjectLanguageCatalog languageCatalog,
            ProjectSessionFactory projectSessionFactory,
            Executor executor,
            Shipper shipper,
            WindowStateStore windowStateStore) {
        this.projectCatalog = Objects.requireNonNull(projectCatalog);
        this.knownProjects = Objects.requireNonNull(knownProjects);
        this.languageCatalog = Objects.requireNonNull(languageCatalog);
        this.projectSessionFactory = Objects.requireNonNull(projectSessionFactory);
        this.executor = Objects.requireNonNull(executor);
        this.shipper = Objects.requireNonNull(shipper);
        this.windowStateStore = Objects.requireNonNull(windowStateStore);
    }

    public void setEditorLanguages(LanguageCatalog languages) {
        editorLanguages = Objects.requireNonNull(languages);
    }

    public void setAgentSettings(AgentSettingsStore settings) {
        agentSettings = Objects.requireNonNull(settings);
    }

    public void setAgentConnections(AgentConnectionFactory factory) {
        agentConnections = Objects.requireNonNull(factory);
    }

    public void setRuntimeSettings(RuntimeSettingsStore settings) {
        runtimeSettings = Objects.requireNonNull(settings);
    }

    public void enableInteractive(
            ExecutionControllerFactory factory,
            BiConsumer<ProjectReference, ProjectLocalStudioSetup> saver) {
        interactiveExecutions = Objects.requireNonNull(factory);
        setupSaver = Objects.requireNonNull(saver);
    }

    public void prepareInteractive() {
        interactiveResources = new WindowResources(FileAppearanceLibrary.userLibrary());
        initialRuntime = Objects.requireNonNull(runtimeSettings, "runtimeSettings").load();
        initialAgent = Objects.requireNonNull(agentSettings, "agentSettings").load();
    }

    public StudioWindowCoordinator createInteractive(Stage stage) {
        if (interactiveResources == null)
            throw new IllegalStateException("Interactive resources were not initialized");
        var coordinator =
                new StudioWindowCoordinator(
                        stage,
                        projectCatalog,
                        knownProjects,
                        projectSessionFactory,
                        Objects.requireNonNull(interactiveExecutions),
                        setupSaver,
                        executor,
                        interactiveResources,
                        languageCatalog,
                        windowStateStore,
                        runtimeSettings,
                        initialRuntime);
        if (editorLanguages != null) coordinator.setEditorLanguages(editorLanguages);
        if (agentConnections != null) coordinator.setAgentConnections(agentConnections);
        coordinator.setShipper(shipper);
        coordinator.setAgentSettings(agentSettings, initialAgent);
        return coordinator;
    }
}
