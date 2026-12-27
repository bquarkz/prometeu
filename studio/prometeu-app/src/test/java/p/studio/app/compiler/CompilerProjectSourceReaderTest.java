package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.api.project.ProjectSourceReader.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.Position;
import p.studio.api.session.ViewPresentation;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.models.FrontendSemanticTokenProvider;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;

class CompilerProjectSourceReaderTest {
    private static final String MANIFEST =
            """
            {"name":"Fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
            """;
    private static final int VIEWER_LIMIT = 4 * 1024 * 1024;

    @TempDir Path root;

    @Test
    void enumeratesDependencySymbolsWithTheSameReadOnlyIdentityUsedForOpening() throws IOException {
        var manifest =
                MANIFEST.replace("\"version\":\"1\"", "\"version\":\"1.0.0\",\"stdlib\":\"1\"");
        write(
                "prometeu.json",
                manifest.replace(
                        "\"manifest_version\":2",
                        "\"manifest_version\":2,\"dependencies\":[{\"path\":\"src/lib\"}]"));
        write(".workspace/repos/registry.json", "{}");
        write("src/main.pbs", "fn main() {}\n");
        write("src/lib/prometeu.json", manifest.replace("Fixture", "Library"));
        var member = write("src/lib/src/api.pbs", "pub fn api() {}\n");
        var helper = write("src/lib/support/helper.pbs", "fn helper() {}\n");
        var helperRequest = new SolutionSource(DocumentRef.forPath(helper.toRealPath()).value());
        var request = new SolutionSource(DocumentRef.forPath(member.toRealPath()).value());
        var service = new CompilerProjectSourceReader(reference("pbs"));
        assertTrue(
                new CompilerProjectSolution(reference("pbs"))
                        .scan(() -> false).occurrences().stream()
                                .anyMatch(occurrence ->
                                        occurrence.source().id().equals(request.sourceId())));
        assertEquals(
                Optional.of(Set.of(request)),
                service.dependencyMembership(Set.of(request, helperRequest), () -> false));
        assertEquals(Origin.PROJECT, snapshot(service, helperRequest).origin());
        var first = service.readDependencies(() -> false);
        assertEquals(Set.of(request), first.sources().keySet());
        var admitted = first.sources().get(request);
        assertEquals(Origin.STUDIO_MANAGED, admitted.snapshot().origin());
        assertEquals(admitted.snapshot(), snapshot(service, request));
        assertEquals("Library", admitted.coordinates().orElseThrow().owner());
        assertTrue(admitted.snapshot().revision().isPresent());
        write("src/lib/src/api.pbs", "pub fn updated() {}\n");
        assertNotEquals(first, service.readDependencies(() -> false));
        assertNotEquals(admitted.snapshot().revision(), snapshot(service, request).revision());
    }

    @Test
    void opensTheSameLocalIdentityFromFilesAndCurrentSolutionAdmission() throws IOException {
        write(
                "prometeu.json",
                """
                {"name":"Fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "testTargets":{"schemaVersion":1,"targets":[
                   {"id":"checks","entrypoint":"tests/check.pbs","sourceRoots":["tests"],
                    "supportRoots":[],"exclusions":[],"cases":[],"logTag":1}]}}
                """);
        write("src/main.pbs", "production\n");
        final var relativePath = "tests/check.pbs";
        final var testFile = write(relativePath, "test source\r\n");
        final var outsideSourceRoots = write("other/readable.pbs", "readable\n");
        final var project = reference("pbs");
        final var service = new CompilerProjectSourceReader(project);
        final var row =
                new CompilerProjectSolution(project)
                        .scan(() -> false).occurrences().stream()
                                .map(occurrence -> occurrence.source())
                                .filter(source -> source.relativePath().equals(relativePath))
                                .findFirst()
                                .orElseThrow();

        final var files = snapshot(service, new FileEntry(relativePath));
        final var solution = snapshot(service, new SolutionSource(row.id()));
        assertEquals(files, solution);
        assertEquals(Origin.PROJECT, files.origin());
        assertEquals("pbs", files.languageId());
        assertEquals("test source\r\n", files.text());
        assertEquals(LineEndings.CRLF, files.format().lineEndings());
        assertNotEquals(row.id(), files.id());

        assertEquals(
                new Problem(Issue.NOT_ADMITTED),
                service.read(new SolutionSource(relativePath), () -> false));
        final var unrelatedId = DocumentRef.forPath(outsideSourceRoots.toRealPath()).value();
        assertEquals(
                new Problem(Issue.NOT_ADMITTED),
                service.read(new SolutionSource(unrelatedId), () -> false));

        write("prometeu.json", MANIFEST);
        assertTrue(Files.isRegularFile(testFile));
        assertEquals(
                new Problem(Issue.NOT_ADMITTED),
                service.read(new SolutionSource(row.id()), () -> false));
        final var unadmitted = snapshot(service, new FileEntry(relativePath));
        assertEquals(files.id(), unadmitted.id());
        assertEquals("text", unadmitted.languageId());
    }

    @Test
    void filesRemainAvailableAsTextWhenAdmissionCannotRunAndRetainManagedOwnership()
            throws IOException {
        write("prometeu.json", "manifest currently invalid\n");
        write("README", "visible extensionless text\n");
        write("events.NDJSON", "{\"event\":1}\n{\"event\":2}\n");
        write("notes.MD", "# Notes\n");
        final var service = new CompilerProjectSourceReader(reference("pbs"));

        final var readme = snapshot(service, new FileEntry("README"));
        assertEquals("visible extensionless text\n", readme.text());
        assertEquals("text", readme.languageId());
        assertEquals(Origin.PROJECT, readme.origin());

        final var manifest = snapshot(service, new FileEntry("prometeu.json"));
        assertEquals("manifest currently invalid\n", manifest.text());
        assertEquals("json", manifest.languageId());
        assertEquals(Origin.STUDIO_MANAGED, manifest.origin());
        final var events = snapshot(service, new FileEntry("events.NDJSON"));
        assertEquals("json", events.languageId());
        assertEquals("{\"event\":1}\n{\"event\":2}\n", events.text());
        final var notes = snapshot(service, new FileEntry("notes.MD"));
        assertEquals("markdown", notes.languageId());
        assertEquals("# Notes\n", notes.text());
        assertEquals(
                new Problem(Issue.UNAVAILABLE),
                service.read(new SolutionSource("unknown"), () -> false));
        assertThrows(
                CancellationException.class,
                () -> service.read(new FileEntry("README"), () -> true));
    }

    @Test
    void preparesAdmittedSnapshotWithoutSynchronousPresentation() throws IOException {
        write("prometeu.json", MANIFEST);
        final var text =
                "\"astral 😀\" let answer = 42;\r\n"
                        + "\"\"\"alpha\rbravo\ncharlie\"\"\"\rreturn 1;\n";
        final var path = write("src/main.pbs", "\ufeff" + text);
        final var reader = new CompilerProjectSourceReader(reference("pbs"));
        final var request = new FileEntry("src/main.pbs");
        final var prepared = reader.readPrepared(request, () -> false);
        final var source = assertInstanceOf(Snapshot.class, prepared.result());
        assertEquals(snapshot(reader, request), source);
        assertEquals(text, source.text());
        assertTrue(source.format().utf8Bom());
        assertEquals(LineEndings.MIXED, source.format().lineEndings());
        assertEquals("\ufeff" + text, Files.readString(path));

        assertTrue(prepared.initial().isEmpty());
        assertTrue(
                reader.readPrepared(new FileEntry("prometeu.json"), () -> false)
                        .initial()
                        .isEmpty());
    }

    @Test
    void opensActualSdkAndCoreSourceAndBarrelWithDistinctIdentities() {
        final var project = reference("pbs");
        final var service = new CompilerProjectSourceReader(project);
        final var roots = new CompilerProjectBundledSources(project).scan(() -> false).roots();
        final var sdk = sourceRows(roots.getFirst(), "gfx");
        final var core = sourceRows(roots.getLast(), "color");
        final var sdkMain =
                service.readPrepared(new InstalledSource(sdk.getFirst().id()), () -> false);
        final var sdkExports =
                service.readPrepared(new InstalledSource(sdk.getLast().id()), () -> false);
        final var coreMain =
                service.readPrepared(new InstalledSource(core.getFirst().id()), () -> false);
        final var coreExports =
                service.readPrepared(new InstalledSource(core.getLast().id()), () -> false);
        final var sdkSource = assertInstanceOf(Snapshot.class, sdkMain.result());
        final var sdkBarrel = assertInstanceOf(Snapshot.class, sdkExports.result());
        final var coreSource = assertInstanceOf(Snapshot.class, coreMain.result());
        final var coreBarrel = assertInstanceOf(Snapshot.class, coreExports.result());

        assertEquals(Origin.SDK, sdkSource.origin());
        assertEquals(Origin.SDK, sdkBarrel.origin());
        assertEquals(Origin.CORE, coreSource.origin());
        assertEquals(Origin.CORE, coreBarrel.origin());
        assertEquals("gfx/main.pbs", sdkSource.path());
        assertEquals("color/mod.barrel", coreBarrel.path());
        assertTrue(sdkSource.text().startsWith("import { Color } from @core:color;"));
        assertTrue(sdkBarrel.text().startsWith("mod host LowGfx;"));
        assertTrue(coreSource.text().contains("Represents a packed RGBA color."));
        assertTrue(coreBarrel.text().lines().anyMatch("pub struct Color;"::equals));
        assertTrue(sdkMain.initial().isEmpty());
        assertTrue(sdkExports.initial().isEmpty());
        assertTrue(coreMain.initial().isEmpty());
        assertTrue(coreExports.initial().isEmpty());
        assertEquals(
                4L,
                Stream.of(sdkSource, sdkBarrel, coreSource, coreBarrel)
                        .map(Snapshot::id)
                        .distinct()
                        .count());
        assertEquals(
                new Problem(Issue.NOT_ADMITTED),
                service.read(new InstalledSource(sdkSource.path()), () -> false));
    }

    @Test
    void preparesOnlyAfterAnAdmittedReadWithoutInvokingPresentation() {
        final var languageId = "initial-source-fixture";
        final var opened = new AtomicInteger();
        final var closed = new AtomicInteger();
        final var initialCalls = new AtomicInteger();
        final var cancelled = new AtomicBoolean();
        final var duringInitial = new AtomicReference<Runnable>(() -> {});
        final var member =
                fixtureMember("main.fixture", new byte[] {'f', 'n'}, opened, closed, () -> {});
        final var spec =
                FrontendSpec.builder()
                        .languageId(languageId)
                        .bundledSources(
                                Optional.of((major, target, checkCancelled) ->
                                        List.of(
                                                new FrontendBundledSources.Module(
                                                        FrontendBundledSources.Family.SDK,
                                                        List.of("fixture"),
                                                        List.of(member)))))
                        .semanticPresentation(
                                FrontendRegistryService.getDefaultFrontendSpec()
                                        .getSemanticPresentation())
                        .semanticTokenProvider(
                                new FrontendSemanticTokenProvider() {
                                    @Override
                                    public List<FrontendSemanticToken> tokenize(
                                            String documentText) {
                                        throw new AssertionError(
                                                "Raw or prepared reads must not request full tokens");
                                    }

                                    @Override
                                    public List<FrontendSemanticToken> initialTokens(
                                            String documentText,
                                            int limit,
                                            Runnable checkCancelled) {
                                        initialCalls.incrementAndGet();
                                        assertEquals("fn", documentText);
                                        duringInitial.get().run();
                                        checkCancelled.run();
                                        return List.of(
                                                new FrontendSemanticToken(0, 2, "pbs-keyword"));
                                    }
                                })
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return spec;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError(
                                "Preparation must not invoke the project compiler");
                    }
                });
        try {
            final var project = reference(languageId);
            final var reader = new CompilerProjectSourceReader(project);
            final var rows =
                    sourceRows(
                            new CompilerProjectBundledSources(project)
                                    .scan(() -> false)
                                    .roots()
                                    .getFirst(),
                            "fixture");
            final var denied = reader.readPrepared(new InstalledSource("unadmitted"), () -> false);
            assertEquals(new Problem(Issue.NOT_ADMITTED), denied.result());
            assertTrue(denied.initial().isEmpty());
            final var request = installedRequest(rows, "main.fixture");
            final var raw = snapshot(reader, request);
            assertEquals(0, initialCalls.get());
            final var prepared = reader.readPrepared(request, () -> false);
            assertEquals(raw.text(), assertInstanceOf(Snapshot.class, prepared.result()).text());
            assertTrue(prepared.initial().isEmpty());
            assertEquals(2, opened.get());
            assertEquals(2, closed.get());

            duringInitial.set(() -> {
                throw new IllegalStateException("presentation unavailable");
            });
            final var fallback = reader.readPrepared(request, () -> false);
            assertEquals(raw.text(), assertInstanceOf(Snapshot.class, fallback.result()).text());
            assertTrue(fallback.initial().isEmpty());
            cancelled.set(true);
            assertThrows(
                    CancellationException.class,
                    () -> reader.readPrepared(request, cancelled::get));
            assertEquals(0, initialCalls.get());
            assertEquals(3, opened.get());
            assertEquals(3, closed.get());
        } finally {
            FrontendRegistryService.unregister(languageId);
        }
    }

    private static void assertSpan(
            ViewPresentation presentation, int line, int from, int to, String key) {
        assertTrue(
                presentation.spans().stream()
                        .anyMatch(span ->
                                span.start().equals(new Position(line, from))
                                        && span.end().equals(new Position(line, to))
                                        && span.semanticKey().equals(key)),
                () -> "Missing " + key + " at " + line + ":" + from + ".." + to);
    }

    @Test
    void onlyOpensMatchedCapabilitiesAndClosesStreamsOnSuccessFailureAndCancellation()
            throws Exception {
        final var languageId = "installed-content-fixture";
        final var opened = new AtomicInteger();
        final var closed = new AtomicInteger();
        final var cancel = new AtomicBoolean();
        final var boundary = new byte[VIEWER_LIMIT];
        Arrays.fill(boundary, (byte) 'a');
        boundary[0] = (byte) 0xef;
        boundary[1] = (byte) 0xbb;
        boundary[2] = (byte) 0xbf;
        boundary[boundary.length - 2] = '\r';
        boundary[boundary.length - 1] = '\n';
        final var tooLarge = Arrays.copyOf(boundary, VIEWER_LIMIT + 1);
        final List<FrontendBundledSources.Source> members =
                List.of(
                        new FrontendBundledSources.Source(
                                "metadata.fixture", FrontendBundledSources.Role.SOURCE),
                        fixtureMember("boundary.fixture", boundary, opened, closed, () -> {}),
                        fixtureMember("too-large.fixture", tooLarge, opened, closed, () -> {}),
                        fixtureMember(
                                "invalid.fixture",
                                new byte[] {(byte) 0xc3, 0x28},
                                opened,
                                closed,
                                () -> {}),
                        fixtureMember(
                                "cancel.fixture",
                                boundary,
                                opened,
                                closed,
                                () -> cancel.set(true)));
        final var spec =
                FrontendSpec.builder()
                        .languageId(languageId)
                        .bundledSources(
                                Optional.of((major, target, checkCancelled) ->
                                        List.of(
                                                new FrontendBundledSources.Module(
                                                        FrontendBundledSources.Family.SDK,
                                                        List.of("fixture"),
                                                        members))))
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return spec;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError(
                                "Opening installed text must not request the compiler");
                    }
                });
        try {
            final var project = reference(languageId);
            final var reader = new CompilerProjectSourceReader(project);
            final var rows =
                    sourceRows(
                            new CompilerProjectBundledSources(project)
                                    .scan(() -> false)
                                    .roots()
                                    .getFirst(),
                            "fixture");
            assertEquals(5, rows.size());
            assertEquals(0, opened.get());
            assertEquals(
                    new Problem(Issue.UNAVAILABLE),
                    reader.read(installedRequest(rows, "metadata.fixture"), () -> false));
            assertEquals(
                    new Problem(Issue.NOT_ADMITTED),
                    reader.read(new InstalledSource("fixture/boundary.fixture"), () -> false));
            assertEquals(0, opened.get());
            final var otherSelection =
                    new ProjectReference("Fixture", "1", languageId, 2, ProjectTarget.Game, root);
            assertEquals(
                    new Problem(Issue.NOT_ADMITTED),
                    new CompilerProjectSourceReader(otherSelection)
                            .read(installedRequest(rows, "boundary.fixture"), () -> false));
            assertEquals(0, opened.get());

            final var exact = snapshot(reader, installedRequest(rows, "boundary.fixture"));
            assertEquals(VIEWER_LIMIT, exact.format().byteCount());
            assertEquals(VIEWER_LIMIT - 3, exact.text().length());
            assertTrue(exact.format().utf8Bom());
            assertTrue(exact.format().finalTerminator());
            assertEquals(LineEndings.CRLF, exact.format().lineEndings());
            assertEquals(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(boundary)),
                    exact.format().sha256());
            assertEquals(
                    new Problem(Issue.TOO_LARGE),
                    reader.read(installedRequest(rows, "too-large.fixture"), () -> false));
            assertEquals(
                    new Problem(Issue.INVALID_UTF8),
                    reader.read(installedRequest(rows, "invalid.fixture"), () -> false));
            assertThrows(
                    CancellationException.class,
                    () -> reader.read(installedRequest(rows, "cancel.fixture"), cancel::get));
            assertEquals(4, opened.get());
            assertEquals(4, closed.get());
        } finally {
            FrontendRegistryService.unregister(languageId);
        }
    }

    private static FrontendBundledSources.Source fixtureMember(
            String name,
            byte[] bytes,
            AtomicInteger opened,
            AtomicInteger closed,
            Runnable onOpen) {
        return new FrontendBundledSources.Source(
                name,
                FrontendBundledSources.Role.SOURCE,
                Optional.of(() -> {
                    opened.incrementAndGet();
                    onOpen.run();
                    return new ByteArrayInputStream(bytes) {
                        @Override
                        public void close() {
                            closed.incrementAndGet();
                        }
                    };
                }));
    }

    private static List<ProjectBundledSources.Source> sourceRows(
            ProjectBundledSources.Root root, String module) {
        return root.modules().stream()
                .filter(entry -> entry.pathSegments().equals(List.of(module)))
                .findFirst()
                .orElseThrow()
                .sources();
    }

    private static InstalledSource installedRequest(
            List<ProjectBundledSources.Source> rows, String name) {
        return new InstalledSource(
                rows.stream()
                        .filter(row -> row.name().equals(name))
                        .findFirst()
                        .orElseThrow()
                        .id());
    }

    private static Snapshot snapshot(CompilerProjectSourceReader reader, Request request) {
        return assertInstanceOf(Snapshot.class, reader.read(request, () -> false));
    }

    private Path write(String relative, String text) throws IOException {
        final var path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, text);
    }

    private ProjectReference reference(String languageId) {
        return new ProjectReference("Fixture", "1", languageId, 1, ProjectTarget.Game, root);
    }
}
