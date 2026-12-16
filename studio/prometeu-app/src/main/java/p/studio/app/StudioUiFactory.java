package p.studio.app;

import javafx.stage.Stage;
import p.studio.api.execution.ExecutionControllerFactory;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.api.shipper.Shipper;

import java.util.Objects;
import java.util.concurrent.Executor;

public final class StudioUiFactory {
    private final ProjectCatalog projectCatalog;
    private final KnownProjects knownProjects;
    private final ProjectLanguageCatalog languageCatalog;
    private final ProjectSessionFactory projectSessionFactory;
    private final Executor executor;
    private final Shipper shipper;
    private final WindowStateStore windowStateStore;
    private ExecutionControllerFactory interactiveExecutions;
    private java.util.function.BiConsumer<p.studio.api.project.ProjectReference,p.studio.api.project.ProjectLocalStudioSetup> setupSaver;
    private p.studio.ui.javafx.window.WindowResources interactiveResources;
    private p.studio.api.preferences.RuntimeSettingsStore runtimeSettings;
    private String initialRuntime;
    private p.studio.api.preferences.AgentSettingsStore agentSettings;
    private p.studio.api.ai.AcpSettings initialAgent;
    private p.studio.api.ai.AgentConnectionFactory agentConnections;

    public StudioUiFactory(ProjectCatalog projectCatalog, KnownProjects knownProjects,
            ProjectLanguageCatalog languageCatalog, ProjectSessionFactory projectSessionFactory,
            Executor executor, Shipper shipper, WindowStateStore windowStateStore) {
        this.projectCatalog = Objects.requireNonNull(projectCatalog);
        this.knownProjects = Objects.requireNonNull(knownProjects);
        this.languageCatalog = Objects.requireNonNull(languageCatalog);
        this.projectSessionFactory = Objects.requireNonNull(projectSessionFactory);
        this.executor = Objects.requireNonNull(executor);
        this.shipper = Objects.requireNonNull(shipper);
        this.windowStateStore = Objects.requireNonNull(windowStateStore);
    }

    public void setAgentSettings(p.studio.api.preferences.AgentSettingsStore settings){agentSettings=Objects.requireNonNull(settings);}
    public void setAgentConnections(p.studio.api.ai.AgentConnectionFactory factory){agentConnections=Objects.requireNonNull(factory);}
    public void setRuntimeSettings(p.studio.api.preferences.RuntimeSettingsStore settings) { runtimeSettings=Objects.requireNonNull(settings); }
    public void enableInteractive(ExecutionControllerFactory factory,
            java.util.function.BiConsumer<p.studio.api.project.ProjectReference,p.studio.api.project.ProjectLocalStudioSetup> saver) {
        interactiveExecutions=Objects.requireNonNull(factory);setupSaver=Objects.requireNonNull(saver);
    }
    public void prepareInteractive(){
        interactiveResources=new p.studio.ui.javafx.window.WindowResources(p.studio.core.appearance.FileAppearanceLibrary.userLibrary());
        initialRuntime=Objects.requireNonNull(runtimeSettings,"runtimeSettings").load();
        initialAgent=Objects.requireNonNull(agentSettings,"agentSettings").load();
    }
    public p.studio.ui.javafx.window.StudioWindowCoordinator createInteractive(Stage stage){
        if(interactiveResources==null)throw new IllegalStateException("Interactive resources were not initialized");
        var coordinator=new p.studio.ui.javafx.window.StudioWindowCoordinator(stage,projectCatalog,knownProjects,projectSessionFactory,
                Objects.requireNonNull(interactiveExecutions),setupSaver,executor,interactiveResources,languageCatalog,windowStateStore,runtimeSettings,initialRuntime);
        if(agentConnections!=null)coordinator.setAgentConnections(agentConnections);
        coordinator.setShipper(shipper);
        coordinator.setAgentSettings(agentSettings,initialAgent);
        return coordinator;
    }
}
