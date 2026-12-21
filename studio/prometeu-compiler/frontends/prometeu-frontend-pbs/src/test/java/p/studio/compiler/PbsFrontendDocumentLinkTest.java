package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.structures.ReadOnlyList;

class PbsFrontendDocumentLinkTest {

    @TempDir Path tempDir;

    @Test
    void documentLinksUseTheAssembledPhysicalModuleFile() throws IOException {
        final Path projectRoot = tempDir.resolve("app");
        final Path sourceRoot = projectRoot.resolve("src");
        final Path sourceA = sourceRoot.resolve("a").resolve("source.pbs");
        final Path sourceB = sourceRoot.resolve("b").resolve("source.pbs");
        Files.createDirectories(sourceA.getParent());
        Files.createDirectories(sourceB.getParent());
        Files.writeString(
                sourceA,
                """
                fn target() -> int {
                  return 1;
                }
                """);
        Files.writeString(sourceA.getParent().resolve("mod.barrel"), "pub fn target() -> int;\n");
        final String caller =
                """
                import { target } from @app:a;
                import { Log } from @sdk:log;
                import { Missing } from @app:missing;

                fn caller() -> int {
                  return target();
                }
                """;
        Files.writeString(sourceB, caller);
        Files.writeString(sourceB.getParent().resolve("mod.barrel"), "pub fn caller() -> int;\n");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        register(projectId, projectRoot, sourceA, fileTable);
        register(projectId, projectRoot, sourceA.getParent().resolve("mod.barrel"), fileTable);
        final FileId callerId = register(projectId, projectRoot, sourceB, fileTable);
        register(projectId, projectRoot, sourceB.getParent().resolve("mod.barrel"), fileTable);

        final var phaseContext =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var service = new PbsFrontendLanguageService();
        final var editorialContext =
                service.prepareEditorialContext(phaseContext, callerId).orElseThrow();
        final var links =
                service.documentLinks(
                        new FrontendDocumentRequest(projectRoot, sourceB, caller),
                        editorialContext);

        assertEquals(1, links.size());
        assertEquals(sourceA.toAbsolutePath().normalize(), links.getFirst().path());
        final byte[] bytes = caller.getBytes(StandardCharsets.UTF_8);
        assertEquals(
                "@app:a",
                new String(
                        bytes,
                        links.getFirst().startOffset(),
                        links.getFirst().endOffset() - links.getFirst().startOffset(),
                        StandardCharsets.UTF_8));
        assertTrue(service.documentLinksSupported());
    }

    private static FileId register(
            final ProjectId projectId,
            final Path projectRoot,
            final Path file,
            final FileTable fileTable)
            throws IOException {
        final BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class);
        return fileTable.register(
                new SourceHandle(
                        projectId,
                        projectRoot.relativize(file),
                        file,
                        attributes.size(),
                        attributes.lastModifiedTime().toMillis(),
                        SourceProviderFactory.filesystem()));
    }
}
