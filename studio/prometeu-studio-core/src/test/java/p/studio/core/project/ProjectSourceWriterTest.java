package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.session.ProjectDocuments.SaveStatus;

final class ProjectSourceWriterTest {
    @TempDir Path temporary;
    private static final String NAME = "main.pbs";
    private Path root;
    private Path source;

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createDirectory(temporary.resolve("project")).toRealPath();
        try (var filesystemRoot = Files.newDirectoryStream(root.getRoot())) {
            assumeTrue(filesystemRoot instanceof SecureDirectoryStream<?>);
        }
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("unix"));
        source = Files.writeString(root.resolve(NAME), "before\n");
    }

    @Test
    void postPublicationFailureReportsExactPossibleWriteAndOldBaselineCannotBeRetried()
            throws Exception {
        final var injection = new AtomicBoolean(true);
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> {
                            if (injection.getAndSet(false))
                                throw new IOException("injected directory synchronization failure");
                        },
                        (path, key, inode, cancelled) ->
                                new SourceFileMetadata.Observation(Optional.empty()));
        final var original = files.observeForEdit(NAME, "pbs", () -> false);
        final var failure =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () ->
                                files.write(
                                        original,
                                        "possibly written\n",
                                        original.snapshot().format(),
                                        () -> false));
        assertEquals(SaveStatus.UNCERTAIN, failure.status());
        assertEquals("possibly written\n", Files.readString(source));
        final var observed = files.observeForEdit(NAME, "pbs", () -> false);
        assertTrue(failure.publication().matches(observed));
        assertFalse(ProjectSourceFileReader.sameBaseline(original, observed));

        final var stale =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () ->
                                files.write(
                                        original,
                                        "stale\n",
                                        original.snapshot().format(),
                                        () -> false));
        assertEquals(SaveStatus.CONFLICT, stale.status());
        final var recovered =
                files.write(observed, "recovered\n", observed.snapshot().format(), () -> false);
        assertEquals("recovered\n", recovered.snapshot().text());
        assertEquals("recovered\n", Files.readString(source));
        assertOnlyOriginalName();
    }

    @Test
    void unsupportedNativeInspectionAndDifferentStageProvenanceFailClosed() throws Exception {
        final var unavailable =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected publication"),
                        (path, key, inode, cancelled) -> {
                            throw new SourceFileMetadata.Unavailable(
                                    "native inspection unavailable");
                        });
        final var missing =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> unavailable.observeForEdit(NAME, "pbs", () -> false));
        assertEquals(SaveStatus.UNSUPPORTED, missing.status());

        final var examinedEmptyStage = new AtomicBoolean();
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected publication"),
                        (path, key, inode, cancelled) -> {
                            if (path.equals(source))
                                return new SourceFileMetadata.Observation(Optional.of("AA"));
                            assertEquals(0, Files.size(path));
                            examinedEmptyStage.set(true);
                            return new SourceFileMetadata.Observation(Optional.of("BB"));
                        });
        final var baseline = files.observeForEdit(NAME, "pbs", () -> false);
        final var rejected =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () ->
                                files.write(
                                        baseline,
                                        "never staged\n",
                                        baseline.snapshot().format(),
                                        () -> false));
        assertEquals(SaveStatus.UNSUPPORTED, rejected.status());
        assertTrue(examinedEmptyStage.get());
        assertEquals("before\n", Files.readString(source));
        assertOnlyOriginalName();
    }

    @Test
    void nativeDarwinPreservesRepresentableMetadataAndRefusesAclEvenWhenXattrMasksMarker()
            throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var files = new ProjectSourceFileReader(root);
        final var baseline = files.observeForEdit(NAME, "pbs", () -> false);
        assertEquals(
                "written\n",
                files.write(baseline, "written\n", baseline.snapshot().format(), () -> false)
                        .snapshot()
                        .text());

        nativeCommand("/usr/bin/xattr", "-w", "fixture.custom", "metadata", source.toString());
        assertEquals(
                SaveStatus.UNSUPPORTED,
                assertThrows(
                                ProjectSourceFileReader.WriteFailure.class,
                                () -> files.observeForEdit(NAME, "pbs", () -> false))
                        .status());
        nativeCommand("/usr/bin/xattr", "-d", "fixture.custom", source.toString());
        nativeCommand("/bin/chmod", "+a", "everyone allow read", source.toString());
        assertEquals(
                SaveStatus.UNSUPPORTED,
                assertThrows(
                                ProjectSourceFileReader.WriteFailure.class,
                                () -> files.observeForEdit(NAME, "pbs", () -> false))
                        .status());
        assertEquals("written\n", Files.readString(source));
        assertOnlyOriginalName();
    }

    @Test
    void nativeDarwinRejectsAclInheritedByTheEmptyStage() throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var files = new ProjectSourceFileReader(root);
        final var original = files.observeForEdit(NAME, "pbs", () -> false);
        nativeCommand(
                "/bin/chmod", "+a", "everyone allow read,write,file_inherit", root.toString());
        final var failure =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () ->
                                files.write(
                                        original,
                                        "could not stage\n",
                                        original.snapshot().format(),
                                        () -> false));
        assertEquals(SaveStatus.UNSUPPORTED, failure.status());
        assertEquals("before\n", Files.readString(source));
        assertOnlyOriginalName();
    }

    @Test
    void exclusiveCreationRejectsACompetitorThatArrivesAfterStaging() throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var target = root.resolve("new.pbs");
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected publication"),
                        (stage, key, inode, cancelled) -> {
                            assertEquals("draft\n", Files.readString(stage));
                            Files.writeString(target, "new external file\n");
                            return new SourceFileMetadata.Observation(Optional.empty());
                        });
        final var failure =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> files.create("new.pbs", "draft\n", () -> false));
        assertEquals(SaveStatus.CONFLICT, failure.status());
        assertNull(failure.publication());
        assertEquals("new external file\n", Files.readString(target));
        try (var children = Files.list(root)) {
            assertEquals(
                    List.of("main.pbs", "new.pbs"),
                    children.map(Path::getFileName).map(Path::toString).sorted().toList());
        }
    }

    @Test
    void exclusiveCreationRefusesAParentReplacedAfterStaging() throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var parent = Files.createDirectory(root.resolve("src"));
        final var displaced = temporary.resolve("displaced");
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected publication"),
                        (stage, key, inode, cancelled) -> {
                            Files.move(parent, displaced);
                            Files.createDirectory(parent);
                            return new SourceFileMetadata.Observation(Optional.empty());
                        });
        assertThrows(IOException.class, () -> files.create("src/new.pbs", "draft\n", () -> false));
        for (final var directory : List.of(parent, displaced)) {
            try (var children = Files.list(directory)) {
                assertEquals(List.of(), children.toList());
            }
        }
    }

    @Test
    void exclusiveCreationReconcilesOnlyTheExactPublishedFileAfterDirectorySyncFailure()
            throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var target = root.resolve("new.pbs");
        final var failSync = new AtomicBoolean(true);
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> {
                            if (failSync.getAndSet(false))
                                throw new IOException("injected first publication sync failure");
                        },
                        (stage, key, inode, cancelled) ->
                                new SourceFileMetadata.Observation(Optional.empty()));
        final var failure =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> files.create("new.pbs", "published\n", () -> false));
        assertEquals(SaveStatus.UNCERTAIN, failure.status());
        assertEquals("published\n", Files.readString(target));
        final var publication = failure.publication();
        final var reconciled = files.reconcileCreated("new.pbs", "pbs", publication, () -> false);
        assertTrue(publication.matches(reconciled));
        assertEquals("pbs", reconciled.snapshot().languageId());

        Files.move(target, root.resolve("displaced.pbs"));
        Files.writeString(target, "published\n");
        final var rejected =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> files.reconcileCreated("new.pbs", "pbs", publication, () -> false));
        assertEquals(SaveStatus.UNCERTAIN, rejected.status());
    }

    @Test
    void exclusiveCreationRejectsNestedManagedAndLinkedPathsBeforePublication() throws Exception {
        final var nested = Files.createDirectory(root.resolve("nested"));
        Files.writeString(nested.resolve("prometeu.json"), "{}");
        final var outside = Files.createDirectory(temporary.resolve("outside"));
        final var victim = Files.writeString(outside.resolve("existing.pbs"), "outside");
        Files.createSymbolicLink(root.resolve("alias"), outside);
        Files.createSymbolicLink(root.resolve("leaf.pbs"), victim);
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected publication"),
                        (stage, key, inode, cancelled) -> fail("unexpected staging"));
        for (final var destination :
                List.of(
                        "assets/new.pbs",
                        "prometeu.json",
                        "nested/new.pbs",
                        "new.tmp",
                        "alias/new.pbs",
                        "leaf.pbs")) {
            assertThrows(
                    IOException.class,
                    () -> files.create(destination, "draft", () -> false),
                    destination);
        }
        try (var children = Files.list(nested)) {
            assertEquals(List.of(nested.resolve("prometeu.json")), children.toList());
        }
        try (var children = Files.list(outside)) {
            assertEquals(List.of(victim), children.toList());
        }
        assertEquals("outside", Files.readString(victim));
    }

    @Test
    void deletionFailsClosedWhenOriginalMetadataCannotBeReproduced() throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> fail("unexpected sync"),
                        (path, key, inode, cancelled) ->
                                new SourceFileMetadata.Observation(
                                        Optional.of(path.equals(source) ? "AA" : "BB")));
        final var original = files.observeForDelete(NAME, "pbs", () -> false);
        final var rejected =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> files.delete(original, () -> false));
        assertEquals(SaveStatus.UNSUPPORTED, rejected.status());
        assertEquals("before\n", Files.readString(source));
        assertOnlyOriginalName();
    }

    @Test
    void deletionReportsKnownRemovalWhenItsSyncFailsAndKeepsExactRestorationBytes()
            throws Exception {
        assumeTrue("Mac OS X".equals(System.getProperty("os.name")));
        final var syncs = new AtomicInteger();
        final var files =
                new ProjectSourceFileReader(
                        root,
                        (directory, dot) -> {
                            final int call = syncs.incrementAndGet();
                            if (call == 2 || call == 3)
                                throw new IOException("injected post-mutation sync failure");
                        },
                        (path, key, inode, cancelled) ->
                                new SourceFileMetadata.Observation(Optional.empty()));
        Files.writeString(source, "\ufeffbefore\r\nafter\n😀\r");
        final var originalBytes = Files.readAllBytes(source);
        final var original = files.observeForDelete(NAME, "pbs", () -> false);
        assertEquals(
                ProjectSourceFileReader.Removal.UNCERTAIN, files.delete(original, () -> false));
        assertFalse(Files.exists(source));
        assertEquals(2, syncs.get());
        final var pending =
                assertThrows(
                        ProjectSourceFileReader.WriteFailure.class,
                        () -> files.restore(original, () -> false));
        assertEquals(SaveStatus.UNCERTAIN, pending.status());
        assertArrayEquals(originalBytes, Files.readAllBytes(source));
        final var displaced = Files.move(source, root.resolve("displaced.pbs"));
        Files.writeString(source, "incoming");
        assertThrows(
                ProjectSourceFileReader.WriteFailure.class,
                () -> files.reconcileRestored(original, pending.publication(), () -> false));
        assertEquals("incoming", Files.readString(source));
        Files.delete(source);
        Files.move(displaced, source);
        files.reconcileRestored(original, pending.publication(), () -> false);
        assertArrayEquals(originalBytes, Files.readAllBytes(source));
        assertOnlyOriginalName();
    }

    private void assertOnlyOriginalName() throws IOException {
        try (var children = Files.list(root)) {
            assertEquals(List.of(source), children.toList());
        }
    }

    private static void nativeCommand(String... command) throws Exception {
        final var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            final var output =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }
}
