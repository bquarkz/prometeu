package p.studio.app.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.SourceLocation;
import p.studio.compiler.workspaces.ProjectSourceQuery;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.project.SourceText;

/**
 * Opens project and installed sources using the identities exposed by their respective navigators.
 */
public final class CompilerProjectSourceReader implements ProjectSourceReader {
    private final ProjectReference project;
    private final ProjectSourceFileReader files;
    private final CompilerProjectBundledSources installed;

    public CompilerProjectSourceReader(ProjectReference project) {
        this.project = Objects.requireNonNull(project);
        files = new ProjectSourceFileReader(project.rootPath());
        installed = new CompilerProjectBundledSources(project);
    }

    @Override
    public Result read(Request request, BooleanSupplier cancelled) {
        final var checkCancelled = CompilerProjectBundledSources.cancellationCheck(cancelled);
        checkCancelled.run();
        final var result =
                switch (request) {
                    case FileEntry file -> readFile(file, cancelled, checkCancelled);
                    case SolutionSource source -> readSolution(source, cancelled, checkCancelled);
                    case InstalledSource source -> readInstalled(source, cancelled, checkCancelled);
                };
        checkCancelled.run();
        return result;
    }

    @Override
    public Prepared readPrepared(Request request, BooleanSupplier cancelled) {
        final var result = read(request, cancelled);
        if (!(result instanceof Snapshot source)) return new Prepared(result, Optional.empty());
        final var checkCancelled = CompilerProjectBundledSources.cancellationCheck(cancelled);
        try {
            final var initial = SourceTokenPresentation.initial(source, checkCancelled);
            checkCancelled.run();
            return new Prepared(source, initial);
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            // Optional presentation failure must not invalidate an admitted text snapshot.
            checkCancelled.run();
            return new Prepared(source, Optional.empty());
        }
    }

    private Result readFile(FileEntry file, BooleanSupplier cancelled, Runnable checkCancelled) {
        final var staticLanguage = staticLanguage(file.relativePath());
        if (staticLanguage != null) {
            return files.read(file.relativePath(), staticLanguage, cancelled);
        }
        String languageId = "text";
        try {
            final var admission = ProjectSourceQuery.inspectAll(project.rootPath(), checkCancelled);
            if (findAdmitted(
                            admission,
                            location ->
                                    displayPath(location.originalRelativePath())
                                            .equals(file.relativePath()),
                            checkCancelled)
                    .isPresent()) {
                languageId = admission.observation().orElseThrow().languageId();
            }
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            // The local reader can still open a visible text file when compiler admission is
            // unavailable.
        }
        return files.read(file.relativePath(), languageId, cancelled);
    }

    private Result readSolution(
            SolutionSource source, BooleanSupplier cancelled, Runnable checkCancelled) {
        final ProjectSourceQuery.Result admission;
        final Optional<Path> member;
        try {
            admission = ProjectSourceQuery.inspectAll(project.rootPath(), checkCancelled);
            member =
                    findAdmitted(
                            admission,
                            location ->
                                    DocumentRef.forPath(location.canonicalPath())
                                            .value()
                                            .equals(source.sourceId()),
                            checkCancelled);
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            return new Problem(Issue.UNAVAILABLE);
        }
        if (admission.state() == ProjectSourceQuery.State.UNAVAILABLE) {
            return new Problem(Issue.UNAVAILABLE);
        }
        if (member.isEmpty()) {
            return readDependency(source, cancelled, checkCancelled);
        }
        final var path = member.orElseThrow();
        final var staticLanguage = staticLanguage(path.toString());
        final var languageId =
                staticLanguage == null
                        ? admission.observation().orElseThrow().languageId()
                        : staticLanguage;
        return files.readAdmitted(path, languageId, cancelled);
    }

    private Result readDependency(
            SolutionSource source, BooleanSupplier cancelled, Runnable checkCancelled) {
        try {
            final var layout =
                    p.studio.api.project.ProjectDependencyRoots.layoutForProject(
                            project.rootPath());
            for (final var dependency : layout.dependencies()) {
                checkCancelled.run();
                final var admission = ProjectSourceQuery.inspectAll(dependency, checkCancelled);
                final var match =
                        findAdmitted(
                                admission,
                                location ->
                                        DocumentRef.forPath(location.canonicalPath())
                                                .value()
                                                .equals(source.sourceId()),
                                checkCancelled);
                if (match.isEmpty() || admission.observation().isEmpty()) continue;
                final var path = match.orElseThrow();
                if (!path.startsWith(project.rootPath()) || path.equals(project.rootPath()))
                    continue;
                final var result =
                        new ProjectSourceFileReader(dependency)
                                .readAdmitted(
                                        path,
                                        admission.observation().orElseThrow().languageId(),
                                        cancelled);
                if (result instanceof Snapshot snapshot) {
                    final var relative = displayPath(project.rootPath().relativize(path));
                    return new Snapshot(
                            snapshot.id(),
                            relative,
                            Origin.STUDIO_MANAGED,
                            snapshot.languageId(),
                            snapshot.text(),
                            snapshot.format());
                }
                return result;
            }
            return new Problem(Issue.NOT_ADMITTED);
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            return new Problem(Issue.UNAVAILABLE);
        }
    }

    private Result readInstalled(
            InstalledSource source, BooleanSupplier cancelled, Runnable checkCancelled) {
        final Optional<CompilerProjectBundledSources.InstalledMember> member;
        try {
            member = installed.findSource(source.sourceId(), checkCancelled);
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (IOException | RuntimeException unavailable) {
            return new Problem(Issue.UNAVAILABLE);
        }
        if (member.isEmpty()) {
            return new Problem(Issue.NOT_ADMITTED);
        }
        final var selected = member.orElseThrow();
        if (selected.opener().isEmpty()) {
            return new Problem(Issue.UNAVAILABLE);
        }
        checkCancelled.run();
        try (var stream = selected.opener().orElseThrow().open()) {
            final var content = SourceText.readViewer(stream, cancelled);
            final var origin =
                    switch (selected.family()) {
                        case SDK -> Origin.SDK;
                        case CORE -> Origin.CORE;
                    };
            return new Snapshot(
                    source.sourceId(),
                    selected.displayPath(),
                    origin,
                    project.languageId(),
                    content.text(),
                    content.format());
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (SourceText.ReadFailure failure) {
            return new Problem(failure.issue());
        } catch (IOException | RuntimeException failure) {
            return new Problem(Issue.READ_FAILED);
        }
    }

    private static Optional<Path> findAdmitted(
            ProjectSourceQuery.Result query,
            Predicate<SourceLocation> matches,
            Runnable checkCancelled) {
        if (query.observation().isPresent()) {
            for (final var target : query.targets()) {
                checkCancelled.run();
                for (final var file : target.files()) {
                    checkCancelled.run();
                    if (matches.test(file.location())) {
                        return Optional.of(file.location().canonicalPath());
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static String displayPath(Path relative) {
        return relative.toString().replace(relative.getFileSystem().getSeparator(), "/");
    }

    private static String staticLanguage(String path) {
        final var name = path.toLowerCase(Locale.ROOT);
        if (name.endsWith(".json") || name.endsWith(".ndjson")) {
            return "json";
        }
        return name.endsWith(".md") ? "markdown" : null;
    }
}
