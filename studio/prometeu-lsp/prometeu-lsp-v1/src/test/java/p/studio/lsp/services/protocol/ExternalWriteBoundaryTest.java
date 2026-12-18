package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.Lsp4jProtocolMessageMapper;

class ExternalWriteBoundaryTest {
    @Test
    void documentFormattingUsesClientTabsOrSpacesAndKeepsTheLegacyDefault(@TempDir Path temporary)
            throws Exception {
        Path root = temporary.toRealPath();
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"app\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        Path src = Files.createDirectory(root.resolve("src"));
        String saved = "fn main() -> int { return 0; }\n[Frame] fn frame() -> void {}\n";
        String uri = Files.writeString(src.resolve("main.pbs"), saved).toUri().toString();
        Files.writeString(
                src.resolve("mod.barrel"), "pub fn main() -> int;\npub fn frame() -> void;\n");
        var service =
                new PrometeuTextDocumentService(
                        new LspProjectContext("test", "pbs", root),
                        new CompilerLanguageServiceBridge(),
                        new Lsp4jProtocolMessageMapper());
        String draft = saved.replace("{ return 0; }", "{\r\nreturn 0;\r\n}");
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "pbs", 1, draft)));
        var id = new TextDocumentIdentifier(uri);
        var partial = new FormattingOptions();
        partial.setTabSize(8);
        for (var options :
                List.of(
                        new FormattingOptions(2, true),
                        new FormattingOptions(8, false),
                        partial,
                        new FormattingOptions(0, false))) {
            var edits = service.formatting(new DocumentFormattingParams(id, options)).join();
            String prefix =
                    options == partial || options.getTabSize() == 0
                            ? "    "
                            : options.isInsertSpaces() ? "  " : "\t";
            assertEquals(1, edits.size());
            assertEquals(
                    draft.replace("return 0;", prefix + "return 0;"),
                    edits.getFirst().getNewText());
            assertEquals(new Position(0, 0), edits.getFirst().getRange().getStart());
            assertEquals(new Position(4, 0), edits.getFirst().getRange().getEnd());
        }
        assertEquals(saved, Files.readString(src.resolve("main.pbs")));
    }

    @Test
    void externalEditsAreRefusedEvenWithoutARegisteredConsumer() {
        final var service =
                new PrometeuTextDocumentService(
                        new LspProjectContext("test", "pbs", Path.of(".")),
                        new CompilerLanguageServiceBridge(),
                        new Lsp4jProtocolMessageMapper());
        final String uri = "prometeu-source://session/revision/main.pbs";
        final var id = new TextDocumentIdentifier(uri);
        final var versioned = new VersionedTextDocumentIdentifier(uri, 2);
        final var position = new Position(0, 0);
        final List<Executable> attempts =
                List.of(
                        () ->
                                service.didChange(
                                        new DidChangeTextDocumentParams(
                                                versioned,
                                                List.of(
                                                        new TextDocumentContentChangeEvent(
                                                                "changed")))),
                        () -> service.didSave(new DidSaveTextDocumentParams(id)),
                        () ->
                                service.formatting(
                                        new DocumentFormattingParams(
                                                id, new FormattingOptions(4, true))),
                        () -> service.rename(new RenameParams(id, position, "changed")),
                        () -> service.prepareRename(new PrepareRenameParams(id, position)),
                        () ->
                                service.codeAction(
                                        new CodeActionParams(
                                                id,
                                                new Range(position, position),
                                                new CodeActionContext(List.of()))));
        for (var attempt : attempts)
            assertEquals(
                    -32010,
                    assertThrows(ResponseErrorException.class, attempt)
                            .getResponseError()
                            .getCode());
        assertTrue(
                service.references(new ReferenceParams(id, position, new ReferenceContext(true)))
                        .join()
                        .isEmpty());
        assertTrue(service.documentLink(new DocumentLinkParams(id)).join().isEmpty());
        assertTrue(
                service.prepareCallHierarchy(new CallHierarchyPrepareParams(id, position))
                        .join()
                        .isEmpty());
    }
}
