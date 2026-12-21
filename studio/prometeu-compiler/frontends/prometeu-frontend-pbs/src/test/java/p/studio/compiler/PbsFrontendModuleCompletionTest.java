package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.AppMode;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.services.FrontendCompletionCandidate;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.structures.ReadOnlyList;

class PbsFrontendModuleCompletionTest {

    @TempDir Path tempDir;

    @Test
    void sourceSignaturesPreserveReexportedOriginsAndConcreteApplications() throws IOException {
        final Path root = tempDir.resolve("app");
        final Path src = root.resolve("src");
        final Path provider = src.resolve("provider/main.pbs");
        final Path facade = src.resolve("facade/main.pbs");
        Files.createDirectories(provider.getParent());
        Files.createDirectories(facade.getParent());
        final String providerText =
                """
                declare error Io { Failed; }
                fn load<T>(value: T, count: int) -> result<Io> T { return ok(value); }
                fn find(value: optional int) -> optional int { return value; }
                declare contract Reader<T> { fn read(key: int) -> result<Io> T; }
                declare struct Store() { fn read(key: int) -> result<Io> int { return ok(key); } }
                """;
        final String exports =
                "pub error Io; pub fn load<T>(value: T, count: int) -> result<Io> T; "
                        + "pub fn find(value: optional int) -> optional int; pub contract Reader<T>; pub struct Store;";
        Files.writeString(provider, providerText);
        Files.writeString(provider.resolveSibling("mod.barrel"), exports);
        Files.writeString(facade, "import { Io, load, find, Reader, Store } from @app:provider;");
        Files.writeString(facade.resolveSibling("mod.barrel"), exports);
        final String caller =
                """
                import { Io as Fault, load as read, find as maybe, Reader as Policy, Store } from @app:facade;
                import { stack } from @sdk:collections;
                fn use(reader: Policy<int>, store: Store, values: stack<int>) -> result<Fault> int {
                  let value = read<int>(1, 2)!;
                  let a = reader.read(3)!;
                  let b = store.read(4)!;
                  let candidate = maybe(none);
                  let sdk = values.peek();
                  return ok(value);
                }
                """;
        final Path main = Files.writeString(src.resolve("main.pbs"), caller);
        Files.writeString(
                src.resolve("mod.barrel"),
                "pub fn use(reader: Policy<int>, store: Store, values: stack<int>) -> result<Fault> int;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        final var ids = new HashMap<Path, FileId>();
        try (var paths = Files.walk(src)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList())
                ids.put(file, register(project, root, file, files));
        }
        final var phase =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        final var service = new PbsFrontendLanguageService();
        final var context = service.prepareEditorialContext(phase, ids.get(main)).orElseThrow();
        final var request = new FrontendDocumentRequest(root, main, caller);

        final int call = caller.indexOf("read<int>(1, 2)");
        final var help = service.signatureHelp(request, context, caller.indexOf("2)!"));
        assertEquals(
                "load<int>(value: int, count: int) -> result<Io> int",
                help.signatures().getFirst().label());
        assertEquals(
                List.of("value: int", "count: int"),
                help.signatures().getFirst().parameterLabels());
        assertEquals(1, help.activeParameter());
        assertEquals(
                help.signatures().getFirst().label(),
                service.hover(request, context, call + 1)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label());
        final var definition = service.definition(request, context, call + 1).getFirst();
        assertEquals(provider.toAbsolutePath(), definition.path());
        assertEquals(providerText.indexOf("fn load"), definition.startOffset());
        assertEquals(providerText, definition.source().text());
        final var completion =
                service.completion(request, context, call + 2).stream()
                        .filter(c -> c.label().equals("read"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("read(value: T, count: int) -> result<Io> T", completion.detail());
        final int fault = caller.indexOf("result<Fault>") + 7;
        assertEquals(
                provider.toAbsolutePath(),
                service.definition(request, context, fault).getFirst().path());
        assertEquals(0, service.definition(request, context, fault).getFirst().startOffset());
        for (String receiver : List.of("reader.read(3)", "store.read(4)")) {
            final int start = caller.indexOf(receiver);
            final var member =
                    service.signatureHelp(request, context, caller.indexOf('(', start) + 1);
            assertEquals(
                    "read(key: int) -> result<Io> int", member.signatures().getFirst().label());
            assertEquals(
                    provider.toAbsolutePath(),
                    service.definition(request, context, start + receiver.indexOf('.') + 1)
                            .getFirst()
                            .path());
        }
        assertEquals(
                "maybe(value: optional int) -> optional int",
                service.signatureHelp(request, context, caller.indexOf("maybe(none)") + 6)
                        .signatures()
                        .getFirst()
                        .label());
        assertEquals(
                "peek() -> optional int",
                service.signatureHelp(
                                request,
                                context,
                                caller.indexOf("values.peek()") + "values.peek(".length())
                        .signatures()
                        .getFirst()
                        .label());
    }

    @ParameterizedTest
    @ValueSource(strings = {"app", "zelda-1", "équipe-1"})
    void moduleRefCompletionListsKnownModulesAndMemberCompletionStays(String projectName)
            throws IOException {
        final Path projectRoot = tempDir.resolve("app");
        final Path sourceRoot = projectRoot.resolve("src");
        final Path moduleA = sourceRoot.resolve("a").resolve("source.pbs");
        final Path main = sourceRoot.resolve("main.pbs");
        Files.createDirectories(moduleA.getParent());
        Files.writeString(
                moduleA,
                """
                fn target() -> int {
                  return 1;
                }
                """);
        Files.writeString(moduleA.getParent().resolve("mod.barrel"), "pub fn target() -> int;\n");
        final String caller =
                """
                import { Log } from @sdk:log;
                import { target } from @%s:a;

                declare struct Vec() {
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn frame(vec: Vec) -> void {
                  vec.blend(1, 2);
                }
                """
                        .formatted(PbsSourceNames.project(projectName));
        Files.writeString(main, caller);
        Files.writeString(
                sourceRoot.resolve("mod.barrel"),
                """
                pub struct Vec();
                pub fn frame(vec: Vec) -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final ProjectId projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name(projectName)
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        register(projectId, projectRoot, moduleA, fileTable);
        register(projectId, projectRoot, moduleA.getParent().resolve("mod.barrel"), fileTable);
        final FileId mainId = register(projectId, projectRoot, main, fileTable);
        register(projectId, projectRoot, sourceRoot.resolve("mod.barrel"), fileTable);

        final var phaseContext =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var service = new PbsFrontendLanguageService();
        final var editorialContext =
                service.prepareEditorialContext(phaseContext, mainId).orElseThrow();
        final var request = new FrontendDocumentRequest(projectRoot, main, caller);

        final var moduleCompletion =
                service.completion(request, editorialContext, byteOffset(caller, "@sdk:log"));
        assertTrue(labels(moduleCompletion).contains("@sdk:log"));
        assertTrue(
                labels(moduleCompletion)
                        .contains("@" + PbsSourceNames.project(projectName) + ":a"));
        assertTrue(
                moduleCompletion.stream()
                        .allMatch(candidate -> candidate.kind() == FrontendSymbolKind.MODULE));

        final int afterDot = caller.indexOf("vec.") + "vec.".length();
        final var memberCompletion =
                service.completion(
                        request,
                        editorialContext,
                        caller.substring(0, afterDot).getBytes(StandardCharsets.UTF_8).length);
        assertTrue(labels(memberCompletion).contains("blend"), labels(memberCompletion).toString());
        assertFalse(labels(memberCompletion).contains("@sdk:log"));
    }

    private static List<String> labels(final List<FrontendCompletionCandidate> candidates) {
        return candidates.stream().map(FrontendCompletionCandidate::label).toList();
    }

    private static int byteOffset(final String source, final String marker) {
        final int index = source.indexOf(marker);
        if (index < 0) {
            throw new IllegalArgumentException(marker);
        }
        return source.substring(0, index + 1).getBytes(StandardCharsets.UTF_8).length;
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
