package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CompletionException;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;

class DiagnosticAnalysisProtocolTest {
    @TempDir Path root;

    @Test
    void retainedAnalysisNegotiatesOnceChecksRevisionAndClearsOnClose() throws Exception {
        root = root.toRealPath();
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"test\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var source = root.resolve("src/main.pbs");
        String text = "// á 😀\r\nfn main() -> int { return 1; }\n";
        Files.writeString(source, text);
        var server =
                new PrometeuLanguageServer(
                        new LspProjectContext("test", "pbs", root),
                        new CompilerLanguageServiceBridge());
        var init = new InitializeParams();
        init.setRootUri(root.toUri().toString());
        init.setCapabilities(new ClientCapabilities());
        var legacy = server.initialize(init).join();
        assertFalse(
                new Gson()
                        .toJsonTree(legacy.getCapabilities().getExperimental())
                        .toString()
                        .contains("prometeuDiagnosticAnalysis"));
        var id = new VersionedTextDocumentIdentifier(source.toUri().toString(), 1);
        String digest =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(text.getBytes(StandardCharsets.UTF_8)));
        var request = new ExternalSourceLanguageServer.DiagnosticAnalysisRequest(id, digest);
        assertCode(-32601, () -> server.documentAnalysis(request).join());
        init.getCapabilities()
                .setExperimental(Map.of("prometeuDiagnosticAnalysis", Map.of("version", 1)));
        var rich = server.initialize(init).join();
        assertTrue(
                new Gson()
                        .toJsonTree(rich.getCapabilities().getExperimental())
                        .toString()
                        .contains("prometeu/documentAnalysis"));
        assertCode(-32021, () -> server.documentAnalysis(request).join());
        server.getTextDocumentService()
                .didOpen(
                        new DidOpenTextDocumentParams(
                                new TextDocumentItem(id.getUri(), "pbs", 1, text)));
        var first = server.documentAnalysis(request).join();
        assertEquals(
                first,
                server.documentAnalysis(request).join(),
                "Request returns retained analysis identity");
        assertEquals(digest, first.getAsJsonObject("document").get("sha256").getAsString());
        var wrong = new ExternalSourceLanguageServer.DiagnosticAnalysisRequest(id, "different");
        assertCode(-32020, () -> server.documentAnalysis(wrong).join());
        var changed = new VersionedTextDocumentIdentifier(id.getUri(), 2);
        server.getTextDocumentService()
                .didChange(
                        new DidChangeTextDocumentParams(
                                changed, List.of(new TextDocumentContentChangeEvent(text))));
        assertCode(-32020, () -> server.documentAnalysis(request).join());
        var second =
                server.documentAnalysis(
                                new ExternalSourceLanguageServer.DiagnosticAnalysisRequest(
                                        changed, digest))
                        .join();
        assertNotEquals(first.get("analysisId"), second.get("analysisId"));
        server.getTextDocumentService()
                .didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(id.getUri())));
        assertCode(-32021, () -> server.documentAnalysis(request).join());
        server.disconnected();
    }

    static void assertCode(int code, Runnable work) {
        var failure = assertThrows(CompletionException.class, work::run);
        assertEquals(
                code,
                assertInstanceOf(ResponseErrorException.class, failure.getCause())
                        .getResponseError()
                        .getCode());
    }
}
