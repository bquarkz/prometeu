package p.studio.lsp.services.protocol;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.WorkspaceService;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

public final class PrometeuWorkspaceService implements WorkspaceService {
    private final LspProjectContext project;
    private final LanguageServiceBridge languageServiceBridge;
    private final ProtocolMessageMapper protocolMessageMapper;

    public PrometeuWorkspaceService() {
        this(null, null, null);
    }

    public PrometeuWorkspaceService(
            final LspProjectContext project,
            final LanguageServiceBridge languageServiceBridge,
            final ProtocolMessageMapper protocolMessageMapper) {
        this.project = project;
        this.languageServiceBridge = languageServiceBridge;
        this.protocolMessageMapper = protocolMessageMapper;
    }

    @Override
    public void didChangeConfiguration(final DidChangeConfigurationParams params) {}

    @Override
    public void didChangeWatchedFiles(final DidChangeWatchedFilesParams params) {}

    @Override
    public CompletableFuture<
                    Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>>>
            symbol(final WorkspaceSymbolParams params) {
        if (project == null || languageServiceBridge == null || protocolMessageMapper == null) {
            return CompletableFuture.completedFuture(Either.forLeft(List.of()));
        }
        final String query = params == null || params.getQuery() == null ? "" : params.getQuery();
        return CompletableFuture.completedFuture(
                Either.forLeft(
                        protocolMessageMapper.mapWorkspaceSymbols(
                                languageServiceBridge.workspaceSymbols(project, query))));
    }
}
