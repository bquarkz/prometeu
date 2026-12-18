package p.packer.services;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.packer.messages.*;

class PackerFilePublicationTest {
    @TempDir Path root;
    PackerProjectWriteCoordinator lane = new PackerProjectWriteCoordinator();

    @AfterEach
    void close() {
        lane.close();
    }

    PackerProjectContext project() {
        return new PackerProjectContext("publication", root);
    }

    byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void committedCrashStateRecoversBeforeFirstReaderAndUncommittedStageDoesNotPublish()
            throws Exception {
        Files.writeString(root.resolve("a"), "old");
        Files.writeString(root.resolve("b"), "old");
        String id = UUID.randomUUID().toString();
        Path dir = Files.createDirectories(root.resolve(".studio/asset-transactions/" + id));
        Files.write(dir.resolve("object-0"), bytes("new"));
        Files.write(dir.resolve("object-1"), bytes("new"));
        var manifest =
                new PackerFilePublication.Journal(
                        List.of(
                                new PackerFilePublication.File(
                                        "a",
                                        PackerFilePublication.hash(bytes("old")),
                                        PackerFilePublication.hash(bytes("new")),
                                        "object-0"),
                                new PackerFilePublication.File(
                                        "b",
                                        PackerFilePublication.hash(bytes("old")),
                                        PackerFilePublication.hash(bytes("new")),
                                        "object-1")));
        new ObjectMapper().writeValue(dir.resolve("manifest.json").toFile(), manifest);
        assertEquals(
                List.of("old", "old"),
                lane.execute(
                        project(),
                        () ->
                                List.of(
                                        Files.readString(root.resolve("a")),
                                        Files.readString(root.resolve("b")))));
        Files.write(dir.resolve("commit"), new byte[] {1});
        Files.writeString(
                root.resolve("a"),
                "new"); // Simulated death halfway through a committed publication.
        lane.close();
        lane = new PackerProjectWriteCoordinator();
        assertEquals(
                List.of("new", "new"),
                lane.execute(
                        project(),
                        () ->
                                List.of(
                                        Files.readString(root.resolve("a")),
                                        Files.readString(root.resolve("b")))));
        assertTrue(Files.exists(dir.resolve("done")));
        assertTrue(Files.exists(dir.resolve("recovered")));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void committedRenameRecoversBeforeMoveAfterMoveAndAfterManifestEdit(int appliedSteps)
            throws Exception {
        Path source = Files.createDirectories(root.resolve("assets/old"));
        Path target = source.resolveSibling("next");
        Files.writeString(source.resolve("asset.json"), "manifest");
        Files.writeString(source.resolve("tile.png"), "pixels");
        Files.writeString(source.resolve("asset-details.studio.json"), "old");
        var rename =
                new PublishWorkspaceFilesRequest.BankRename(
                        "assets/old", "assets/next", PackerFilePublication.hash(bytes("manifest")));
        var details =
                new PackerFilePublication.File(
                        "assets/next/asset-details.studio.json",
                        PackerFilePublication.hash(bytes("old")),
                        PackerFilePublication.hash(bytes("next")),
                        "object-0");
        var dir =
                Files.createDirectories(
                        root.resolve(".studio/asset-transactions/" + UUID.randomUUID()));
        new ObjectMapper()
                .writeValue(
                        dir.resolve("manifest.json").toFile(),
                        new PackerFilePublication.Journal(
                                List.of(
                                        new PackerFilePublication.File(
                                                "assets/next/asset.json",
                                                rename.manifestSha256(),
                                                PackerFilePublication.hash(
                                                        bytes("manifest with preload")),
                                                "object-1"),
                                        details),
                                rename));
        Files.writeString(dir.resolve("object-0"), "next");
        Files.write(dir.resolve("commit"), new byte[] {1});
        Files.writeString(dir.resolve("object-1"), "manifest with preload");
        if (appliedSteps >= 1) Files.move(source, target);
        if (appliedSteps >= 2)
            Files.writeString(target.resolve("asset.json"), "manifest with preload");

        for (int attempt = 0; attempt < 2; attempt++) {
            lane.execute(
                    project(),
                    () -> {
                        assertFalse(Files.exists(source));
                        assertEquals(
                                "next",
                                Files.readString(target.resolve("asset-details.studio.json")));
                        assertEquals("pixels", Files.readString(target.resolve("tile.png")));
                        assertEquals(
                                "manifest with preload",
                                Files.readString(target.resolve("asset.json")));
                        return null;
                    });
        }
        assertTrue(Files.exists(dir.resolve("recovered")));
        assertTrue(Files.exists(dir.resolve("done")));
    }

    @Test
    void staleInputRejectsWholePublicationBeforeCommitAndValidPublicationFlushesAllFiles()
            throws Exception {
        Files.writeString(root.resolve("a"), "old");
        Files.writeString(root.resolve("b"), "external");
        var edits =
                List.of(
                        new PublishWorkspaceFilesRequest.Edit(
                                "a", PackerFilePublication.hash(bytes("old")), bytes("new")),
                        new PublishWorkspaceFilesRequest.Edit(
                                "b", PackerFilePublication.hash(bytes("old")), bytes("new")));
        String failed = UUID.randomUUID().toString();
        assertThrows(
                IllegalStateException.class,
                () ->
                        lane.execute(
                                project(),
                                () -> {
                                    PackerFilePublication.publish(
                                            new PublishWorkspaceFilesRequest(
                                                    project(), failed, edits));
                                    return null;
                                }));
        assertEquals("old", Files.readString(root.resolve("a")));
        assertEquals("external", Files.readString(root.resolve("b")));
        assertFalse(Files.exists(root.resolve(".studio/asset-transactions/" + failed + "/commit")));
        Files.writeString(root.resolve("b"), "old");
        String applied = UUID.randomUUID().toString();
        lane.execute(
                project(),
                () -> {
                    PackerFilePublication.publish(
                            new PublishWorkspaceFilesRequest(project(), applied, edits));
                    return null;
                });
        assertEquals("new", Files.readString(root.resolve("a")));
        assertEquals("new", Files.readString(root.resolve("b")));
        assertTrue(Files.exists(root.resolve(".studio/asset-transactions/" + applied + "/done")));
    }

    @Test
    void sharedReadersCannotSeeAPublisherHalfwayThroughItsProjectLane() throws Exception {
        Files.writeString(root.resolve("a"), "old");
        Files.writeString(root.resolve("b"), "old");
        var halfway = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var publishing =
                lane.submit(
                        project(),
                        () -> {
                            Files.writeString(root.resolve("a"), "new");
                            halfway.countDown();
                            assertTrue(finish.await(5, TimeUnit.SECONDS));
                            Files.writeString(root.resolve("b"), "new");
                            return null;
                        });
        assertTrue(halfway.await(5, TimeUnit.SECONDS));
        var reading =
                lane.submit(
                        project(),
                        () ->
                                List.of(
                                        Files.readString(root.resolve("a")),
                                        Files.readString(root.resolve("b"))));
        assertFalse(reading.isDone());
        finish.countDown();
        publishing.get(5, TimeUnit.SECONDS);
        assertEquals(List.of("new", "new"), reading.get(5, TimeUnit.SECONDS));
    }

    @Test
    void reentrantLaneDoesNotDeadlockAndPublicationRejectsSymlinkEscape() throws Exception {
        assertEquals(
                "inside", lane.execute(project(), () -> lane.execute(project(), () -> "inside")));
        Files.createSymbolicLink(root.resolve("escape"), root.getParent());
        var edit = new PublishWorkspaceFilesRequest.Edit("escape/forbidden", null, bytes("unsafe"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        lane.execute(
                                project(),
                                () -> {
                                    PackerFilePublication.publish(
                                            new PublishWorkspaceFilesRequest(
                                                    project(),
                                                    UUID.randomUUID().toString(),
                                                    List.of(edit)));
                                    return null;
                                }));
    }
}
