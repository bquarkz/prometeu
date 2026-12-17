package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import p.packer.PackerWorkspaceService;
import p.studio.api.project.KnownProjects;
import p.studio.api.assets.AssetCatalog;
import p.studio.api.assets.AssetCommands;
import p.studio.api.assets.AssetPacking;
import p.studio.api.assets.AssetDetails;
import p.studio.api.assets.AssetCreationCatalog;
import p.studio.api.assets.AssetWorkspaceStorage;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.schema.AssetColorSchemaFactory;
import p.studio.api.assets.bank.AssetBankCompositionSessionFactory;
import p.studio.api.assets.metadata.AssetMetadataService;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.assets.PackerAssetCommands;
import p.studio.core.assets.PackerAssetPacking;
import p.studio.core.assets.PackerAssetDetails;
import p.studio.core.assets.PackerAssetCreationCatalog;
import p.studio.core.assets.FileSystemAssetWorkspaceStorage;
import p.studio.core.assets.DefaultAssetCapacityPolicy;
import p.studio.core.assets.schema.DefaultAssetColorSchemaFactory;
import p.studio.core.assets.bank.DefaultAssetBankCompositionSessionFactory;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.api.assets.scene.SceneBankWorkflow;
import p.studio.api.assets.tiled.TiledAssetService;
import p.studio.core.assets.scene.SceneBankWorkflowService;
import p.studio.core.assets.tiled.TiledAssetGenerationService;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.app.compiler.CompilerProjectLanguageCatalog;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.compiler.CompilerProjectSourceReader;
import p.studio.app.compiler.CompilerProjectSourceCreation;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.api.shipper.Shipper;
import p.studio.core.shipper.CompilerBuildGateway;
import p.studio.core.shipper.StudioShipperService;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.api.project.ProjectWorkspaceInitializer;
import p.studio.core.project.PackerProjectWorkspaceInitializer;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.packer.Packer;
import p.studio.compiler.FrontendRegistryService;
import p.studio.api.preferences.WindowStateStore;
import p.studio.core.project.preferences.JsonWindowStateStore;
import p.studio.api.preferences.ProjectActivityHistoryStore;
import p.studio.core.project.preferences.JsonProjectActivityHistoryStore;
import p.studio.api.operation.OperationExecutor;
import p.studio.app.operation.ExecutorOperationExecutor;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration(proxyBeanMethods = false)
public class StudioApplicationConfiguration {
    @Bean
    ObjectMapper objectMapper() {
        return new ObjectMapper();
    }

    @Bean(destroyMethod = "close")
    Packer packer(ObjectMapper mapper) {
        return Packer.bootstrap(mapper, ignored -> {});
    }

    @Bean
    PackerWorkspaceService packerWorkspaceService(Packer packer) {
        return packer.workspaceService();
    }

    @Bean
    AssetCatalog assetCatalog(PackerWorkspaceService packer, p.studio.api.automation.ProjectAccess access) {
        return new PackerAssetCatalog(packer, access);
    }

    @Bean
    AssetCommands assetCommands(PackerWorkspaceService packer, p.studio.api.automation.ProjectAccess access) {
        return new PackerAssetCommands(packer, access);
    }

    @Bean
    p.studio.app.assets.AssetBudgetInspection assetBudgetInspection(ObjectMapper mapper,PackerWorkspaceService packer,ProjectLocalStudioSetupStore setup,
            p.studio.api.preferences.RuntimeSettingsStore runtimeSettings) {
        return new p.studio.app.assets.AssetBudgetInspection(mapper,packer,project -> resolvedSetup(setup.load(project), runtimeSettings));
    }
    private static p.studio.api.project.ProjectLocalStudioSetup resolvedSetup(p.studio.api.project.ProjectLocalStudioSetup setup,
            p.studio.api.preferences.RuntimeSettingsStore settings) {
        return new p.studio.api.project.ProjectLocalStudioSetup(settings.resolve(setup.prometeuRuntimePath()),
                setup.editorIndentation(), setup.agentIntegration(), setup.memcardPath());
    }
    @Bean
    p.studio.core.assets.AssetBatchWorkspace assetBatchWorkspace(ObjectMapper mapper,PackerWorkspaceService packer,p.studio.app.assets.AssetBudgetInspection budgets) {
        return new p.studio.app.assets.FileAssetBatchWorkspace(mapper,packer,budgets::inspect);
    }
    @Bean
    p.studio.api.assets.AssetAuthoringService assetAuthoringService(p.studio.core.project.ProjectAccessRegistry projects,ProjectCatalog catalog,
            p.studio.core.assets.AssetBatchWorkspace workspace,OperationExecutor operations) {
        return new p.studio.core.assets.DefaultAssetAuthoringService(projects,catalog,workspace,operations);
    }

    @Bean
    AssetPacking assetPacking(PackerWorkspaceService packer, OperationExecutor operations, p.studio.api.automation.ProjectAccess access,p.studio.app.assets.AssetBudgetInspection budgets,
            p.studio.core.assets.PackExecution execution, ProjectLocalStudioSetupStore setups) {
        return new PackerAssetPacking(packer, operations, access).withAssetPreflight(budgets).withPackExecution(execution, setups::load);
    }

    @Bean
    AssetDetails assetDetails(PackerWorkspaceService packer) {
        return new PackerAssetDetails(packer,false);
    }

    @Bean
    AssetCreationCatalog assetCreationCatalog() {
        return new PackerAssetCreationCatalog();
    }

    @Bean
    AssetWorkspaceStorage assetWorkspaceStorage(p.studio.api.automation.ProjectAccess access) {
        return new FileSystemAssetWorkspaceStorage(access);
    }

    @Bean
    AssetCapacityPolicy assetCapacityPolicy() {
        return new DefaultAssetCapacityPolicy();
    }

    @Bean
    AssetColorSchemaFactory assetColorSchemaFactory() {
        return new DefaultAssetColorSchemaFactory();
    }

    @Bean
    AssetBankCompositionSessionFactory assetBankCompositionSessionFactory(AssetCapacityPolicy capacityPolicy) {
        return new DefaultAssetBankCompositionSessionFactory(capacityPolicy);
    }

    @Bean
    AssetMetadataService assetMetadataService(ObjectMapper mapper, p.studio.api.automation.ProjectAccess access,PackerWorkspaceService packer) {
        return new AssetStudioMetadataService(mapper, access,packer);
    }

    @Bean
    SceneBankWorkflow sceneBankWorkflow(AssetCatalog assetCatalog, ObjectMapper mapper, p.studio.api.automation.ProjectAccess access) {
        return new SceneBankWorkflowService(assetCatalog, mapper, access);
    }

    @Bean
    TiledAssetService tiledAssetService(AssetMetadataService metadataService, p.studio.api.automation.ProjectAccess access) {
        return new TiledAssetGenerationService(metadataService, access);
    }

    @Bean
    WindowStateStore windowStateStore(ObjectMapper mapper) {
        return new JsonWindowStateStore(resolveWindowStateStorage(), mapper);
    }

    @Bean
    p.studio.api.preferences.RuntimeSettingsStore runtimeSettingsStore(ObjectMapper mapper) {
        var stored = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(
                Path.of(System.getProperty("prometeu.runtime.settings", Path.of(System.getProperty("user.home"),
                        ".prometeu-studio", "runtime-settings.json").toString())), mapper);
        return new p.studio.api.preferences.RuntimeSettingsStore() {
            @Override public String load() { return stored.load(); }
            @Override public void save(String value) { if (value != null && !value.isBlank()) validate(value); stored.save(value); }
            @Override public void validate(String value) {
                stored.validate(value);
                p.studio.app.runtime.ProductVersion.requireCompatible(value);
            }
        };
    }
    @Bean
    p.studio.core.assets.PackExecution packExecution(p.studio.api.preferences.RuntimeSettingsStore runtimeSettings, ObjectMapper mapper, PackerWorkspaceService packer) {
        return new p.studio.app.packer.NativePackExecution(runtimeSettings, mapper, packer);
    }
    @Bean
    p.studio.api.preferences.AgentSettingsStore agentSettingsStore(ObjectMapper mapper) {
        return new p.studio.core.project.preferences.JsonAgentSettingsStore(
                Path.of(System.getProperty("user.home"),".prometeu-studio","ai-settings.json"),mapper);
    }

    @Bean
    ProjectActivityHistoryStore projectActivityHistoryStore(ObjectMapper mapper) {
        return new JsonProjectActivityHistoryStore(mapper);
    }

    @Bean
    p.animation.GlyphBankLayoutSource glyphBankLayoutSource(PackerWorkspaceService packer,ObjectMapper mapper) {
        return new p.studio.app.assets.PackerGlyphBankLayouts(packer,mapper);
    }

    @Bean
    p.studio.core.assets.animation.DefaultAnimationService animationEngine(p.animation.GlyphBankLayoutSource layouts,AssetCatalog catalog) {
        return new p.studio.core.assets.animation.DefaultAnimationService(layouts,catalog);
    }

    @Bean
    p.studio.api.assets.animation.AnimationService animationService(p.studio.core.assets.animation.DefaultAnimationService engine,p.studio.api.automation.ProjectAccess access) {
        return new p.studio.core.assets.animation.ManualAnimationService(engine,access);
    }

    @Bean
    p.studio.api.assets.animation.AnimationTasks animationTasks(p.studio.core.project.ProjectAccessRegistry projects,ProjectCatalog catalog,p.studio.core.assets.animation.DefaultAnimationService engine) {
        return new p.studio.core.session.TaskAnimationService(projects,catalog,engine);
    }

    @Bean
    CompilerBuildGateway compilerBuildGateway(p.animation.GlyphBankLayoutSource layouts, p.studio.api.preferences.RuntimeSettingsStore runtimeSettings) {
        return new CompilerBuildGatewayAdapter(layouts, runtimeSettings);
    }

    @Bean
    StudioShipperService shipper(CompilerBuildGateway compiler, PackerWorkspaceService packer, ObjectMapper mapper,
            OperationExecutor operations, p.studio.api.automation.ProjectAccess access,p.studio.app.assets.AssetBudgetInspection budgets,
            ProjectLocalStudioSetupStore setupStore, p.studio.core.assets.PackExecution packExecution, p.studio.api.preferences.RuntimeSettingsStore runtimeSettings) {
        var runtimeProfiles = new p.studio.app.assets.AssetCapacityProfiles(mapper);
        return new StudioShipperService(compiler, packer, mapper, operations, access)
                .withAssetPreflight(budgets).withNativeSceneTarget(runtimeProfiles::nativeSceneTarget).withProjectSetup(project -> resolvedSetup(setupStore.load(project), runtimeSettings)).withPackExecution(packExecution).withManifestExecution(new p.studio.app.shipper.NativeManifestExecution(runtimeSettings)).withRuntimeResolver(runtimeSettings::resolve);
    }

    @Bean(destroyMethod = "shutdown")
    ExecutorService studioExecutor() {
        return Executors.newFixedThreadPool(4, Thread.ofPlatform().daemon().name("studio-worker-", 1).factory());
    }

    @Bean
    OperationExecutor operationExecutor(ExecutorService studioExecutor) {
        return new ExecutorOperationExecutor(studioExecutor);
    }

    @Bean
    ProjectLocalStudioSetupStore projectLocalStudioSetupStore(ObjectMapper mapper) {
        return new ProjectLocalStudioSetupStore(mapper);
    }

    @Bean
    ProjectLocalStudioStateStore projectLocalStudioStateStore(ObjectMapper mapper) {
        return new ProjectLocalStudioStateStore(mapper);
    }

    @Bean
    p.studio.app.lsp.InProcessLanguageWorkspace projectLanguageWorkspace(p.animation.GlyphBankLayoutSource layouts,
            ProjectCatalog catalog,p.studio.api.automation.ProjectKnowledge knowledge,ObjectMapper mapper) {
        return new p.studio.app.lsp.InProcessLanguageWorkspace(layouts, null, catalog, knowledge, mapper);
    }

    @Bean
    p.studio.core.project.ProjectAccessRegistry projectAccessRegistry() {
        return new p.studio.core.project.ProjectAccessRegistry();
    }

    @Bean(name = "projectSessionFactory", destroyMethod = "close")
    DefaultProjectSessionFactory configuredProjectSessionFactory(ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore, LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access, OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation, p.studio.api.automation.EvidenceTools evidence,
            p.studio.api.automation.GuestTestTools tests,p.studio.api.assets.AssetAuthoringService authoring, PackerWorkspaceService packer) {
        var factory = projectSessionFactory(stateStore, setupStore, lsp, access, operations, connections, preparation,
                evidence, tests, authoring);
        factory.setProjectData(session -> new p.studio.app.assets.FileProjectData(session, packer, access));
        factory.setSoundBanks(session -> new p.studio.app.assets.ProjectSoundBanks(session, packer, access, authoring));
        return factory;
    }

    DefaultProjectSessionFactory projectSessionFactory(ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore, LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access, OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation, p.studio.api.automation.EvidenceTools evidence,
            p.studio.api.automation.GuestTestTools tests,p.studio.api.assets.AssetAuthoringService authoring) {
        var factory = new DefaultProjectSessionFactory(stateStore, setupStore, lsp, access, operations, connections, preparation,
                project -> java.util.Optional.of(new CompilerProjectSolution(project)),
                project -> java.util.Optional.of(new CompilerProjectBundledSources(project)),
                project -> java.util.Optional.of(new CompilerProjectSourceReader(project)),
                CompilerProjectSourceCreation::forProject);
        factory.setEvidenceTools(evidence);
        factory.setGuestTestTools(tests);
        factory.setAssetAuthoring(authoring);
        factory.setGlyphBanks(session -> new p.studio.app.assets.ProjectGlyphBanks(session,authoring));
        return factory;
    }

    @Bean
    ProjectCatalog projectCatalog(ObjectMapper mapper, ProjectLocalStudioSetupStore setupStore,
            p.studio.api.automation.AgentIntegrationPreparation preparation) {
        return new ProjectCatalogService(resolveDefaultProjectsRoot(), mapper, setupStore, preparation,
                FrontendRegistryService::languageIdOrDefault);
    }

    @Bean
    KnownProjects knownProjects(ProjectCatalog projectCatalog) {
        return new KnownProjectsService(resolveKnownProjectsStorage(), projectCatalog);
    }

    @Bean
    ProjectWorkspaceInitializer projectWorkspaceInitializer(PackerWorkspaceService packer) {
        return new PackerProjectWorkspaceInitializer(packer);
    }

    @Bean
    ProjectLanguageCatalog projectLanguageCatalog() {
        FrontendRegistryService.bootstrapDefaults();
        return new CompilerProjectLanguageCatalog();
    }

    @Bean
    StudioUiFactory studioUiFactory(
            ProjectCatalog projectCatalog, KnownProjects knownProjects, ProjectLanguageCatalog languageCatalog,
            ProjectSessionFactory projectSessionFactory, ExecutorService studioExecutor, Shipper shipper,
            WindowStateStore windowStateStore,
            ObjectMapper mapper,OperationExecutor operations,
            p.studio.core.project.ProjectAccessRegistry access,ProjectLocalStudioSetupStore setupStore,
            p.studio.api.preferences.RuntimeSettingsStore runtimeSettings,p.studio.api.preferences.AgentSettingsStore agentSettings,
            p.studio.api.automation.AgentIntegrationPreparation preparation) {
        var factory = new StudioUiFactory(projectCatalog, knownProjects, languageCatalog, projectSessionFactory,
                studioExecutor, shipper, windowStateStore);
        factory.setRuntimeSettings(runtimeSettings);
        factory.setAgentSettings(agentSettings);
        factory.setAgentConnections(root->new p.studio.core.session.ProjectAgentConnection(
                new p.studio.app.acp.CodexAcpConnection(root,mapper),access.requireAutomation(root),
                ()->setupStore.load(projectCatalog.openProject(root)).agentIntegration().enabled()?preparation.status(root):
                        new p.studio.api.automation.AgentIntegrationPreparation.Result(false,"Project assistant integration is disabled"),
                ()->setupStore.load(projectCatalog.openProject(root)).agentIntegration().enabled()?preparation.prepare(root):
                        new p.studio.api.automation.AgentIntegrationPreparation.Result(false,"Project assistant integration is disabled"),studioExecutor));
        factory.enableInteractive(new p.studio.core.execution.DefaultExecutionControllerFactory(shipper,
                new p.studio.app.runtime.studio.StudioRuntimeGateway(mapper),operations,access),
                (project,setup)->{try(var lease=access.enterManual(project.rootPath())){setupStore.save(project,setup);}});
        return factory;
    }

    @Bean
    p.studio.app.mcp.McpToolCatalog mcpToolCatalog(ObjectMapper mapper) {
        return new p.studio.app.mcp.McpToolCatalog(mapper);
    }

    @Bean
    p.studio.api.automation.ProjectKnowledge projectKnowledge(
            p.studio.core.project.ProjectAccessRegistry projects, ProjectCatalog catalog, ObjectMapper mapper, p.animation.GlyphBankLayoutSource layouts) {
        return new p.studio.app.compiler.CompilerProjectKnowledge(projects, catalog, mapper, layouts);
    }

    @Bean
    p.studio.core.language.LanguageQueryPort automationLanguagePort(p.studio.app.lsp.InProcessLanguageWorkspace workspace) {
        return workspace.savedQueries();
    }

    @Bean
    p.studio.api.automation.LanguageQueries languageQueries(p.studio.core.project.ProjectAccessRegistry projects,
            p.studio.core.language.LanguageQueryPort language) {
        return new p.studio.core.language.TaskLanguageQueries(projects, language);
    }

    @Bean
    p.studio.core.runtime.HeadlessGateway headlessGateway(ObjectMapper mapper, ProjectLocalStudioSetupStore setup) {
        return new p.studio.app.runtime.HeadlessProcessGateway(mapper, setup::load);
    }

    @Bean
    p.studio.api.automation.TaskTools taskTools(p.studio.core.project.ProjectAccessRegistry projects,
            ProjectCatalog catalog, p.studio.core.shipper.SavedProjectPreparation shipper,
            java.util.Optional<p.studio.core.runtime.HeadlessGateway> headless) {
        return new p.studio.core.session.DefaultTaskTools(projects, catalog, shipper, headless);
    }

    @Bean
    p.studio.api.automation.EvidenceTools evidenceTools(p.studio.core.project.ProjectAccessRegistry projects,
            p.studio.api.automation.TaskTools tasks, ObjectMapper mapper) {
        return new p.studio.core.session.DefaultEvidenceTools(projects, tasks,
                new p.studio.app.evidence.FileEvidenceStore(mapper), new p.studio.app.evidence.PngEvidenceCodec());
    }

    @Bean(destroyMethod = "close")
    p.studio.core.session.DefaultGuestTestTools guestTestTools(p.studio.core.project.ProjectAccessRegistry projects,
            ProjectCatalog catalog, p.studio.core.shipper.SavedProjectPreparation shipper,
            p.studio.core.runtime.HeadlessGateway gateway, ObjectMapper mapper, OperationExecutor operations) {
        var support = new p.studio.app.runtime.GuestTestSupportAdapter(mapper,
                new p.studio.app.evidence.FileEvidenceStore(mapper),new p.studio.app.evidence.PngEvidenceCodec());
        return new p.studio.core.session.DefaultGuestTestTools(projects,catalog,shipper,gateway,support,
                new p.studio.app.runtime.GuestEventDecoder(mapper),operations);
    }

    @Bean
    p.studio.app.mcp.McpToolRegistry mcpToolRegistry(p.studio.app.mcp.McpToolCatalog catalog, ObjectMapper mapper,
            p.studio.api.automation.ProjectKnowledge knowledge, p.studio.api.automation.LanguageQueries language,
            p.studio.api.automation.TaskTools tasks, p.studio.api.assets.animation.AnimationTasks animations,
            p.studio.api.automation.EvidenceTools evidence, p.studio.api.automation.GuestTestTools tests,p.studio.api.assets.AssetAuthoringService assets, java.util.Optional<p.studio.core.runtime.HeadlessGateway> headless,
            p.studio.core.project.ProjectAccessRegistry projects) {
        var handlers = new java.util.LinkedHashMap<>(p.studio.app.mcp.McpProjectKnowledgeTools.handlers(knowledge, mapper));
        handlers.putAll(p.studio.app.mcp.McpLanguageTools.handlers(language, mapper));
        handlers.putAll(p.studio.app.mcp.McpTaskTools.handlers(tasks, mapper, headless.isPresent()));
        handlers.putAll(p.studio.app.mcp.McpAnimationTools.handlers(animations, mapper));
        handlers.putAll(p.studio.app.mcp.McpEvidenceTools.handlers(evidence, mapper));
        if(headless.isPresent())handlers.putAll(p.studio.app.mcp.McpGuestTestTools.handlers(tests,mapper));
        handlers.putAll(p.studio.app.mcp.McpAssetAuthoringTools.handlers(assets,mapper));
        handlers.putAll(p.studio.app.mcp.McpImageAuthoringTools.handlers(projects,mapper));
        handlers.putAll(p.studio.app.mcp.McpExecutionLogs.handlers(projects, mapper));
        return new p.studio.app.mcp.McpToolRegistry(catalog, mapper, handlers);
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    p.studio.app.mcp.LocalMcpServer localMcpServer(ObjectMapper mapper, p.studio.app.mcp.McpToolRegistry tools) {
        return new p.studio.app.mcp.LocalMcpServer(mapper, tools);
    }

    @Bean
    p.studio.api.automation.AutomationConnectionLifecycle connectionLifecycle(p.studio.app.mcp.LocalMcpServer server, ObjectMapper mapper) {
        return new p.studio.app.mcp.ProjectConnectionPublisher(server, mapper);
    }
    @Bean
    p.studio.api.automation.AgentIntegrationPreparation agentPreparation(ObjectMapper mapper) {
        return new p.studio.app.mcp.StudioAgentPreparation(p.studio.app.install.ManagedStudioInstallation.defaultRoot(), mapper);
    }
    @Bean
    p.studio.api.automation.AgentConnectionGuide connectionGuide(p.studio.app.mcp.LocalMcpServer server,
            p.studio.core.project.ProjectAccessRegistry projects, ObjectMapper mapper,
            p.studio.api.automation.AgentIntegrationPreparation preparation) {
        return new p.studio.app.mcp.McpConnectionGuide(server, projects, mapper, preparation);
    }

    private static Path resolveDefaultProjectsRoot() {
        Path cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (cursor != null) {
            if (cursor.resolve("settings.gradle.kts").toFile().exists()
                    && cursor.resolve("test-projects").toFile().exists()) {
                return cursor.resolve("test-projects");
            }
            cursor = cursor.getParent();
        }
        return Path.of("test-projects").toAbsolutePath().normalize();
    }

    private static Path resolveKnownProjectsStorage() {
        return Path.of(System.getProperty("user.home"), ".prometeu-studio", "known-projects.txt")
                .toAbsolutePath().normalize();
    }

    private static Path resolveWindowStateStorage() {
        return Path.of(System.getProperty("user.home"), ".prometeu-studio", "window-state.json")
                .toAbsolutePath().normalize();
    }
}
