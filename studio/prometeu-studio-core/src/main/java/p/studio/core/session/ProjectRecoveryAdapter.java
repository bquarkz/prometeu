package p.studio.core.session;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.TextDocument;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalRecoveryStore;

/** Session adapter for layout checkpoints and exact-revision draft retirement. */
final class ProjectRecoveryAdapter implements ProjectDocumentRecovery {
    private final ProjectDocumentAdapter adapter;
    private final DefaultDocumentSession documents;
    private final TransactionalRecoveryStore store;
    private final ProjectSourceFileReader files;
    private final String language;
    private long generation;
    private long durable;
    private State state = State.IDLE;
    private volatile Status publishedStatus = new Status(State.IDLE, 0, 0, 0);
    private Layout latestLayout;

    ProjectRecoveryAdapter(
            ProjectDocumentAdapter adapter,
            DefaultDocumentSession documents,
            TransactionalRecoveryStore store,
            ProjectSourceFileReader files,
            String language) {
        this.adapter = adapter;
        this.documents = documents;
        this.store = store;
        this.files = files;
        this.language = language;
    }

    @Override
    public Startup restore() {
        var opened = new java.util.ArrayList<TextDocument>();
        try {
            var bytes = store.layout();
            if (bytes.length == 0) return new Startup(null, Map.of(), Map.of(), status());
            var layout = RecoveryLayoutCodec.decodeLayout(bytes);
            var available = store.list();
            var recoveredKeys = new HashSet<DocumentKey>();
            var editors = new HashMap<String, ProjectDocuments.Editor>();
            var hashes = new HashMap<String, String>();
            for (var tab : layout.tabs()) {
                if (tab.source() != null
                        && tab.source().kind()
                                != p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind
                                        .FILE) continue;
                var key = RecoveryLayoutCodec.recoveryKey(tab);
                if (!available.contains(key)) {
                    if (tab.source() != null
                            && files.read(key.path().toString(), language, () -> false)
                                    instanceof ProjectSourceReader.Snapshot clean)
                        hashes.put(tab.id(), clean.format().sha256());
                    continue;
                }
                recoveredKeys.add(key);
                TextDocument document;
                ProjectSourceReader.Snapshot source;
                if (tab.source() == null) {
                    document = documents.openRecoveredDraft(key, "project", tab.revision());
                    source =
                            new ProjectSourceReader.Snapshot(
                                    tab.id(),
                                    "",
                                    ProjectSourceReader.Origin.PROJECT,
                                    language,
                                    "",
                                    new ProjectSourceReader.Format(
                                            false,
                                            ProjectSourceReader.LineEndings.LF,
                                            false,
                                            "",
                                            0));
                } else {
                    var read = files.read(key.path().toString(), language, () -> false);
                    source =
                            read instanceof ProjectSourceReader.Snapshot found
                                    ? found
                                    : new ProjectSourceReader.Snapshot(
                                            files.newSourceId(key.path().toString()),
                                            key.path().toString(),
                                            ProjectSourceReader.Origin.PROJECT,
                                            language,
                                            "",
                                            new ProjectSourceReader.Format(
                                                    false,
                                                    ProjectSourceReader.LineEndings.LF,
                                                    false,
                                                    "",
                                                    0));
                    document = documents.openRecovery(key);
                }
                opened.add(document);
                editors.put(tab.id(), adapter.attachRecovered(tab.id(), source, document));
            }
            if (!recoveredKeys.equals(available))
                throw new IOException("Recovery drafts are not represented in layout");
            synchronized (this) {
                state = State.DURABLE;
                latestLayout = layout;
                updateStatus();
            }
            return new Startup(layout, editors, hashes, status());
        } catch (IOException | RuntimeException failure) {
            for (var document : opened) {
                try {
                    document.close();
                } catch (RuntimeException ignored) {
                }
            }
            adapter.forgetClosedBindings();
            synchronized (this) {
                state = State.DEGRADED;
                updateStatus();
            }
            return new Startup(null, Map.of(), Map.of(), status());
        }
    }

    @Override
    public synchronized Capture capture(Layout layout) {
        var revisions = new HashMap<TextDocument, Long>();
        var tabs = new HashMap<String, Tab>();
        var retained = new java.util.ArrayList<>(layout.tabs());
        for (var tab : layout.tabs())
            if (tabs.put(tab.id(), tab) != null) throw new IllegalStateException("Duplicate tab");
        for (var binding : adapter.recoveryBindings()) {
            var document = binding.textDocument().snapshot();
            var snapshot = binding.snapshot();
            if (document.closed()) {
                if (!document.dirty() || snapshot.path() == null || tabs.containsKey(snapshot.id()))
                    continue;
                Tab previous = null;
                if (latestLayout != null)
                    for (var tab : latestLayout.tabs())
                        if (tab.id().equals(snapshot.id())) {
                            previous = tab;
                            break;
                        }
                var source =
                        new p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef(
                                p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind
                                        .FILE,
                                snapshot.path());
                var saved =
                        previous == null
                                ? new Tab(
                                        snapshot.id(),
                                        source,
                                        snapshot.revision(),
                                        false,
                                        0,
                                        0,
                                        0,
                                        0)
                                : new Tab(
                                        previous.id(),
                                        source,
                                        snapshot.revision(),
                                        previous.pinned(),
                                        previous.caret(),
                                        previous.anchor(),
                                        previous.scrollX(),
                                        previous.scrollY());
                retained.add(saved);
                tabs.put(saved.id(), saved);
                continue;
            }
            var tab = tabs.get(snapshot.id());
            if (tab == null || tab.revision() != snapshot.revision())
                throw new IllegalStateException("Stale recovery layout");
            revisions.put(binding.textDocument(), (long) snapshot.revision());
        }
        state = State.PENDING;
        generation++;
        updateStatus();
        return new ProjectRecoveryCapture(
                this, generation, new Layout(retained, layout.activeId()), Map.copyOf(revisions));
    }

    @Override
    public synchronized Status publish(Capture supplied) {
        if (!(supplied instanceof ProjectRecoveryCapture capture)
                || capture.owner() != this
                || capture.generation() != generation) return status();
        try {
            var bytes = RecoveryLayoutCodec.encodeLayout(capture.layout());
            if (!documents.checkpoint(
                    capture.revisions(),
                    () -> {
                        var snapshot = store.snapshot();
                        if (snapshot.layout().length > 0)
                            RecoveryLayoutCodec.decodeLayout(snapshot.layout());
                        if (!store.compareAndSetLayout(
                                snapshot.revision(), snapshot.layout(), bytes))
                            throw new IOException("Recovery state changed");
                    })) throw new IOException("Document changed");
            durable = generation;
            state = State.DURABLE;
            latestLayout = capture.layout();
        } catch (IOException | RuntimeException failure) {
            state = State.DEGRADED;
        }
        updateStatus();
        return status();
    }

    @Override
    public synchronized Status discard(Layout afterClose, Map<String, Integer> revisions) {
        try (var lease = adapter.enterManual()) {
            var selected = new HashMap<TextDocument, Long>();
            var keys = new HashSet<DocumentKey>();
            for (var binding : adapter.recoveryBindings()) {
                var snapshot = binding.snapshot();
                var expected = revisions.get(snapshot.id());
                if (expected == null) continue;
                if (snapshot.revision() != expected || !snapshot.dirty())
                    throw new IOException("Document changed");
                selected.put(binding.textDocument(), expected.longValue());
                keys.add(binding.textDocument().snapshot().key());
            }
            if (selected.size() != revisions.size()) throw new IOException("Document missing");
            var versions = new HashMap<TextDocument, Long>(selected);
            var remaining = new HashMap<String, Tab>();
            for (var tab : afterClose.tabs()) remaining.put(tab.id(), tab);
            for (var binding : adapter.recoveryBindings()) {
                var current = binding.snapshot();
                if (selected.containsKey(binding.textDocument()) || !current.dirty()) continue;
                var tab = remaining.get(current.id());
                if (tab == null || tab.revision() != current.revision())
                    throw new IOException("Remaining draft changed");
                versions.put(binding.textDocument(), (long) current.revision());
            }
            var bytes = RecoveryLayoutCodec.encodeLayout(afterClose);
            if (!documents.checkpoint(
                    versions,
                    () -> {
                        var snapshot = store.snapshot();
                        if (snapshot.layout().length > 0)
                            RecoveryLayoutCodec.decodeLayout(snapshot.layout());
                        documents.discardCheckpoint(bytes, keys, snapshot.revision());
                        for (var document : selected.keySet()) document.close();
                    })) throw new IOException("Document changed");
            adapter.forgetBindings(selected.keySet());
            durable = ++generation;
            state = State.DURABLE;
            latestLayout = afterClose;
        } catch (IOException | RuntimeException failure) {
            state = State.DEGRADED;
        }
        updateStatus();
        return status();
    }

    @Override
    public Status status() {
        return publishedStatus;
    }

    private void updateStatus() {
        publishedStatus = new Status(state, generation, durable, 0);
    }
}
