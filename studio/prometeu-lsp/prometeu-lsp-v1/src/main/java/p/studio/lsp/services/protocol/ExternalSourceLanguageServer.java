package p.studio.lsp.services.protocol;

import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;
import org.eclipse.lsp4j.services.LanguageServer;
import p.studio.lsp.services.compiler.ExternalSourceRegistry.Content;

public interface ExternalSourceLanguageServer extends LanguageServer {
    record Request(String consumerId, String uri) {}

    record AnimationOriginRequest(String consumerId, String uri, int offset) {}

    record DiagnosticAnalysisRequest(
            org.eclipse.lsp4j.VersionedTextDocumentIdentifier textDocument, String contentSha256) {}

    @JsonRequest("prometeu/documentAnalysis")
    default CompletableFuture<com.google.gson.JsonObject> documentAnalysis(
            DiagnosticAnalysisRequest request) {
        return CompletableFuture.failedFuture(
                new org.eclipse.lsp4j.jsonrpc.ResponseErrorException(
                        new org.eclipse.lsp4j.jsonrpc.messages.ResponseError(
                                -32601, "Analysis details unavailable", null)));
    }

    @JsonRequest("prometeu/openAnimationOrigin")
    CompletableFuture<Void> openAnimationOrigin(AnimationOriginRequest request);

    @JsonRequest("prometeu/readExternalSource")
    CompletableFuture<Content> readExternalSource(Request request);

    @JsonRequest("prometeu/retainExternalSource")
    CompletableFuture<Content> retainExternalSource(Request request);

    @JsonRequest("prometeu/releaseExternalSource")
    CompletableFuture<Void> releaseExternalSource(Request request);

    @JsonRequest("prometeu/revalidateExternalSource")
    CompletableFuture<Content> revalidateExternalSource(Request request);
}
