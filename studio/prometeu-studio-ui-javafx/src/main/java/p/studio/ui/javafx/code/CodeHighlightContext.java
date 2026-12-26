package p.studio.ui.javafx.code;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DiagnosticProjectInputs;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.HighlightSourceRole;

final class CodeHighlightContext implements AutoCloseable {
    private final ProjectHighlightContext context;
    private final AutoCloseable observation;
    private final Map<String, ProjectHighlightView> current =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<String, Long> versions = Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicLong generation = new AtomicLong();
    private final Object generationLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();

    CodeHighlightContext(ProjectHighlightContext context, Runnable changed) {
        this.context = context;
        observation =
                context.observe(() -> {
                    synchronized (generationLock) {
                        generation.incrementAndGet();
                    }
                    if (!closed.get()) changed.run();
                });
    }

    Optional<HighlightSnapshot> capture(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        long version = generation.get();
        var view = context.capture(document, cancelled);
        if (view.isEmpty()
                || cancelled.getAsBoolean()
                || closed.get()
                || generation.get() != version) return Optional.empty();
        var captured = view.get();
        var identity = UUID.randomUUID().toString();
        var snapshot =
                new HighlightSnapshot(
                        source(captured.targetSource()),
                        captured.sources().stream().map(CodeHighlightContext::source).toList(),
                        identity);
        current.put(identity, captured);
        versions.put(identity, version);
        if (closed.get() || generation.get() != version) {
            current.remove(identity);
            versions.remove(identity);
            return Optional.empty();
        }
        return Optional.of(snapshot);
    }

    Optional<HighlightSnapshot> captureInstalled(
            p.studio.api.project.ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        long version = generation.get();
        var view = context.captureInstalled(request, cancelled);
        if (view.isEmpty()
                || cancelled.getAsBoolean()
                || closed.get()
                || generation.get() != version) return Optional.empty();
        var captured = view.get();
        var identity = UUID.randomUUID().toString();
        var snapshot =
                new HighlightSnapshot(
                        source(captured.targetSource()),
                        captured.sources().stream().map(CodeHighlightContext::source).toList(),
                        identity);
        current.put(identity, captured);
        versions.put(identity, version);
        if (closed.get() || generation.get() != version) {
            current.remove(identity);
            versions.remove(identity);
            return Optional.empty();
        }
        return Optional.of(snapshot);
    }

    boolean isCurrent(HighlightSnapshot snapshot) {
        var capture = current.get(snapshot.contextIdentity());
        var version = versions.get(snapshot.contextIdentity());
        return !closed.get()
                && capture != null
                && Objects.equals(version, generation.get())
                && context.isCurrent(capture)
                && !closed.get()
                && Objects.equals(version, generation.get());
    }

    boolean isCurrentOnDisk(HighlightSnapshot snapshot, BooleanSupplier cancelled) {
        var capture = current.get(snapshot.contextIdentity());
        var version = versions.get(snapshot.contextIdentity());
        return !closed.get()
                && capture != null
                && Objects.equals(version, generation.get())
                && context.isCurrentOnDisk(capture, cancelled)
                && !closed.get()
                && Objects.equals(version, generation.get());
    }

    boolean dependenciesCurrent(HighlightSnapshot snapshot) {
        var capture = current.get(snapshot.contextIdentity());
        return !closed.get() && capture != null && context.dependenciesCurrent(capture);
    }

    long generation() {
        return generation.get();
    }

    boolean isGenerationCurrent(long value) {
        return !closed.get() && generation.get() == value;
    }

    boolean runIfGenerationCurrent(long value, Runnable action) {
        synchronized (generationLock) {
            if (closed.get() || generation.get() != value) return false;
            action.run();
            return true;
        }
    }

    boolean isComplete(HighlightSnapshot snapshot) {
        var capture = current.get(snapshot.contextIdentity());
        return capture != null && isCurrent(snapshot) && capture.availability().complete();
    }

    Optional<ProjectHighlightSource> source(HighlightSnapshot snapshot, java.nio.file.Path key) {
        var view = current.get(snapshot.contextIdentity());
        if (view == null || !isCurrent(snapshot)) return Optional.empty();
        return view.sources().stream().filter(source -> source.path().equals(key)).findFirst();
    }

    Optional<ProjectHighlightView> view(HighlightSnapshot snapshot) {
        return isCurrent(snapshot)
                ? Optional.ofNullable(current.get(snapshot.contextIdentity()))
                : Optional.empty();
    }

    boolean currentAfterOpening(
            ProjectHighlightView view,
            ProjectHighlightSource source,
            ProjectDocuments.Document opened) {
        return !closed.get() && context.isCurrentAfterOpening(view, source, opened);
    }

    Optional<p.studio.api.project.SourceRevision> backingVersion(
            p.studio.api.project.ProjectSourceReader.Request request) {
        return closed.get() ? Optional.empty() : context.backingVersion(request);
    }

    java.util.List<p.studio.api.session.ProjectHighlightResource> installedResources(
            HighlightSnapshot snapshot) {
        var view = current.get(snapshot.contextIdentity());
        return view == null || !isCurrent(snapshot)
                ? java.util.List.of()
                : view.installedResources();
    }

    Optional<DiagnosticProjectInputs> projectInputs(HighlightSnapshot snapshot) {
        var view = current.get(snapshot.contextIdentity());
        if (view == null || !isCurrent(snapshot)) return Optional.empty();
        return view.projectInputs()
                .map(input ->
                        new DiagnosticProjectInputs() {
                            public Object identity() {
                                return input.identity();
                            }

                            public Object sessionIdentity() {
                                return input.sessionIdentity();
                            }

                            public AutoCloseable onClose(Runnable callback) {
                                return input.onClose(callback);
                            }

                            public java.nio.file.Path projectRoot() {
                                return input.projectRoot();
                            }

                            public java.util.Set<java.nio.file.Path> files() {
                                return input.files();
                            }

                            public java.util.Set<java.nio.file.Path> symbolicLinks() {
                                return input.symbolicLinks();
                            }

                            public byte[] read(java.nio.file.Path path) throws java.io.IOException {
                                return input.read(path);
                            }
                        });
    }

    private static HighlightSource source(ProjectHighlightSource source) {
        return new HighlightSource(
                source.path(),
                source.text(),
                source.origin(),
                source.name(),
                source.languageId(),
                source.readOnly(),
                source.moduleProject(),
                source.modulePath(),
                HighlightSourceRole.valueOf(source.role().name()));
    }

    @Override
    public void close() throws Exception {
        synchronized (generationLock) {
            closed.set(true);
            generation.incrementAndGet();
        }
        current.clear();
        versions.clear();
        observation.close();
    }
}
