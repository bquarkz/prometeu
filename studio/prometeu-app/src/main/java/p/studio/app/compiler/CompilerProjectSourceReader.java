package p.studio.app.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import p.studio.api.project.ProjectDependencyRoots;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.SourceRevision;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.SourceLocation;
import p.studio.compiler.workspaces.ProjectSourceQuery;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.project.SourceText;

/**
 * Opens project and installed sources using the identities exposed by their respective navigators.
 */
public final class CompilerProjectSourceReader
        implements ProjectSourceReader, p.studio.core.session.InstalledDocumentOrigins {
    private final ProjectReference project;
    private final ProjectSourceFileReader files;
    private final CompilerProjectBundledSources installed;
    private InstalledSourceObservations observations;

    public CompilerProjectSourceReader(ProjectReference project) {
        this.project = Objects.requireNonNull(project);
        files = new ProjectSourceFileReader(project.rootPath());
        installed = new CompilerProjectBundledSources(project);
    }

    @Override
    public p.vfs.api.Vfs installedDocumentVfs() {
        return observations().documentVfs();
    }

    @Override
    public Path registerInstalledDocument(String sourceId) throws IOException {
        return observations().registerDocument(sourceId);
    }

    @Override
    public void releaseInstalledDocument(Path path) {
        observations().releaseDocument(path);
    }

    @Override
    public synchronized AutoCloseable observeInstalled(InstalledSource source, Runnable changed) {
        if (observations == null) observations = new InstalledSourceObservations(project);
        return observations.observe(source.sourceId(), changed);
    }

    @Override
    public boolean isCurrentInstalled(
            InstalledSource source, p.studio.api.project.SourceRevision revision) {
        InstalledSourceObservations active;
        synchronized (this) {
            active = observations;
        }
        return active != null && active.isCurrent(source.sourceId(), revision);
    }

    @Override
    public boolean publishCurrentInstalled(
            InstalledSource source,
            p.studio.api.project.SourceRevision revision,
            Runnable publish) {
        InstalledSourceObservations active;
        synchronized (this) {
            active = observations;
        }
        return active != null && active.publishIfCurrent(source.sourceId(), revision, publish);
    }

    private synchronized InstalledSourceObservations observations() {
        if (observations == null) observations = new InstalledSourceObservations(project);
        return observations;
    }

    @Override
    public void close() {
        InstalledSourceObservations active;
        synchronized (this) {
            active = observations;
        }
        if (active != null) active.close();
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
        // PLAN-17: initial presentation is deferred until the replacement editor pipeline is ready.
        return new Prepared(read(request, cancelled), Optional.empty());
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
        var dependency = readDependency(source, cancelled, checkCancelled);
        if (dependency.isPresent()) return dependency.orElseThrow();
        if (member.isEmpty()) {
            return new Problem(
                    admission.state() == ProjectSourceQuery.State.UNAVAILABLE
                            ? Issue.UNAVAILABLE
                            : Issue.NOT_ADMITTED);
        }
        return readLocalMember(admission, member.orElseThrow(), cancelled);
    }

    @Override
    public java.util.Map<SolutionSource, Result> readProjectMembers(
            java.util.Collection<SolutionSource> members, BooleanSupplier cancelled) {
        var check = CompilerProjectBundledSources.cancellationCheck(cancelled);
        var result = new LinkedHashMap<SolutionSource, Result>();
        try {
            var admission = ProjectSourceQuery.inspectAll(project.rootPath(), check);
            var locations = admittedLocations(admission, check);
            for (var request : members) {
                check.run();
                var path = locations.get(request);
                result.put(
                        request,
                        path == null || admission.observation().isEmpty()
                                ? new Problem(Issue.NOT_ADMITTED)
                                : readLocalMember(admission, path, cancelled));
            }
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            for (var request : members) result.put(request, new Problem(Issue.UNAVAILABLE));
        }
        return java.util.Map.copyOf(result);
    }

    private Result readLocalMember(
            ProjectSourceQuery.Result admission, Path path, BooleanSupplier cancelled) {
        var staticLanguage = staticLanguage(path.toString());
        var languageId =
                staticLanguage == null
                        ? admission.observation().orElseThrow().languageId()
                        : staticLanguage;
        return files.readAdmitted(path, languageId, cancelled);
    }

    private static java.util.Map<SolutionSource, Path> admittedLocations(
            ProjectSourceQuery.Result admission, Runnable check) {
        var locations = new java.util.HashMap<SolutionSource, Path>();
        for (var target : admission.targets()) {
            for (var file : target.files()) {
                check.run();
                var path = file.location().canonicalPath();
                locations.put(new SolutionSource(DocumentRef.forPath(path).value()), path);
            }
        }
        return locations;
    }

    @Override
    public Optional<java.util.Set<SolutionSource>> dependencyMembership(
            java.util.Set<SolutionSource> candidates, BooleanSupplier cancelled) {
        if (candidates.isEmpty()) return Optional.of(java.util.Set.of());
        var check = CompilerProjectBundledSources.cancellationCheck(cancelled);
        var result = new HashSet<SolutionSource>();
        try {
            var layout = ProjectDependencyRoots.layoutForProject(project.rootPath());
            for (var dependency : layout.dependencies()) {
                check.run();
                if (candidates.stream()
                        .noneMatch(
                                candidate -> Path.of(candidate.sourceId()).startsWith(dependency)))
                    continue;
                var admission = ProjectSourceQuery.inspectAll(dependency, check);
                if (admission.state() != ProjectSourceQuery.State.COMPLETE) return Optional.empty();
                for (var member : admittedLocations(admission, check).keySet())
                    if (candidates.contains(member)) result.add(member);
            }
            return Optional.of(java.util.Set.copyOf(result));
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    private Optional<Result> readDependency(
            SolutionSource source, BooleanSupplier cancelled, Runnable checkCancelled) {
        try {
            var candidate = Path.of(source.sourceId());
            if (!candidate.isAbsolute() || !candidate.equals(candidate.normalize()))
                return Optional.empty();
            var layout = ProjectDependencyRoots.layoutForProject(project.rootPath());
            for (var dependency : layout.dependencies()) {
                checkCancelled.run();
                if (!candidate.startsWith(dependency)) continue;
                var admission = ProjectSourceQuery.inspectAll(dependency, checkCancelled);
                var match =
                        findAdmitted(
                                admission,
                                location ->
                                        DocumentRef.forPath(location.canonicalPath())
                                                .value()
                                                .equals(source.sourceId()),
                                checkCancelled);
                if (match.isPresent() && admission.observation().isPresent()) {
                    return Optional.of(
                            readDependencyMember(
                                    new ProjectSourceFileReader(dependency),
                                    match.orElseThrow(),
                                    admission.observation().orElseThrow().languageId(),
                                    cancelled));
                }
            }
            return Optional.empty();
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    @Override
    public DependencySources readDependencies(BooleanSupplier cancelled) {
        var check = CompilerProjectBundledSources.cancellationCheck(cancelled);
        var sources = new LinkedHashMap<SolutionSource, DependencySource>();
        var conflicts = new HashSet<SolutionSource>();
        boolean complete = true;
        try {
            check.run();
            var layout = ProjectDependencyRoots.layoutForProject(project.rootPath());
            for (var dependency : layout.dependencies()) {
                check.run();
                var admission = ProjectSourceQuery.inspectAll(dependency, check);
                var scan =
                        new CompilerProjectSolution(dependency, dependency.toString())
                                .project(admission, check);
                complete &=
                        scan.state() == ProjectSolution.State.COMPLETE
                                && scan.organizationFailure().isEmpty();
                var reader = new ProjectSourceFileReader(dependency);
                var groups = new java.util.HashMap<String, ProjectSolution.Group>();
                for (var group : scan.groups()) groups.put(group.id(), group);
                if (scan.occurrences().isEmpty()) continue;
                var language = admission.observation().orElseThrow().languageId();
                for (var occurrence : scan.occurrences()) {
                    check.run();
                    var source = occurrence.source();
                    var request = new SolutionSource(source.id());
                    var path = Path.of(source.id());
                    var read = readDependencyMember(reader, path, language, cancelled);
                    if (!(read instanceof Snapshot snapshot)) {
                        complete = false;
                        continue;
                    }
                    var roles =
                            occurrence.participations().stream()
                                    .flatMap(participation -> participation.role().stream())
                                    .distinct()
                                    .toList();
                    var item =
                            new DependencySource(
                                    snapshot,
                                    occurrence
                                            .groupId()
                                            .map(groups::get)
                                            .flatMap(ProjectSolution.Group::coordinates),
                                    roles.size() == 1
                                            ? Optional.of(roles.getFirst())
                                            : Optional.empty(),
                                    Optional.of(dependency));
                    var previous = sources.putIfAbsent(request, item);
                    if (previous != null && !previous.equals(item)) conflicts.add(request);
                }
            }
        } catch (CancellationException cancelledScan) {
            throw cancelledScan;
        } catch (RuntimeException unavailable) {
            complete = false;
        }
        conflicts.forEach(sources::remove);
        return new DependencySources(complete && conflicts.isEmpty(), sources);
    }

    private Result readDependencyMember(
            ProjectSourceFileReader reader, Path path, String language, BooleanSupplier cancelled) {
        var staticLanguage = staticLanguage(path.toString());
        var result =
                reader.readAdmitted(
                        path, staticLanguage == null ? language : staticLanguage, cancelled);
        if (!(result instanceof Snapshot snapshot)) return result;
        var display =
                path.startsWith(project.rootPath()) ? project.rootPath().relativize(path) : path;
        var revision =
                UUID.nameUUIDFromBytes(
                        (snapshot.id() + "\0" + snapshot.format().sha256())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new Snapshot(
                snapshot.id(),
                displayPath(display),
                Origin.STUDIO_MANAGED,
                snapshot.languageId(),
                snapshot.text(),
                snapshot.format(),
                Optional.of(new SourceRevision(revision, 0)));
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
        return readInstalledMember(source, member.orElseThrow(), cancelled, checkCancelled);
    }

    @Override
    public java.util.Map<String, Result> readInstalledBatch(
            java.util.Collection<String> ids, BooleanSupplier cancelled) {
        var check = CompilerProjectBundledSources.cancellationCheck(cancelled);
        var result = new java.util.LinkedHashMap<String, Result>();
        try {
            var members = installed.findSources(java.util.Set.copyOf(ids), check);
            for (var id : ids) {
                check.run();
                var member = members.get(id);
                result.put(
                        id,
                        member == null
                                ? new Problem(Issue.NOT_ADMITTED)
                                : readInstalledMember(
                                        new InstalledSource(id), member, cancelled, check));
            }
        } catch (CancellationException cancelledScan) {
            throw cancelledScan;
        } catch (IOException | RuntimeException unavailable) {
            for (var id : ids) result.put(id, new Problem(Issue.UNAVAILABLE));
        }
        return java.util.Map.copyOf(result);
    }

    private Result readInstalledMember(
            InstalledSource source,
            CompilerProjectBundledSources.InstalledMember selected,
            BooleanSupplier cancelled,
            Runnable checkCancelled) {
        if (selected.opener().isEmpty()) {
            return new Problem(Issue.UNAVAILABLE);
        }
        checkCancelled.run();
        try {
            var read = observations().readForOpening(source.sourceId());
            var content =
                    SourceText.readViewer(
                            new java.io.ByteArrayInputStream(read.bytes()), cancelled);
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
                    content.format(),
                    Optional.of(
                            new p.studio.api.project.SourceRevision(
                                    read.entry().id(), read.entry().revision())));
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
