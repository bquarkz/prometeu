package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;

class TransactionalRecoveryStoreTest {
    @TempDir Path temp;

    @Test
    void reviewedResourceAcknowledgmentRevalidatesAndPreservesDrafts() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(key);
        store.save(key, token, new Draft("before", new byte[0], null, null));
        var id = store.nextResourceIntentId();
        var description = "move bank".getBytes(StandardCharsets.UTF_8);
        var effects = new AtomicInteger();
        assertFalse(
                store.publishResourceIntent(
                        id,
                        description,
                        Map.of(key, token),
                        () -> {
                            effects.incrementAndGet();
                            return Map.of(
                                    key, Optional.of(new Draft("after", new byte[0], null, null)));
                        },
                        () -> false));
        var snapshot = store.snapshot();
        assertFalse(
                store.acknowledgeReviewedResource(
                        id,
                        "resource-adopt",
                        description,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> false));
        assertEquals(1, store.fileIntents().size());
        assertTrue(
                store.acknowledgeReviewedResource(
                        id,
                        "resource-adopt",
                        description,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> true));
        assertTrue(
                store.acknowledgeReviewedResource(
                        id,
                        "resource-adopt",
                        description,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> true));
        var reopened = new TransactionalRecoveryStore(root);
        assertTrue(reopened.fileIntents().isEmpty());
        assertEquals("after", reopened.load(key).orElseThrow().text());
        assertEquals(1, effects.get());
    }

    @Test
    void concurrentResourceAttemptsWithSameIdPublishOnlyOnce() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var first = new TransactionalRecoveryStore(root);
        var second = new TransactionalRecoveryStore(root);
        var id = first.nextResourceIntentId();
        assertEquals(id, second.nextResourceIntentId());
        var effects = new AtomicInteger();
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> publishFirst =
                    () -> {
                        start.await();
                        return first.publishResourceIntent(
                                id,
                                new byte[] {1},
                                Map.of(),
                                () -> {
                                    effects.incrementAndGet();
                                    return Map.of();
                                },
                                () -> true);
                    };
            Callable<Boolean> publishSecond =
                    () -> {
                        start.await();
                        return second.publishResourceIntent(
                                id,
                                new byte[] {1},
                                Map.of(),
                                () -> {
                                    effects.incrementAndGet();
                                    return Map.of();
                                },
                                () -> true);
                    };
            var one = executor.submit(publishFirst);
            var two = executor.submit(publishSecond);
            start.countDown();
            assertNotEquals(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
            assertEquals(1, effects.get());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void resourceAttemptSequenceUsesConstantJournalSpace() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var description = "resource".getBytes(StandardCharsets.UTF_8);
        var first = store.nextResourceIntentId();
        assertTrue(store.publishResourceIntent(first, description, Map.of(), Map::of, () -> true));
        long firstSize;
        try (var files = Files.walk(root.resolve("journal"))) {
            firstSize =
                    files.filter(Files::isRegularFile)
                            .mapToLong(path -> path.toFile().length())
                            .sum();
        }
        for (int i = 0; i < 8; i++) {
            var id = store.nextResourceIntentId();
            assertTrue(store.publishResourceIntent(id, description, Map.of(), Map::of, () -> true));
        }
        try (var files = Files.walk(root.resolve("journal"))) {
            assertEquals(
                    firstSize,
                    files.filter(Files::isRegularFile)
                            .mapToLong(path -> path.toFile().length())
                            .sum());
        }
        assertFalse(
                new TransactionalRecoveryStore(root)
                        .publishResourceIntent(first, description, Map.of(), Map::of, () -> true));
    }

    @Test
    void completedResourceAttemptCannotRepublishEvenWithoutOpenDocuments() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var id = store.nextResourceIntentId();
        var effects = new AtomicInteger();
        var description = "delete bank".getBytes(StandardCharsets.UTF_8);
        assertTrue(
                store.publishResourceIntent(
                        id,
                        description,
                        Map.of(),
                        () -> {
                            effects.incrementAndGet();
                            return Map.of();
                        },
                        () -> true));
        var reopened = new TransactionalRecoveryStore(root);
        assertFalse(
                reopened.publishResourceIntent(
                        id,
                        description,
                        Map.of(),
                        () -> {
                            effects.incrementAndGet();
                            return Map.of();
                        },
                        () -> true));
        assertEquals(1, effects.get());
        assertFalse(reopened.retryResourceAdoption(id, description, Set.of(), () -> true));
        assertNotEquals(id, reopened.nextResourceIntentId());
    }

    @Test
    void resourceEffectIsNotReplayedWhenDraftAdoptionNeedsRetry() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(key);
        store.save(key, token, new Draft("before", new byte[0], null, null));
        var id = store.nextResourceIntentId();
        var description = "move glyph bank".getBytes(StandardCharsets.UTF_8);
        var effects = new AtomicInteger();
        assertFalse(
                store.publishResourceIntent(
                        id,
                        description,
                        Map.of(key, token),
                        () -> {
                            effects.incrementAndGet();
                            return Map.of(
                                    key, Optional.of(new Draft("after", new byte[0], null, null)));
                        },
                        () -> false));
        var reopened = new TransactionalRecoveryStore(root);
        assertEquals("after", reopened.load(key).orElseThrow().text());
        assertTrue(
                new String(reopened.fileIntents().get(id), StandardCharsets.UTF_8)
                        .startsWith("resource-adopt\n"));
        assertThrows(IOException.class, () -> reopened.begin(key));
        assertFalse(reopened.retryResourceAdoption(id, description, Set.of(), () -> true));
        assertTrue(reopened.retryResourceAdoption(id, description, Set.of(key), () -> true));
        assertTrue(reopened.retryResourceAdoption(id, description, Set.of(key), () -> true));
        assertEquals(1, effects.get());
        assertTrue(reopened.fileIntents().isEmpty());
    }

    @Test
    void resourceFailureKeepsPreparedIntentAndExistingDraft() throws Exception {
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(key);
        store.save(key, token, new Draft("before", new byte[0], null, null));
        var id = store.nextResourceIntentId();
        var description = "delete bank".getBytes(StandardCharsets.UTF_8);
        assertThrows(
                IOException.class,
                () ->
                        store.publishResourceIntent(
                                id,
                                description,
                                Map.of(key, token),
                                () -> {
                                    throw new IOException("Uncertain resource publication");
                                },
                                () -> true));
        assertEquals("before", store.load(key).orElseThrow().text());
        assertTrue(
                new String(store.fileIntents().get(id), StandardCharsets.UTF_8)
                        .startsWith("resource-prepared\n"));
        assertFalse(store.retryResourceAdoption(id, description, Set.of(key), () -> true));
    }

    @Test
    void reviewedCommittedMoveRequiresEndpointRevalidation() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var source = new DocumentKey("project", Path.of("old.pbs"));
        var destination = new DocumentKey("project", Path.of("new.pbs"));
        var before = store.snapshot();
        var id = UUID.randomUUID();
        var intent = new byte[] {1};
        var layout = new byte[] {9};
        assertFalse(
                store.publishFileMoveForAdoption(
                        id,
                        intent,
                        () -> true,
                        before.revision(),
                        before.layout(),
                        layout,
                        source,
                        null,
                        destination,
                        () -> false));
        var reopened = new TransactionalRecoveryStore(root);
        assertFalse(
                reopened.acknowledgeReviewedCommittedMove(
                        id, intent, layout, source, destination, () -> false));
        assertThrows(IOException.class, () -> reopened.begin(destination));
        assertTrue(
                reopened.acknowledgeReviewedCommittedMove(
                        id, intent, layout, source, destination, () -> true));
        assertTrue(reopened.fileIntents().isEmpty());
        assertNotNull(reopened.begin(destination));
    }

    @Test
    void reviewedUnmovedFileRequiresUnchangedLayoutAndEndpoints() throws Exception {
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var data = new byte[] {1};
        var id = store.beginExclusiveFileIntent(data);
        var snapshot = store.snapshot();
        var checks = new AtomicInteger();
        assertFalse(
                store.acknowledgeReviewedNoMove(
                        id,
                        data,
                        snapshot.revision() + 1,
                        snapshot.layout(),
                        () -> {
                            checks.incrementAndGet();
                            return true;
                        }));
        assertEquals(0, checks.get());
        assertFalse(
                store.acknowledgeReviewedNoMove(
                        id,
                        data,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> {
                            checks.incrementAndGet();
                            return false;
                        }));
        assertEquals(1, store.fileIntents().size());
        assertTrue(
                store.acknowledgeReviewedNoMove(
                        id,
                        data,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> {
                            checks.incrementAndGet();
                            return true;
                        }));
        assertEquals(2, checks.get());
        assertTrue(store.fileIntents().isEmpty());
        assertTrue(
                store.acknowledgeReviewedNoMove(
                        id,
                        data,
                        snapshot.revision(),
                        snapshot.layout(),
                        () -> {
                            checks.incrementAndGet();
                            return true;
                        }));
        assertEquals(3, checks.get());
    }

    @Test
    void reviewedMoveTransitionsOnlyAfterValidationAndNeverRepublishes() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var source = new DocumentKey("project", Path.of("old.pbs"));
        var destination = new DocumentKey("project", Path.of("new.pbs"));
        var intent = new byte[] {1, 2};
        var id = store.beginExclusiveFileIntent(intent);
        var before = store.snapshot();
        var next = new byte[] {9};
        var adoptions = new AtomicInteger();
        assertFalse(
                store.adoptReviewedFileMove(
                        id,
                        intent,
                        before.revision(),
                        before.layout(),
                        next,
                        source,
                        null,
                        destination,
                        () -> false,
                        () -> {
                            adoptions.incrementAndGet();
                            return true;
                        }));
        assertEquals(0, adoptions.get());
        assertFalse(store.fileMoveAdoptionCommitted(id, intent, next, source, destination));
        assertFalse(
                store.adoptReviewedFileMove(
                        id,
                        intent,
                        before.revision(),
                        before.layout(),
                        next,
                        source,
                        null,
                        destination,
                        () -> true,
                        () -> {
                            adoptions.incrementAndGet();
                            return false;
                        }));
        var reopened = new TransactionalRecoveryStore(root);
        assertTrue(reopened.fileMoveAdoptionCommitted(id, intent, next, source, destination));
        assertTrue(
                reopened.retryFileMoveAdoption(
                        id,
                        intent,
                        next,
                        source,
                        destination,
                        () -> {
                            adoptions.incrementAndGet();
                            return true;
                        }));
        assertEquals(2, adoptions.get());
        assertTrue(reopened.fileIntents().isEmpty());
    }

    @Test
    void adoptionIOExceptionAfterCommitKeepsMarkerAndDoesNotReplayEffect() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var source = new DocumentKey("project", Path.of("old.pbs"));
        var destination = new DocumentKey("project", Path.of("new.pbs"));
        var before = store.snapshot();
        var id = UUID.randomUUID();
        var intent = new byte[] {1, 2};
        var layout = new byte[] {9};
        var effects = new AtomicInteger();
        assertThrows(
                IOException.class,
                () ->
                        store.publishFileMoveForAdoption(
                                id,
                                intent,
                                () -> {
                                    effects.incrementAndGet();
                                    return true;
                                },
                                before.revision(),
                                before.layout(),
                                layout,
                                source,
                                null,
                                destination,
                                () -> {
                                    throw new IOException("Adoption failed after commit");
                                }));
        var reopened = new TransactionalRecoveryStore(root);
        assertTrue(reopened.fileMoveAdoptionCommitted(id, intent, layout, source, destination));
        assertArrayEquals(intent, reopened.fileIntents().get(id));
        assertTrue(
                reopened.retryFileMoveAdoption(
                        id, intent, layout, source, destination, () -> true));
        assertEquals(1, effects.get());
        assertTrue(reopened.fileIntents().isEmpty());
    }

    @Test
    void moveCommitRetainsDurableAdoptionMarkerUntilAcknowledged() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var source = new DocumentKey("project", Path.of("old.pbs"));
        var destination = new DocumentKey("project", Path.of("new.pbs"));
        var before = store.snapshot();
        var id = UUID.randomUUID();
        var intent = new byte[] {1, 2};
        var layout = new byte[] {9};
        assertFalse(
                store.publishFileMoveForAdoption(
                        id,
                        intent,
                        () -> true,
                        before.revision(),
                        before.layout(),
                        layout,
                        source,
                        null,
                        destination,
                        () -> false));
        var reopened = new TransactionalRecoveryStore(root);
        assertArrayEquals(intent, reopened.fileIntents().get(id));
        assertTrue(reopened.fileMoveAdoptionCommitted(id, intent, layout, source, destination));
        assertThrows(IOException.class, () -> reopened.begin(destination));
        assertFalse(
                reopened.fileMoveAdoptionCommitted(
                        id, new byte[] {3}, layout, source, destination));
        assertThrows(IOException.class, () -> reopened.completeFileIntent(id));
        assertFalse(reopened.acknowledgeFileMove(id, new byte[] {3}, layout, source, destination));
        assertTrue(
                reopened.retryFileMoveAdoption(
                        id, intent, layout, source, destination, () -> true));
        assertTrue(store.acknowledgeFileMove(id, intent, layout, source, destination));
        assertFalse(store.fileMoveAdoptionCommitted(id, intent, layout, source, destination));
        assertTrue(store.fileIntents().isEmpty());
        var after = store.snapshot();
        var pendingId = UUID.randomUUID();
        assertFalse(
                store.publishFileMoveForAdoption(
                        pendingId,
                        intent,
                        () -> false,
                        after.revision(),
                        after.layout(),
                        new byte[] {7},
                        destination,
                        id,
                        source,
                        () -> true));
        assertFalse(
                store.fileMoveAdoptionCommitted(
                        pendingId, intent, new byte[] {7}, destination, source));
        assertArrayEquals(
                intent, new TransactionalRecoveryStore(root).fileIntents().get(pendingId));
    }

    @Test
    void fileTransitionRequiresCurrentLayoutAndSupportsCleanDocuments() throws Exception {
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var source = new DocumentKey("project", Path.of("clean.pbs"));
        var destination = new DocumentKey("project", Path.of("renamed.pbs"));
        var before = store.snapshot();
        var published = new boolean[1];
        assertTrue(
                store.publishFileIntentAndTransition(
                                new byte[] {1},
                                () -> {
                                    published[0] = true;
                                    return true;
                                },
                                before.revision() + 1,
                                before.layout(),
                                new byte[] {3},
                                source,
                                null,
                                destination)
                        .isEmpty());
        assertFalse(published[0]);
        assertTrue(store.fileIntents().isEmpty());
        var token =
                store.publishFileIntentAndTransition(
                        new byte[] {1},
                        () -> {
                            published[0] = true;
                            return true;
                        },
                        before.revision(),
                        before.layout(),
                        new byte[] {3},
                        source,
                        null,
                        destination);
        assertTrue(published[0]);
        assertTrue(token.isPresent());
        assertArrayEquals(new byte[] {3}, store.layout());
        assertTrue(store.load(destination).isEmpty());
    }

    @Test
    void fileIntentPublicationExcludesAnotherProcess() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var testClasses =
                Path.of(
                        RecoveryLockProcess.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        var mainClasses =
                Path.of(
                        TransactionalRecoveryStore.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        var classpath = testClasses + File.pathSeparator + mainClasses;
        var javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java");
        var process = new Process[1];
        var executor = Executors.newSingleThreadExecutor();
        try {
            assertFalse(
                    store.publishFileIntent(
                            new byte[] {1},
                            () -> {
                                process[0] =
                                        new ProcessBuilder(
                                                        javaExecutable.toString(),
                                                        "--enable-native-access=ALL-UNNAMED",
                                                        "-cp",
                                                        classpath,
                                                        RecoveryLockProcess.class.getName(),
                                                        root.toString())
                                                .redirectError(ProcessBuilder.Redirect.DISCARD)
                                                .start();
                                var ready =
                                        executor.submit(() -> process[0].inputReader().readLine());
                                try {
                                    assertEquals("ready", ready.get(10, TimeUnit.SECONDS));
                                    assertFalse(process[0].waitFor(300, TimeUnit.MILLISECONDS));
                                } catch (Exception failure) {
                                    throw new IOException(failure);
                                }
                                return false;
                            }));
            assertTrue(process[0].waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, process[0].exitValue());
        } finally {
            if (process[0] != null) process[0].destroyForcibly();
            executor.shutdownNow();
        }
    }

    @Test
    void fileEffectAndRecoveryMoveCommitTogether() throws Exception {
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var source = new DocumentKey("project", Path.of("old.pbs"));
        var destination = new DocumentKey("project", Path.of("new.pbs"));
        var token = store.begin(source);
        store.save(source, token, new Draft("draft", new byte[0], null, null));
        var before = store.snapshot();
        var moved =
                store.publishFileIntentAndTransition(
                        new byte[] {1},
                        () -> true,
                        before.revision(),
                        before.layout(),
                        new byte[] {9},
                        source,
                        token,
                        destination);
        assertTrue(moved.isPresent());
        assertTrue(store.fileIntents().isEmpty());
        assertTrue(store.load(source).isEmpty());
        assertEquals("draft", store.load(destination).orElseThrow().text());
        assertArrayEquals(new byte[] {9}, store.layout());
        var after = store.snapshot();
        assertTrue(
                store.publishFileIntentAndTransition(
                                new byte[] {2},
                                () -> false,
                                after.revision(),
                                after.layout(),
                                new byte[] {8},
                                destination,
                                moved.orElseThrow(),
                                source)
                        .isEmpty());
        assertEquals(1, store.fileIntents().size());
        assertEquals("draft", store.load(destination).orElseThrow().text());
        assertArrayEquals(new byte[] {9}, store.layout());
    }

    @Test
    void reviewCannotObserveAnIntentWhilePublicationIsActive() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var first = new TransactionalRecoveryStore(root);
        var second = new TransactionalRecoveryStore(root);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var publication =
                    executor.submit(() ->
                            first.publishFileIntent(
                                    new byte[] {1},
                                    () -> {
                                        entered.countDown();
                                        try {
                                            release.await();
                                        } catch (InterruptedException interrupted) {
                                            Thread.currentThread().interrupt();
                                            throw new IOException(interrupted);
                                        }
                                        return false;
                                    }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var review = executor.submit(second::fileIntents);
            assertThrows(TimeoutException.class, () -> review.get(200, TimeUnit.MILLISECONDS));
            release.countDown();
            assertFalse(publication.get(5, TimeUnit.SECONDS));
            assertEquals(1, review.get(5, TimeUnit.SECONDS).size());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void fileIntentSurvivesReopeningUntilCompleted() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var first = new TransactionalRecoveryStore(root);
        var payload = new byte[] {1, 2, 3};
        var id = first.beginFileIntent(payload);
        payload[0] = 9;
        var reopened = new TransactionalRecoveryStore(root);
        var captured = reopened.fileIntents();
        assertArrayEquals(new byte[] {1, 2, 3}, captured.get(id));
        captured.get(id)[0] = 8;
        assertArrayEquals(new byte[] {1, 2, 3}, reopened.fileIntents().get(id));
        reopened.completeFileIntent(id);
        assertTrue(first.fileIntents().isEmpty());
        assertThrows(IOException.class, () -> first.completeFileIntent(id));
    }

    @Test
    void missingJournalCannotBecomeAnEmptyStore() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(key);
        store.save(key, token, new Draft("safe", new byte[0], null, null));
        var journal = root.resolve("journal");
        Files.move(journal, temp.toRealPath().resolve("missing-journal"));
        assertThrows(IOException.class, store::list);
        assertThrows(IOException.class, () -> store.begin(key));
        Files.createSymbolicLink(journal, temp.toRealPath().resolve("absent"));
        assertThrows(IOException.class, store::list);
    }

    @Test
    void refusesSubstitutedRoot() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(key);
        store.save(key, token, new Draft("safe", new byte[0], null, null));
        var original = temp.toRealPath().resolve("original");
        var replacement = temp.toRealPath().resolve("replacement");
        Files.createDirectory(replacement);
        Files.move(root, original);
        Files.createSymbolicLink(root, replacement);
        assertThrows(
                IOException.class,
                () -> store.save(key, token, new Draft("unsafe", new byte[0], null, null)));
        try (var files = Files.list(replacement)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void rejectsSymbolicLinkAsLock() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var outside = Files.createFile(temp.resolve("outside"));
        Files.createSymbolicLink(root.resolve("lock"), outside);
        assertThrows(IOException.class, store::list);
    }

    @Test
    void concurrentStoresDoNotLoseEntries() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var first = new TransactionalRecoveryStore(root);
        var second = new TransactionalRecoveryStore(root);
        var a = new DocumentKey("project", Path.of("a"));
        var b = new DocumentKey("project", Path.of("b"));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one =
                    executor.submit(() -> {
                        var token = first.begin(a);
                        first.save(a, token, new Draft("a", new byte[0], null, null));
                        return null;
                    });
            var two =
                    executor.submit(() -> {
                        var token = second.begin(b);
                        second.save(b, token, new Draft("b", new byte[0], null, null));
                        return null;
                    });
            one.get();
            two.get();
        }
        assertEquals(Set.of(a, b), first.list());
    }

    @Test
    void moveAndCollectionPreservePublishedData() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var source = new DocumentKey("project", Path.of("draft"));
        var target = new DocumentKey("project", Path.of("source.pbs"));
        var token = store.begin(source);
        store.save(source, token, new Draft("first", new byte[0], null, null));
        store.save(source, token, new Draft("second", new byte[0], null, null));
        var oldRevision = store.snapshot().revision();
        store.save(source, token, new Draft("second", new byte[0], null, null));
        assertThrows(
                IOException.class,
                () -> store.move(source, token, target, oldRevision, new byte[] {9}));
        var snapshot = store.snapshot();
        var newToken = store.move(source, token, target, snapshot.revision(), new byte[] {9});
        assertArrayEquals(new byte[] {9}, store.layout());
        assertThrows(
                IOException.class,
                () -> store.save(source, token, new Draft("stale", new byte[0], null, null)));
        store.collectOrphans();
        assertEquals("second", store.load(target).orElseThrow().text());
        assertEquals(1, new FileDraftStore(root.resolve("blobs")).list().size());
        store.remove(target, newToken);
        store.collectOrphans();
        assertTrue(new FileDraftStore(root.resolve("blobs")).list().isEmpty());
    }

    @Test
    void discardCannotResurrectAndRejectsOldWriter() throws Exception {
        var root = temp.toRealPath().resolve("recovery");
        var store = new TransactionalRecoveryStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        var first = store.begin(key);
        store.save(key, first, new Draft("old", new byte[0], null, null));
        long stale = store.snapshot().revision();
        store.save(key, first, new Draft("old", new byte[0], null, null));
        assertThrows(
                IOException.class, () -> store.discard(new byte[] {42}, Map.of(key, first), stale));
        store.discard(new byte[] {42}, Map.of(key, first), store.snapshot().revision());
        var restarted = new TransactionalRecoveryStore(root);
        assertEquals(Set.of(), restarted.list());
        assertArrayEquals(new byte[] {42}, restarted.layout());
        assertTrue(restarted.load(key).isEmpty());
        var next = restarted.begin(key);
        assertThrows(
                IOException.class,
                () -> store.save(key, first, new Draft("stale", new byte[0], null, null)));
        restarted.save(key, next, new Draft("new", new byte[0], null, null));
        assertEquals("new", store.load(key).orElseThrow().text());
    }
}
