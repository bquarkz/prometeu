package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.studio.document.api.PublicationStatus;
import p.studio.document.api.SaveResult;
import p.studio.document.api.TextDocument;
import p.vfs.impl.LocalVfs;

final class NewDraftTest {
    @TempDir Path temporary;

    @BeforeEach
    void canonicalize() throws Exception {
        temporary = temporary.toRealPath();
    }

    @Test
    void newDraftHasIndependentIdentityAndDoesNotReadAProjectFile() throws Exception {
        var publisher =
                (DocumentPublisher)
                        Proxy.newProxyInstance(
                                DocumentPublisher.class.getClassLoader(),
                                new Class<?>[] {DocumentPublisher.class},
                                (proxy, method, args) -> {
                                    throw new AssertionError("Unexpected publication");
                                });
        try (var vfs = LocalVfs.open(temporary);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(vfs, false, publisher, path -> {})),
                                new FileDraftStore(temporary.resolve("recovery")))) {
            var first = session.newDraft("project");
            var second = session.newDraft("project");
            assertNotEquals(first.snapshot().key(), second.snapshot().key());
            assertTrue(first.snapshot().dirty());
            assertFalse(first.snapshot().unavailable());
            assertTrue(first.replace(0, "hello"));
            assertEquals("hello", first.snapshot().text());
            assertEquals(SaveResult.UNAVAILABLE, first.save(1, false));
            assertEquals("", second.snapshot().text());
        }
    }

    @Test
    void firstPublicationPersistsIntentAndDoesNotRepeatAnUnconfirmedCreate() throws Exception {
        var project = Files.createDirectory(temporary.resolve("project"));
        var calls = new AtomicInteger();
        var publisher =
                (DocumentPublisher)
                        Proxy.newProxyInstance(
                                DocumentPublisher.class.getClassLoader(),
                                new Class<?>[] {DocumentPublisher.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "prepareCopy" -> new byte[] {1};
                                            case "copy" -> {
                                                calls.incrementAndGet();
                                                ((PublicationJournal) args[4])
                                                        .record(new byte[] {1});
                                                Files.write(
                                                        project.resolve("first.pbs"),
                                                        (byte[]) args[2]);
                                                yield new Publication(PublicationStatus.APPLIED);
                                            }
                                            default -> throw new AssertionError(method.getName());
                                        });
        var drafts = new FileDraftStore(temporary.resolve("private"));
        try (var vfs = LocalVfs.open(project);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(vfs, false, publisher, path -> {})),
                                drafts)) {
            var draft = session.newDraft("project");
            assertTrue(draft.replace(0, "hello"));
            var destination = new DocumentKey("project", Path.of("first.pbs"));
            assertEquals(SaveResult.UNCERTAIN, publishWhenObserved(session, draft, destination));
            assertTrue(draft.snapshot().uncertain());
            assertTrue(drafts.load(draft.snapshot().key()).orElseThrow().receipt() != null);
            assertEquals(SaveResult.UNCERTAIN, publishWhenObserved(session, draft, destination));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void confirmedFirstPublicationBindsIdentityWithRecoveryLayout() throws Exception {
        var project = Files.createDirectory(temporary.resolve("project"));
        var recovery = new TransactionalRecoveryStore(temporary.resolve("recovery"));
        var drafts = new TransactionalDraftStore(recovery);
        var publisher =
                (DocumentPublisher)
                        Proxy.newProxyInstance(
                                DocumentPublisher.class.getClassLoader(),
                                new Class<?>[] {DocumentPublisher.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "prepareCopy" -> new byte[] {1};
                                            case "copy" -> {
                                                ((PublicationJournal) args[4])
                                                        .record(new byte[] {1});
                                                Files.write(
                                                        project.resolve("first.pbs"),
                                                        (byte[]) args[2]);
                                                yield new Publication(PublicationStatus.APPLIED);
                                            }
                                            case "verifiedCopyIdentity" ->
                                                    Optional.of(
                                                            String.valueOf(
                                                                    Files.readAttributes(
                                                                                    project.resolve(
                                                                                            "first.pbs"),
                                                                                    BasicFileAttributes
                                                                                            .class)
                                                                            .fileKey()));
                                            case "forgetCopy" -> null;
                                            default -> throw new AssertionError(method.getName());
                                        });
        try (var vfs = LocalVfs.open(project);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(vfs, false, publisher, path -> {})),
                                drafts)) {
            var draft = session.newDraft("project");
            assertTrue(draft.replace(0, "hello"));
            var destination = new DocumentKey("project", Path.of("first.pbs"));
            assertEquals(SaveResult.UNCERTAIN, publishWhenObserved(session, draft, destination));
            var snapshot = recovery.snapshot();
            assertThrows(
                    IOException.class,
                    () ->
                            session.bindPublishedDraft(
                                    draft, destination, snapshot.revision() - 1, new byte[] {9}));
            assertEquals("draft", draft.snapshot().key().origin());
            assertTrue(draft.snapshot().uncertain());
            assertTrue(
                    session.bindPublishedDraft(
                            draft, destination, snapshot.revision(), new byte[] {9}));
            assertSame(draft, session.open(destination));
            assertEquals(destination, draft.snapshot().key());
            assertFalse(draft.snapshot().dirty());
            assertArrayEquals(new byte[] {9}, recovery.layout());
        }
    }

    private static SaveResult publishWhenObserved(
            DefaultDocumentSession session, TextDocument document, DocumentKey destination)
            throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        SaveResult result;
        do {
            result = session.publishDraft(document, destination, 1);
            if (result != SaveResult.UNAVAILABLE) return result;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        return result;
    }

    @Test
    void unboundDraftCanReopenWithStableIdentityAndRevision() throws Exception {
        var root = Files.createDirectory(temporary.resolve("project"));
        var drafts = new FileDraftStore(temporary.resolve("recovery"));
        var publisher =
                (DocumentPublisher)
                        Proxy.newProxyInstance(
                                DocumentPublisher.class.getClassLoader(),
                                new Class<?>[] {DocumentPublisher.class},
                                (proxy, method, args) -> {
                                    throw new AssertionError(method.getName());
                                });
        try (var vfs = LocalVfs.open(root)) {
            var origin = new DocumentOrigin(vfs, false, publisher, path -> {});
            DocumentKey key;
            try (var session = new DefaultDocumentSession(Map.of("project", origin), drafts)) {
                var draft = session.newDraft("project");
                key = draft.snapshot().key();
                assertTrue(draft.replace(0, "restored"));
            }
            try (var session = new DefaultDocumentSession(Map.of("project", origin), drafts)) {
                var restored = session.openRecoveredDraft(key, "project", 1);
                assertEquals("restored", restored.snapshot().text());
                assertEquals(1, restored.snapshot().revision());
                assertTrue(restored.snapshot().dirty());
                assertFalse(restored.snapshot().unavailable());
            }
        }
    }
}
