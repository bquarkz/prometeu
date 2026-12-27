package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import p.animation.GlyphBankLayoutSource;
import p.packer.Packer;
import p.packer.PackerWorkspaceService;
import p.studio.api.assets.AssetAuthoringService;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.AssetCatalog;
import p.studio.api.assets.AssetCommands;
import p.studio.api.assets.AssetCreationCatalog;
import p.studio.api.assets.AssetDetails;
import p.studio.api.assets.AssetPacking;
import p.studio.api.assets.AssetWorkspaceStorage;
import p.studio.api.assets.animation.AnimationService;
import p.studio.api.assets.animation.AnimationTasks;
import p.studio.api.assets.bank.AssetBankCompositionSessionFactory;
import p.studio.api.assets.metadata.AssetMetadataService;
import p.studio.api.assets.scene.SceneBankWorkflow;
import p.studio.api.assets.schema.AssetColorSchemaFactory;
import p.studio.api.assets.tiled.TiledAssetService;
import p.studio.api.automation.AgentConnectionGuide;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AgentIntegrationPreparation.Result;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationFailure;
import p.studio.api.automation.EvidenceTools;
import p.studio.api.automation.GuestTestTools;
import p.studio.api.automation.LanguageQueries;
import p.studio.api.automation.ProjectAccess;
import p.studio.api.automation.ProjectKnowledge;
import p.studio.api.automation.TaskIdentity;
import p.studio.api.automation.TaskTools;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.preferences.AgentSettingsStore;
import p.studio.api.preferences.ProjectActivityHistoryStore;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectWorkspaceInitializer;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.api.shipper.Shipper;
import p.studio.app.acp.CodexAcpConnection;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.AssetCapacityProfiles;
import p.studio.app.assets.FileAssetBatchWorkspace;
import p.studio.app.assets.FileProjectData;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.assets.ProjectGlyphBanks;
import p.studio.app.assets.ProjectSoundBanks;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.compiler.CompilerProjectLanguageCatalog;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.compiler.CompilerProjectSourceCreation;
import p.studio.app.compiler.CompilerProjectSourceReader;
import p.studio.app.compiler.EditorDiagnosticRunner;
import p.studio.app.evidence.FileEvidenceStore;
import p.studio.app.evidence.PngEvidenceCodec;
import p.studio.app.install.ManagedStudioInstallation;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.McpAnimationTools;
import p.studio.app.mcp.McpAssetAuthoringTools;
import p.studio.app.mcp.McpConnectionGuide;
import p.studio.app.mcp.McpEvidenceTools;
import p.studio.app.mcp.McpExecutionLogs;
import p.studio.app.mcp.McpGuestTestTools;
import p.studio.app.mcp.McpImageAuthoringTools;
import p.studio.app.mcp.McpLanguageTools;
import p.studio.app.mcp.McpProjectKnowledgeTools;
import p.studio.app.mcp.McpTaskTools;
import p.studio.app.mcp.McpToolCatalog;
import p.studio.app.mcp.McpToolRegistry;
import p.studio.app.mcp.ProjectConnectionPublisher;
import p.studio.app.mcp.StudioAgentPreparation;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.NativePackExecution;
import p.studio.app.runtime.GuestEventDecoder;
import p.studio.app.runtime.GuestTestSupportAdapter;
import p.studio.app.runtime.HeadlessProcessGateway;
import p.studio.app.runtime.ProductVersion;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.app.shipper.NativeManifestExecution;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.assets.AssetBatchWorkspace;
import p.studio.core.assets.DefaultAssetAuthoringService;
import p.studio.core.assets.DefaultAssetCapacityPolicy;
import p.studio.core.assets.FileSystemAssetWorkspaceStorage;
import p.studio.core.assets.PackExecution;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.assets.PackerAssetCommands;
import p.studio.core.assets.PackerAssetCreationCatalog;
import p.studio.core.assets.PackerAssetDetails;
import p.studio.core.assets.PackerAssetPacking;
import p.studio.core.assets.animation.DefaultAnimationService;
import p.studio.core.assets.animation.ManualAnimationService;
import p.studio.core.assets.bank.DefaultAssetBankCompositionSessionFactory;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.core.assets.scene.SceneBankWorkflowService;
import p.studio.core.assets.schema.DefaultAssetColorSchemaFactory;
import p.studio.core.assets.tiled.TiledAssetGenerationService;
import p.studio.core.execution.DefaultExecutionControllerFactory;
import p.studio.core.language.LanguageQueryPort;
import p.studio.core.language.TaskLanguageQueries;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.PackerProjectWorkspaceInitializer;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.project.preferences.JsonAgentSettingsStore;
import p.studio.core.project.preferences.JsonProjectActivityHistoryStore;
import p.studio.core.project.preferences.JsonRuntimeSettingsStore;
import p.studio.core.project.preferences.JsonWindowStateStore;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.session.DefaultEvidenceTools;
import p.studio.core.session.DefaultGuestTestTools;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.DefaultTaskTools;
import p.studio.core.session.ProjectAgentConnection;
import p.studio.core.session.TaskAnimationService;
import p.studio.core.shipper.CompilerBuildGateway;
import p.studio.core.shipper.SavedProjectPreparation;
import p.studio.core.shipper.StudioShipperService;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.composition.FrontendLanguages;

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
    AssetCatalog assetCatalog(PackerWorkspaceService packer, ProjectAccess access) {
        return new PackerAssetCatalog(packer, access);
    }

    @Bean
    AssetCommands assetCommands(PackerWorkspaceService packer, ProjectAccess access) {
        return new PackerAssetCommands(packer, access);
    }

    @Bean
    AssetBudgetInspection assetBudgetInspection(
            ObjectMapper mapper,
            PackerWorkspaceService packer,
            ProjectLocalStudioSetupStore setup,
            RuntimeSettingsStore runtimeSettings) {
        return new AssetBudgetInspection(
                mapper, packer, project -> resolvedSetup(setup.load(project), runtimeSettings));
    }

    private static ProjectLocalStudioSetup resolvedSetup(
            ProjectLocalStudioSetup setup, RuntimeSettingsStore settings) {
        return new ProjectLocalStudioSetup(
                settings.resolve(setup.prometeuRuntimePath()),
                setup.editorIndentation(),
                setup.agentIntegration(),
                setup.memcardPath());
    }

    @Bean
    AssetBatchWorkspace assetBatchWorkspace(
            ObjectMapper mapper, PackerWorkspaceService packer, AssetBudgetInspection budgets) {
        return new FileAssetBatchWorkspace(mapper, packer, budgets::inspect);
    }

    @Bean
    AssetAuthoringService assetAuthoringService(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            AssetBatchWorkspace workspace,
            OperationExecutor operations) {
        return new DefaultAssetAuthoringService(projects, catalog, workspace, operations);
    }

    @Bean
    AssetPacking assetPacking(
            PackerWorkspaceService packer,
            OperationExecutor operations,
            ProjectAccess access,
            AssetBudgetInspection budgets,
            PackExecution execution,
            ProjectLocalStudioSetupStore setups) {
        return new PackerAssetPacking(packer, operations, access)
                .withAssetPreflight(budgets)
                .withPackExecution(execution, setups::load);
    }

    @Bean
    AssetDetails assetDetails(PackerWorkspaceService packer) {
        return new PackerAssetDetails(packer, false);
    }

    @Bean
    AssetCreationCatalog assetCreationCatalog() {
        return new PackerAssetCreationCatalog();
    }

    @Bean
    AssetWorkspaceStorage assetWorkspaceStorage(ProjectAccess access) {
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
    AssetBankCompositionSessionFactory assetBankCompositionSessionFactory(
            AssetCapacityPolicy capacityPolicy) {
        return new DefaultAssetBankCompositionSessionFactory(capacityPolicy);
    }

    @Bean
    AssetMetadataService assetMetadataService(
            ObjectMapper mapper, ProjectAccess access, PackerWorkspaceService packer) {
        return new AssetStudioMetadataService(mapper, access, packer);
    }

    @Bean
    SceneBankWorkflow sceneBankWorkflow(
            AssetCatalog assetCatalog, ObjectMapper mapper, ProjectAccess access) {
        return new SceneBankWorkflowService(assetCatalog, mapper, access);
    }

    @Bean
    TiledAssetService tiledAssetService(
            AssetMetadataService metadataService, ProjectAccess access) {
        return new TiledAssetGenerationService(metadataService, access);
    }

    @Bean
    WindowStateStore windowStateStore(ObjectMapper mapper) {
        return new JsonWindowStateStore(resolveWindowStateStorage(), mapper);
    }

    @Bean
    RuntimeSettingsStore runtimeSettingsStore(ObjectMapper mapper) {
        var stored =
                new JsonRuntimeSettingsStore(
                        Path.of(
                                System.getProperty(
                                        "prometeu.runtime.settings",
                                        Path.of(
                                                        System.getProperty("user.home"),
                                                        ".prometeu-studio",
                                                        "runtime-settings.json")
                                                .toString())),
                        mapper);
        return new RuntimeSettingsStore() {
            @Override
            public String load() {
                return stored.load();
            }

            @Override
            public void save(String value) {
                if (value != null && !value.isBlank()) validate(value);
                stored.save(value);
            }

            @Override
            public void validate(String value) {
                stored.validate(value);
                ProductVersion.requireCompatible(value);
            }
        };
    }

    @Bean
    PackExecution packExecution(
            RuntimeSettingsStore runtimeSettings,
            ObjectMapper mapper,
            PackerWorkspaceService packer) {
        return new NativePackExecution(runtimeSettings, mapper, packer);
    }

    @Bean
    AgentSettingsStore agentSettingsStore(ObjectMapper mapper) {
        return new JsonAgentSettingsStore(
                Path.of(System.getProperty("user.home"), ".prometeu-studio", "ai-settings.json"),
                mapper);
    }

    @Bean
    ProjectActivityHistoryStore projectActivityHistoryStore(ObjectMapper mapper) {
        return new JsonProjectActivityHistoryStore(mapper);
    }

    @Bean
    GlyphBankLayoutSource glyphBankLayoutSource(
            PackerWorkspaceService packer, ObjectMapper mapper) {
        return new PackerGlyphBankLayouts(packer, mapper);
    }

    @Bean
    DefaultAnimationService animationEngine(GlyphBankLayoutSource layouts, AssetCatalog catalog) {
        return new DefaultAnimationService(layouts, catalog);
    }

    @Bean
    AnimationService animationService(DefaultAnimationService engine, ProjectAccess access) {
        return new ManualAnimationService(engine, access);
    }

    @Bean
    AnimationTasks animationTasks(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            DefaultAnimationService engine) {
        return new TaskAnimationService(projects, catalog, engine);
    }

    @Bean
    CompilerBuildGateway compilerBuildGateway(
            GlyphBankLayoutSource layouts, RuntimeSettingsStore runtimeSettings) {
        return new CompilerBuildGatewayAdapter(layouts, runtimeSettings);
    }

    @Bean
    StudioShipperService shipper(
            CompilerBuildGateway compiler,
            PackerWorkspaceService packer,
            ObjectMapper mapper,
            OperationExecutor operations,
            ProjectAccess access,
            AssetBudgetInspection budgets,
            ProjectLocalStudioSetupStore setupStore,
            PackExecution packExecution,
            RuntimeSettingsStore runtimeSettings) {
        var runtimeProfiles = new AssetCapacityProfiles(mapper);
        return new StudioShipperService(compiler, packer, mapper, operations, access)
                .withAssetPreflight(budgets)
                .withNativeSceneTarget(runtimeProfiles::nativeSceneTarget)
                .withProjectSetup(
                        project -> resolvedSetup(setupStore.load(project), runtimeSettings))
                .withPackExecution(packExecution)
                .withManifestExecution(new NativeManifestExecution(runtimeSettings))
                .withRuntimeResolver(runtimeSettings::resolve);
    }

    @Bean(destroyMethod = "shutdown")
    ExecutorService studioExecutor() {
        return Executors.newFixedThreadPool(
                4, Thread.ofPlatform().daemon().name("studio-worker-", 1).factory());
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
    ProjectAccessRegistry projectAccessRegistry() {
        return new ProjectAccessRegistry();
    }

    @Bean(name = "projectSessionFactory", destroyMethod = "close")
    DefaultProjectSessionFactory configuredProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            ProjectAccessRegistry access,
            OperationExecutor operations,
            AutomationConnectionLifecycle connections,
            AgentIntegrationPreparation preparation,
            EvidenceTools evidence,
            GuestTestTools tests,
            AssetAuthoringService authoring,
            PackerWorkspaceService packer,
            LanguageCatalog editorLanguageCatalog) {
        var factory =
                projectSessionFactory(
                        stateStore,
                        setupStore,
                        access,
                        operations,
                        connections,
                        preparation,
                        evidence,
                        tests,
                        authoring);
        factory.setEditorLanguages(editorLanguageCatalog);
        factory.setProjectData(session -> new FileProjectData(session, packer, access));
        factory.setSoundBanks(session -> new ProjectSoundBanks(session, packer, access, authoring));
        return factory;
    }

    DefaultProjectSessionFactory projectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            ProjectAccessRegistry access,
            OperationExecutor operations,
            AutomationConnectionLifecycle connections,
            AgentIntegrationPreparation preparation,
            EvidenceTools evidence,
            GuestTestTools tests,
            AssetAuthoringService authoring) {
        var factory =
                new DefaultProjectSessionFactory(
                        stateStore,
                        setupStore,
                        access,
                        operations,
                        connections,
                        preparation,
                        project -> Optional.of(new CompilerProjectSolution(project)),
                        project -> Optional.of(new CompilerProjectBundledSources(project)),
                        project -> Optional.of(new CompilerProjectSourceReader(project)),
                        CompilerProjectSourceCreation::forProject);
        factory.setDocumentStorage(
                Path.of(System.getProperty("user.home"), ".prometeu-studio", "document-recovery"));
        factory.setEvidenceTools(evidence);
        factory.setGuestTestTools(tests);
        factory.setAssetAuthoring(authoring);
        factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
        return factory;
    }

    @Bean
    ProjectCatalog projectCatalog(
            ObjectMapper mapper,
            ProjectLocalStudioSetupStore setupStore,
            AgentIntegrationPreparation preparation) {
        return new ProjectCatalogService(
                resolveDefaultProjectsRoot(),
                mapper,
                setupStore,
                preparation,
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
    LanguageCatalog editorLanguageCatalog() {
        FrontendRegistryService.bootstrapDefaults();
        return new LanguageCatalog(
                FrontendRegistryService.listProviders().stream()
                        .map(provider ->
                                FrontendLanguages.provider(
                                        provider.specification().getLanguageId(),
                                        provider.lexicalScanner(),
                                        provider.highlightProvider(),
                                        provider.specification().getSemanticPresentation(),
                                        provider.diagnosticProvider(),
                                        new EditorDiagnosticRunner(provider),
                                        provider.declarationProvider(),
                                        provider.completionProvider(),
                                        provider.usagesProvider(),
                                        provider.renameProvider(),
                                        provider.hoverProvider(),
                                        provider.signatureHelpProvider(),
                                        provider.documentSymbolsProvider(),
                                        provider.foldingProvider(),
                                        provider.structuralSelectionProvider(),
                                        provider.documentLinksProvider(),
                                        provider.callHierarchyProvider(),
                                        provider.projectSymbolsProvider(),
                                        provider.quickFixProvider()))
                        .toList());
    }

    @Bean
    StudioUiFactory studioUiFactory(
            ProjectCatalog projectCatalog,
            KnownProjects knownProjects,
            ProjectLanguageCatalog languageCatalog,
            LanguageCatalog editorLanguageCatalog,
            ProjectSessionFactory projectSessionFactory,
            ExecutorService studioExecutor,
            Shipper shipper,
            WindowStateStore windowStateStore,
            ObjectMapper mapper,
            OperationExecutor operations,
            ProjectAccessRegistry access,
            ProjectLocalStudioSetupStore setupStore,
            RuntimeSettingsStore runtimeSettings,
            AgentSettingsStore agentSettings,
            AgentIntegrationPreparation preparation) {
        var factory =
                new StudioUiFactory(
                        projectCatalog,
                        knownProjects,
                        languageCatalog,
                        projectSessionFactory,
                        studioExecutor,
                        shipper,
                        windowStateStore);
        factory.setEditorLanguages(editorLanguageCatalog);
        factory.setRuntimeSettings(runtimeSettings);
        factory.setAgentSettings(agentSettings);
        factory.setAgentConnections(root ->
                new ProjectAgentConnection(
                        new CodexAcpConnection(root, mapper),
                        access.requireAutomation(root),
                        () ->
                                setupStore
                                                .load(projectCatalog.openProject(root))
                                                .agentIntegration()
                                                .enabled()
                                        ? preparation.status(root)
                                        : new Result(
                                                false, "Project assistant integration is disabled"),
                        () ->
                                setupStore
                                                .load(projectCatalog.openProject(root))
                                                .agentIntegration()
                                                .enabled()
                                        ? preparation.prepare(root)
                                        : new Result(
                                                false, "Project assistant integration is disabled"),
                        studioExecutor));
        factory.enableInteractive(
                new DefaultExecutionControllerFactory(
                        shipper, new StudioRuntimeGateway(mapper), operations, access),
                (project, setup) -> {
                    try (var lease = access.enterManual(project.rootPath())) {
                        setupStore.save(project, setup);
                    }
                });
        return factory;
    }

    @Bean
    McpToolCatalog mcpToolCatalog(ObjectMapper mapper) {
        return new McpToolCatalog(mapper);
    }

    @Bean
    ProjectKnowledge projectKnowledge(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            ObjectMapper mapper,
            GlyphBankLayoutSource layouts) {
        return new CompilerProjectKnowledge(projects, catalog, mapper, layouts);
    }

    // PLAN-17: queries fail explicitly until a language service replaces LSP.
    @Bean
    LanguageQueryPort automationLanguagePort() {
        return new LanguageQueryPort() {
            public Map<String, Object> query(
                    TaskIdentity task, String operation, Map<String, Object> parameters) {
                throw new AutomationException(
                        AutomationFailure.Code.UNSUPPORTED_CAPABILITY,
                        "Language queries are temporarily unavailable");
            }

            public void endTask(TaskIdentity task) {}
        };
    }

    @Bean
    LanguageQueries languageQueries(ProjectAccessRegistry projects, LanguageQueryPort language) {
        return new TaskLanguageQueries(projects, language);
    }

    @Bean
    HeadlessGateway headlessGateway(ObjectMapper mapper, ProjectLocalStudioSetupStore setup) {
        return new HeadlessProcessGateway(mapper, setup::load);
    }

    @Bean
    TaskTools taskTools(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            SavedProjectPreparation shipper,
            Optional<HeadlessGateway> headless) {
        return new DefaultTaskTools(projects, catalog, shipper, headless);
    }

    @Bean
    EvidenceTools evidenceTools(
            ProjectAccessRegistry projects, TaskTools tasks, ObjectMapper mapper) {
        return new DefaultEvidenceTools(
                projects, tasks, new FileEvidenceStore(mapper), new PngEvidenceCodec());
    }

    @Bean(destroyMethod = "close")
    DefaultGuestTestTools guestTestTools(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            SavedProjectPreparation shipper,
            HeadlessGateway gateway,
            ObjectMapper mapper,
            OperationExecutor operations) {
        var support =
                new GuestTestSupportAdapter(
                        mapper, new FileEvidenceStore(mapper), new PngEvidenceCodec());
        return new DefaultGuestTestTools(
                projects,
                catalog,
                shipper,
                gateway,
                support,
                new GuestEventDecoder(mapper),
                operations);
    }

    @Bean
    McpToolRegistry mcpToolRegistry(
            McpToolCatalog catalog,
            ObjectMapper mapper,
            ProjectKnowledge knowledge,
            LanguageQueries language,
            TaskTools tasks,
            AnimationTasks animations,
            EvidenceTools evidence,
            GuestTestTools tests,
            AssetAuthoringService assets,
            Optional<HeadlessGateway> headless,
            ProjectAccessRegistry projects) {
        var handlers = new LinkedHashMap<>(McpProjectKnowledgeTools.handlers(knowledge, mapper));
        handlers.putAll(McpLanguageTools.handlers(language, mapper));
        handlers.putAll(McpTaskTools.handlers(tasks, mapper, headless.isPresent()));
        handlers.putAll(McpAnimationTools.handlers(animations, mapper));
        handlers.putAll(McpEvidenceTools.handlers(evidence, mapper));
        if (headless.isPresent()) handlers.putAll(McpGuestTestTools.handlers(tests, mapper));
        handlers.putAll(McpAssetAuthoringTools.handlers(assets, mapper));
        handlers.putAll(McpImageAuthoringTools.handlers(projects, mapper));
        handlers.putAll(McpExecutionLogs.handlers(projects, mapper));
        return new McpToolRegistry(catalog, mapper, handlers);
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    LocalMcpServer localMcpServer(ObjectMapper mapper, McpToolRegistry tools) {
        return new LocalMcpServer(mapper, tools);
    }

    @Bean
    AutomationConnectionLifecycle connectionLifecycle(LocalMcpServer server, ObjectMapper mapper) {
        return new ProjectConnectionPublisher(server, mapper);
    }

    @Bean
    AgentIntegrationPreparation agentPreparation(ObjectMapper mapper) {
        return new StudioAgentPreparation(ManagedStudioInstallation.defaultRoot(), mapper);
    }

    @Bean
    AgentConnectionGuide connectionGuide(
            LocalMcpServer server,
            ProjectAccessRegistry projects,
            ObjectMapper mapper,
            AgentIntegrationPreparation preparation) {
        return new McpConnectionGuide(server, projects, mapper, preparation);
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
                .toAbsolutePath()
                .normalize();
    }

    private static Path resolveWindowStateStorage() {
        return Path.of(System.getProperty("user.home"), ".prometeu-studio", "window-state.json")
                .toAbsolutePath()
                .normalize();
    }
}
