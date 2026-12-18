package p.studio.lsp.services.protocol;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.services.*;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.Lsp4jProtocolMessageMapper;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

public final class PrometeuLanguageServer
        implements ExternalSourceLanguageServer, LanguageClientAware {
    private p.studio.lsp.services.compiler.ExternalSourceRegistry externalSources;
    private String consumerId;
    private final LspProjectContext project;
    private final LanguageServiceBridge languageServiceBridge;
    private final ProtocolMessageMapper protocolMessageMapper;
    private final TextDocumentService textDocumentService;
    private final WorkspaceService workspaceService;
    private volatile LanguageClient client;
    private volatile boolean shutdownRequested;
    private boolean diagnosticAnalysisNegotiated;

    @Override
    public CompletableFuture<com.google.gson.JsonObject> documentAnalysis(
            DiagnosticAnalysisRequest request) {
        if (!diagnosticAnalysisNegotiated
                || !(textDocumentService instanceof PrometeuTextDocumentService service))
            return CompletableFuture.failedFuture(
                    new org.eclipse.lsp4j.jsonrpc.ResponseErrorException(
                            new org.eclipse.lsp4j.jsonrpc.messages.ResponseError(
                                    -32601,
                                    "Diagnostic analysis capability was not negotiated",
                                    null)));
        return service.documentAnalysis(request)
                .thenApply(value -> new com.google.gson.Gson().toJsonTree(value).getAsJsonObject());
    }

    public PrometeuLanguageServer(
            final LspProjectContext project, final CompilerLanguageServiceBridge compilerBridge) {
        this(project, compilerBridge, new Lsp4jProtocolMessageMapper(), null, null);
    }

    public PrometeuLanguageServer(
            final LspProjectContext project,
            final CompilerLanguageServiceBridge bridge,
            final p.studio.lsp.services.compiler.ExternalSourceRegistry registry) {
        this(project, bridge);
        this.externalSources = registry;
    }

    public void disconnected() {
        if (externalSources != null && consumerId != null) externalSources.disconnect(consumerId);
        if (textDocumentService instanceof PrometeuTextDocumentService service)
            service.clearAnalyses();
    }

    private void requireConsumer(Request request) {
        if (consumerId == null || request == null || !consumerId.equals(request.consumerId()))
            throw p.studio.lsp.services.compiler.ExternalSourceRegistry.unavailable();
    }

    private <T> CompletableFuture<T> external(
            Request request, java.util.function.Supplier<T> operation) {
        try {
            requireConsumer(request);
            return CompletableFuture.completedFuture(operation.get());
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(
                    new org.eclipse.lsp4j.jsonrpc.ResponseErrorException(
                            new org.eclipse.lsp4j.jsonrpc.messages.ResponseError(
                                    org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
                                            .InvalidRequest,
                                    failure.getMessage(),
                                    null)));
        }
    }

    @Override
    public CompletableFuture<Void> openAnimationOrigin(AnimationOriginRequest request) {
        return external(
                new Request(request.consumerId(), request.uri()),
                () -> {
                    ((CompilerLanguageServiceBridge) languageServiceBridge)
                            .openAnimationOrigin(
                                    project,
                                    request.uri(),
                                    request.offset(),
                                    externalSources,
                                    consumerId);
                    return null;
                });
    }

    @Override
    public CompletableFuture<p.studio.lsp.services.compiler.ExternalSourceRegistry.Content>
            readExternalSource(Request request) {
        return external(request, () -> externalSources.read(consumerId, request.uri()));
    }

    @Override
    public CompletableFuture<p.studio.lsp.services.compiler.ExternalSourceRegistry.Content>
            retainExternalSource(Request request) {
        return external(request, () -> externalSources.retain(consumerId, request.uri()));
    }

    @Override
    public CompletableFuture<Void> releaseExternalSource(Request request) {
        return external(
                request,
                () -> {
                    externalSources.release(consumerId, request.uri());
                    return null;
                });
    }

    @Override
    public CompletableFuture<p.studio.lsp.services.compiler.ExternalSourceRegistry.Content>
            revalidateExternalSource(Request request) {
        return external(
                request,
                () ->
                        externalSources.revalidate(
                                consumerId,
                                request.uri(),
                                path ->
                                        ((CompilerLanguageServiceBridge) languageServiceBridge)
                                                .currentSource(project, path)));
    }

    PrometeuLanguageServer(
            final LspProjectContext project,
            final LanguageServiceBridge languageServiceBridge,
            final ProtocolMessageMapper protocolMessageMapper,
            final TextDocumentService textDocumentService,
            final WorkspaceService workspaceService) {
        this.project = Objects.requireNonNull(project, "project");
        this.languageServiceBridge =
                Objects.requireNonNull(languageServiceBridge, "languageServiceBridge");
        this.protocolMessageMapper =
                Objects.requireNonNull(protocolMessageMapper, "protocolMessageMapper");
        this.textDocumentService =
                textDocumentService != null
                        ? textDocumentService
                        : new PrometeuTextDocumentService(
                                project, languageServiceBridge, protocolMessageMapper);
        this.workspaceService =
                workspaceService != null
                        ? workspaceService
                        : new PrometeuWorkspaceService(
                                project, languageServiceBridge, protocolMessageMapper);
    }

    @Override
    public void connect(final LanguageClient client) {
        this.client = client;
        if (textDocumentService instanceof PrometeuTextDocumentService service) {
            service.connect(client);
        }
    }

    @Override
    public CompletableFuture<InitializeResult> initialize(final InitializeParams params) {
        try {
            ProjectConnectionValidator.validateProjectBinding(project, params);
        } catch (RuntimeException runtimeException) {
            final LanguageClient currentClient = client;
            if (currentClient != null) {
                currentClient.logMessage(
                        protocolMessageMapper.mapErrorMessage(
                                "Failed to initialize Prometeu Studio LSP for project "
                                        + project.projectKey()
                                        + ": "
                                        + runtimeException.getMessage()));
            }
            return CompletableFuture.failedFuture(runtimeException);
        }
        final var result =
                protocolMessageMapper.mapInitializeResult(
                        languageServiceBridge.describeServer(project));
        final var gson = new com.google.gson.Gson();
        final var capability =
                gson.toJsonTree(
                        params.getCapabilities() == null
                                ? null
                                : params.getCapabilities().getExperimental());
        if (languageServiceBridge instanceof CompilerLanguageServiceBridge
                && capability.isJsonObject()
                && capability.getAsJsonObject().has("prometeuDiagnosticAnalysis")
                && capability.getAsJsonObject().get("prometeuDiagnosticAnalysis").isJsonObject()
                && new com.google.gson.JsonPrimitive(1)
                        .equals(
                                capability
                                        .getAsJsonObject()
                                        .getAsJsonObject("prometeuDiagnosticAnalysis")
                                        .get("version"))) {
            diagnosticAnalysisNegotiated = true;
            var experimental = gson.toJsonTree(result.getCapabilities().getExperimental());
            var values =
                    experimental.isJsonObject()
                            ? experimental.getAsJsonObject()
                            : new com.google.gson.JsonObject();
            values.add(
                    "prometeuDiagnosticAnalysis",
                    gson.toJsonTree(
                            java.util.Map.of(
                                    "version",
                                    1,
                                    "method",
                                    "prometeu/documentAnalysis",
                                    "diagnosticDataVersion",
                                    1)));
            result.getCapabilities().setExperimental(values);
        }
        if (externalSources != null
                && languageServiceBridge instanceof CompilerLanguageServiceBridge bridge
                && bridge.supportsExternalSources(project)
                && capability.isJsonObject()
                && capability.getAsJsonObject().has("prometeuExternalSources")
                && capability.getAsJsonObject().get("prometeuExternalSources").getAsBoolean()) {
            final var rawOptions = gson.toJsonTree(params.getInitializationOptions());
            final var options =
                    rawOptions.isJsonObject()
                            ? rawOptions.getAsJsonObject()
                            : new com.google.gson.JsonObject();
            final String previous =
                    options.has("prometeuExternalConsumerId")
                            ? options.get("prometeuExternalConsumerId").getAsString()
                            : null;
            final boolean persistent =
                    options.has("prometeuExternalPersistentConsumer")
                            && options.get("prometeuExternalPersistentConsumer").getAsBoolean();
            consumerId = externalSources.connect(previous, persistent);
            final var experimental =
                    gson.toJsonTree(result.getCapabilities().getExperimental()).getAsJsonObject();
            experimental.addProperty("prometeuExternalSources", true);
            experimental.addProperty("prometeuExternalConsumerId", consumerId);
            result.getCapabilities().setExperimental(experimental);
            ((PrometeuTextDocumentService) textDocumentService)
                    .externalSources(externalSources, consumerId);
        }
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public void initialized(final InitializedParams params) {
        final LanguageClient currentClient = client;
        if (currentClient == null) {
            return;
        }
        currentClient.logMessage(
                protocolMessageMapper.mapInfoMessage(
                        "Prometeu Studio LSP connected for project " + project.projectKey()));
    }

    @Override
    public CompletableFuture<Object> shutdown() {
        shutdownRequested = true;
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void exit() {
        if (!shutdownRequested) {
            final LanguageClient currentClient = client;
            if (currentClient != null) {
                currentClient.logMessage(
                        protocolMessageMapper.mapWarningMessage(
                                "Prometeu Studio LSP received exit before shutdown"));
            }
        }
    }

    @Override
    public TextDocumentService getTextDocumentService() {
        return textDocumentService;
    }

    @Override
    public WorkspaceService getWorkspaceService() {
        return workspaceService;
    }
}
