package p.studio.core.session;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import p.studio.api.project.*;
import p.studio.api.session.*;

/** Maintains a worker-observed source inventory for editor highlighting. */
final class DefaultProjectHighlightContext implements ProjectHighlightContext {
    private final ProjectReference project;
    private final ProjectDocumentAdapter documents;
    private final ProjectSolution solution;
    private final ProjectBundledSources bundled;
    private final ProjectSourceReader reader;
    private final DependencyIndexInventory dependencyIndices;
    private volatile DependencyIndexInventory.Snapshot dependencySnapshot;
    private final ScheduledExecutorService worker;
    private final ScheduledThreadPoolExecutor dependencyObservations =
            new ScheduledThreadPoolExecutor(
                    1,
                    Thread.ofPlatform().daemon().name("editor-dependency-observation").factory());
    private final Set<DependencyObservation> observedDependencies = new LinkedHashSet<>();
    private ScheduledFuture<?> dependencyPoll;
    private final AutoCloseable documentObservation;
    private final AutoCloseable sourceObservation;
    private final Set<Runnable> listeners = new CopyOnWriteArraySet<>();
    private final Set<Runnable> consultationListeners = new CopyOnWriteArraySet<>();
    private final Set<Runnable> closeListeners = new CopyOnWriteArraySet<>();
    private final Object sessionIdentity = new Object();
    private Map<String, p.vfs.api.VfsSnapshot> inputsVersions;
    private Optional<ProjectAnalysisInputs> inputsCache = Optional.empty();
    private volatile boolean closed;
    private volatile long generation;
    private volatile long dependencyGeneration;
    private volatile ProjectHighlightBackingInventory backingInventory;
    private long inventoryGeneration;
    private Map<String, ProjectHighlightSource> inventory;
    private List<ProjectHighlightResource> inventoryResources = List.of();
    private Map<String, p.vfs.api.VfsSnapshot> inventoryVersions;
    private ProjectBundledSources.Snapshot inventoryCatalogue;
    private boolean inventoryIncomplete;
    private boolean inventorySdkSourcesComplete;
    private ProjectHighlightAvailability inventoryAvailability;
    private ProjectHighlightModuleInventory inventoryModules;
    private Map<String, ProjectHighlightSource> missingProjectSources;
    private final Map<String, AutoCloseable> installedLeases = new ConcurrentHashMap<>();

    DefaultProjectHighlightContext(
            ProjectReference project,
            ProjectDocumentAdapter documents,
            ProjectSolution solution,
            ProjectBundledSources bundled,
            ProjectSourceReader reader) {
        this(
                project,
                documents,
                solution,
                bundled,
                reader,
                () -> ProjectDependencyRoots.layoutForProject(project.rootPath()).dependencies());
    }

    DefaultProjectHighlightContext(
            ProjectReference project,
            ProjectDocumentAdapter documents,
            ProjectSolution solution,
            ProjectBundledSources bundled,
            ProjectSourceReader reader,
            java.util.function.Supplier<List<Path>> dependencyRoots) {
        this.project = project;
        this.documents = documents;
        this.solution = solution;
        this.bundled = bundled;
        this.reader = reader;
        this.dependencyIndices = new DependencyIndexInventory(dependencyRoots);
        dependencyObservations.setRemoveOnCancelPolicy(true);
        dependencyObservations.setKeepAliveTime(2, TimeUnit.SECONDS);
        dependencyObservations.allowCoreThreadTimeOut(true);
        documentObservation = documents.observeHighlightDocuments(this::changed);
        worker =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    var thread = new Thread(r, "project-highlight-inventory");
                    thread.setDaemon(true);
                    return thread;
                });
        sourceObservation =
                documents.observeHighlightSources((origin, snapshot) -> sourcesChanged());
        worker.scheduleWithFixedDelay(this::refresh, 0, 500, TimeUnit.MILLISECONDS);
    }

    private void changed() {
        synchronized (this) {
            generation++;
        }
        notifyChanged(true);
    }

    private void sourcesChanged() {
        boolean notify;
        synchronized (this) {
            if (closed) return;
            notify = inventory != null;
            inventory = null;
            backingInventory = null;
            generation++;
            dependencyGeneration++;
            inventoryGeneration++;
        }
        if (!notify) return;
        notifyChanged(true);
    }

    private void publishDependencyInputs(DependencyIndexInventory.Snapshot next) {
        boolean notify;
        boolean rootsChanged;
        synchronized (this) {
            var previous = dependencySnapshot;
            if (closed || Objects.equals(previous, next)) return;
            dependencySnapshot = next;
            documents.configureHighlightDocumentationIndices(
                    next.roots().stream()
                            .filter(path -> path.startsWith(project.rootPath()))
                            .map(path ->
                                    project.rootPath()
                                            .relativize(
                                                    path.resolve(DependencyIndexInventory.INDEX)))
                            .collect(java.util.stream.Collectors.toUnmodifiableSet()));
            notify = previous != null;
            rootsChanged =
                    previous != null && !previous.admittedRoots().equals(next.admittedRoots());
            if (notify) dependencyGeneration++;
        }
        if (notify) notifyChanged(rootsChanged);
    }

    private void refresh() {
        try {
            var next = dependencyIndices.capture();
            publishDependencyInputs(next);
        } catch (java.io.IOException | RuntimeException unavailable) {
            var next = dependencyIndices.unavailableSnapshot();
            publishDependencyInputs(next);
        }
        long before;
        synchronized (this) {
            before = inventoryGeneration;
        }
        var versions = documents.highlightSourceSnapshots();

        try {
            var catalogue = bundled.scan(() -> closed);
            boolean invalidated = false;
            synchronized (this) {
                if (closed || inventoryGeneration != before) return;
                boolean unchanged =
                        inventory != null
                                && versions.equals(inventoryVersions)
                                && catalogue.equals(inventoryCatalogue);
                if (unchanged && !inventoryIncomplete) return;
                if (inventory != null && !unchanged) {
                    inventory = null;
                    backingInventory = null;
                    generation++;
                    dependencyGeneration++;
                    invalidated = true;
                }
                before = inventoryGeneration;
            }
            if (invalidated) notifyChanged(true);
            var sources = new LinkedHashMap<String, ProjectHighlightSource>();
            var ambiguous = new HashSet<String>();
            var missingMetadata = new LinkedHashMap<String, ProjectHighlightSource>();
            var scan = solution.scan(() -> closed);
            boolean projectComplete =
                    scan.state() == ProjectSolution.State.COMPLETE
                            && !(versions.containsKey("project")
                                    && versions.get("project").degraded());
            boolean solutionEnumerated = projectComplete && scan.organizationFailure().isEmpty();
            var expectedSurfaces =
                    new HashMap<
                            ProjectHighlightModuleInventory.Module,
                            Set<ProjectSourceReader.Request>>();
            var enumeratedFamilies = new HashSet<String>();
            var missing = new ArrayList<String>();
            var families = new LinkedHashMap<String, Boolean>();
            for (var family : ProjectBundledSources.Family.values())
                families.put(family.name(), false);
            var groups = new HashMap<String, ProjectSolution.Group>();
            for (var group : scan.groups()) groups.put(group.id(), group);
            var projectReads =
                    reader.readProjectMembers(
                            scan.occurrences().stream()
                                    .map(occurrence ->
                                            new ProjectSourceReader.SolutionSource(
                                                    occurrence.source().id()))
                                    .distinct()
                                    .toList(),
                            () -> closed);
            for (var occurrence : scan.occurrences()) {
                var source = occurrence.source();
                var request = new ProjectSourceReader.SolutionSource(source.id());
                var coordinates =
                        occurrence
                                .groupId()
                                .map(groups::get)
                                .flatMap(ProjectSolution.Group::coordinates);
                var roles =
                        occurrence.participations().stream()
                                .map(ProjectSolution.Participation::role)
                                .flatMap(Optional::stream)
                                .distinct()
                                .toList();
                if (roles.contains(ProjectSolution.SourceRole.MODULE_SURFACE)) {
                    if (coordinates.isEmpty()) solutionEnumerated = false;
                    else {
                        var module = coordinates.orElseThrow();
                        ProjectHighlightModuleInventory.include(
                                expectedSurfaces,
                                new ProjectHighlightModuleInventory.Module(
                                        ProjectHighlightModuleInventory.SOLUTION,
                                        module.owner(),
                                        module.segments()),
                                request);
                    }
                }
                try {
                    var read = projectReads.get(request);
                    if (!(read instanceof ProjectSourceReader.Snapshot snapshot))
                        throw new IllegalStateException();
                    if (snapshot.origin() == ProjectSourceReader.Origin.PROJECT) {
                        var bytes = documents.readHighlightProjectSource(snapshot.path());
                        var decoder = java.nio.charset.StandardCharsets.UTF_8.newDecoder();
                        var text = decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                        if (text.startsWith("\ufeff")) text = text.substring(1);
                        text = text.replace("\r\n", "\n").replace('\r', '\n');
                        snapshot =
                                new ProjectSourceReader.Snapshot(
                                        snapshot.id(),
                                        snapshot.path(),
                                        snapshot.origin(),
                                        snapshot.languageId(),
                                        text,
                                        snapshot.format(),
                                        snapshot.revision());
                    }
                    var role =
                            roles.size() == 1
                                    ? ProjectHighlightSourceRole.valueOf(roles.getFirst().name())
                                    : ProjectHighlightSourceRole.UNKNOWN;
                    var id = key(snapshot.origin(), snapshot.id());
                    var candidate =
                            convert(
                                    snapshot,
                                    coordinates
                                            .map(
                                                    p.studio.api.project.ProjectGroupCoordinates
                                                            ::owner)
                                            .orElse(null),
                                    coordinates
                                            .map(
                                                    p.studio.api.project.ProjectGroupCoordinates
                                                            ::segments)
                                            .orElse(List.of()),
                                    role,
                                    request);
                    var previous = sources.get(id);
                    if (previous != null
                            && (!Objects.equals(previous.moduleProject(), candidate.moduleProject())
                                    || !previous.modulePath().equals(candidate.modulePath())
                                    || previous.role() != candidate.role())) ambiguous.add(id);
                    if (ambiguous.contains(id))
                        candidate =
                                new ProjectHighlightSource(
                                        candidate.path(),
                                        candidate.text(),
                                        candidate.origin(),
                                        candidate.name(),
                                        candidate.languageId(),
                                        candidate.readOnly(),
                                        null,
                                        List.of(),
                                        ProjectHighlightSourceRole.UNKNOWN,
                                        candidate.sourceId(),
                                        candidate.request(),
                                        candidate.revision());
                    sources.put(id, candidate);
                } catch (java.io.IOException | RuntimeException failure) {
                    projectComplete = false;
                    missing.add(source.id());
                    var path = Path.of(source.relativePath());
                    if (!path.isAbsolute()) path = project.rootPath().resolve(path);
                    missingMetadata.put(
                            key(ProjectSourceReader.Origin.PROJECT, source.id()),
                            new ProjectHighlightSource(
                                    path,
                                    "",
                                    "PROJECT",
                                    source.name(),
                                    project.languageId(),
                                    false,
                                    coordinates.map(ProjectGroupCoordinates::owner).orElse(null),
                                    coordinates
                                            .map(ProjectGroupCoordinates::segments)
                                            .orElse(List.of()),
                                    roles.size() == 1
                                            ? ProjectHighlightSourceRole.valueOf(
                                                    roles.getFirst().name())
                                            : ProjectHighlightSourceRole.UNKNOWN,
                                    Optional.of(source.id()),
                                    Optional.of(request),
                                    Optional.empty()));
                }
            }
            var installedIds = new HashSet<String>();
            for (var root : catalogue.roots())
                if (root.state() == ProjectBundledSources.State.AVAILABLE)
                    for (var module : root.modules()) {
                        for (var source : module.sources()) installedIds.add(source.id());
                        for (var resource : module.resources()) installedIds.add(resource.id());
                    }
            for (var id : installedLeases.keySet()) {
                if (!installedIds.contains(id)) {
                    var lease = installedLeases.remove(id);
                    if (lease != null)
                        try {
                            lease.close();
                        } catch (Exception ignored) {
                        }
                }
            }
            boolean incomplete = false;
            var completeSourceFamilies = EnumSet.noneOf(ProjectBundledSources.Family.class);
            boolean installedSourcesComplete = true;
            boolean installedDegraded =
                    versions.containsKey("installed") && versions.get("installed").degraded();
            for (var root : catalogue.roots()) {
                if (root.state() != ProjectBundledSources.State.AVAILABLE) continue;
                for (var module : root.modules()) {
                    for (var source : module.sources()) if (!observeInstalled(source.id())) return;
                    for (var resource : module.resources())
                        if (!observeInstalled(resource.id())) return;
                }
            }
            var installedReads = reader.readInstalledBatch(installedIds, () -> closed);
            var installedResources = new ArrayList<ProjectHighlightResource>();
            for (var root : catalogue.roots()) {
                if (root.state() != ProjectBundledSources.State.AVAILABLE) continue;
                String family = root.family().name();
                if (!installedDegraded) enumeratedFamilies.add(family);
                var familySources = new LinkedHashMap<String, ProjectHighlightSource>();
                boolean familyIncomplete = installedDegraded;
                for (var module : root.modules())
                    for (var source : module.sources()) {
                        var request = new ProjectSourceReader.InstalledSource(source.id());
                        if (source.role() == ProjectBundledSources.Role.MODULE_SURFACE)
                            ProjectHighlightModuleInventory.include(
                                    expectedSurfaces,
                                    new ProjectHighlightModuleInventory.Module(
                                            family,
                                            family.toLowerCase(Locale.ROOT),
                                            module.pathSegments()),
                                    request);
                        try {
                            if (closed) {
                                var lease = installedLeases.remove(source.id());
                                if (lease != null)
                                    try {
                                        lease.close();
                                    } catch (Exception ignored) {
                                    }
                                return;
                            }
                            var read = installedReads.get(source.id());
                            if (!(read instanceof ProjectSourceReader.Snapshot snapshot)
                                    || !snapshot.id().equals(source.id())
                                    || !snapshot.origin().name().equals(family)) {
                                familyIncomplete = true;
                                missing.add(source.id());
                                continue;
                            }
                            familySources.put(
                                    key(snapshot.origin(), snapshot.id()),
                                    convert(
                                            snapshot,
                                            root.family().name().toLowerCase(Locale.ROOT),
                                            module.pathSegments(),
                                            ProjectHighlightSourceRole.valueOf(
                                                    source.role().name()),
                                            request));
                        } catch (RuntimeException failure) {
                            familyIncomplete = true;
                            missing.add(source.id());
                        }
                    }
                installedSourcesComplete &= !familyIncomplete;
                if (!familyIncomplete) completeSourceFamilies.add(root.family());
                for (var module : root.modules()) {
                    for (var resource : module.resources()) {
                        var read = installedReads.get(resource.id());
                        if (!(read instanceof ProjectSourceReader.Snapshot snapshot)
                                || !snapshot.id().equals(resource.id())
                                || !snapshot.origin().name().equals(root.family().name())
                                || snapshot.revision().isEmpty()) {
                            familyIncomplete = true;
                            missing.add(resource.id());
                            continue;
                        }
                        installedResources.add(
                                new ProjectHighlightResource(
                                        resource.id(),
                                        root.family().name().toLowerCase(Locale.ROOT),
                                        module.pathSegments(),
                                        resource.name(),
                                        snapshot.text(),
                                        snapshot.revision().orElseThrow()));
                    }
                }
                families.put(root.family().name(), !familyIncomplete);
                if (familyIncomplete) incomplete = true;
                sources.putAll(familySources);
            }
            var availability =
                    new ProjectHighlightAvailability(
                            projectComplete,
                            families,
                            missing,
                            projectComplete && solutionEnumerated && installedSourcesComplete);
            var moduleInventory =
                    new ProjectHighlightModuleInventory(
                            solutionEnumerated, enumeratedFamilies, expectedSurfaces);
            incomplete |= !availability.complete() || !solutionEnumerated;
            boolean sdkSourcesComplete =
                    completeSourceFamilies.size() == ProjectBundledSources.Family.values().length;
            boolean different;
            if (!versions.equals(documents.highlightSourceSnapshots())) return;
            synchronized (this) {
                if (closed || inventoryGeneration != before) return;
                different =
                        !sources.equals(inventory)
                                || !installedResources.equals(inventoryResources)
                                || !catalogue.equals(inventoryCatalogue)
                                || sdkSourcesComplete != inventorySdkSourcesComplete
                                || !availability.equals(inventoryAvailability)
                                || !moduleInventory.equals(inventoryModules)
                                || !missingMetadata.equals(missingProjectSources);
                inventory = Map.copyOf(sources);
                inventoryResources = List.copyOf(installedResources);
                inventoryVersions = versions;
                backingInventory =
                        new ProjectHighlightBackingInventory(inventory, Map.copyOf(versions));
                inventoryCatalogue = catalogue;
                inventoryIncomplete = incomplete;
                inventorySdkSourcesComplete = sdkSourcesComplete;
                inventoryAvailability = availability;
                inventoryModules = moduleInventory;
                missingProjectSources = Map.copyOf(missingMetadata);
                if (different) {
                    generation++;
                    dependencyGeneration++;
                }
            }
            if (different) notifyChanged(true);
        } catch (RuntimeException failure) {
            boolean different;
            synchronized (this) {
                different = inventory != null;
                inventory = null;
                backingInventory = null;
                if (different) {
                    generation++;
                    dependencyGeneration++;
                }
            }
            if (different) notifyChanged(true);
        }
    }

    private boolean observeInstalled(String id) {
        synchronized (this) {
            if (closed) return false;
            if (installedLeases.containsKey(id)) return true;
        }
        var lease =
                reader.observeInstalled(
                        new ProjectSourceReader.InstalledSource(id), this::sourcesChanged);
        synchronized (this) {
            if (!closed) {
                installedLeases.put(id, lease);
                return true;
            }
        }
        try {
            lease.close();
        } catch (Exception ignored) {
        }
        return false;
    }

    private ProjectHighlightSource convert(
            ProjectSourceReader.Snapshot source,
            String moduleProject,
            List<String> modulePath,
            ProjectHighlightSourceRole role,
            ProjectSourceReader.Request originalRequest) {
        var path = Path.of(source.path());
        var name = path.getFileName().toString();
        if (source.origin() == ProjectSourceReader.Origin.SDK
                || source.origin() == ProjectSourceReader.Origin.CORE) {
            var encoded =
                    Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(
                                    source.id().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            path =
                    project.rootPath()
                            .resolve(".highlight-installed")
                            .resolve(source.origin().name())
                            .resolve(encoded);
        } else if (!path.isAbsolute()) path = project.rootPath().resolve(path);
        return new ProjectHighlightSource(
                path,
                source.text(),
                source.origin().name(),
                name,
                source.languageId(),
                source.origin() != ProjectSourceReader.Origin.PROJECT,
                moduleProject,
                modulePath,
                role,
                Optional.of(source.id()),
                Optional.of(originalRequest),
                source.revision());
    }

    private static String key(ProjectSourceReader.Origin origin, String id) {
        return origin.name() + "\0" + id;
    }

    @Override
    public Optional<ProjectHighlightView> capture(
            ProjectDocuments.Document target, BooleanSupplier cancelled) {
        return captureSource(
                Objects.requireNonNull(target), null, null, CaptureKind.DOCUMENT, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureInstalled(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        Objects.requireNonNull(request);
        if (!(request instanceof ProjectSourceReader.InstalledSource)) return Optional.empty();
        return captureSource(null, request, null, CaptureKind.DOCUMENT, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureProject(BooleanSupplier cancelled) {
        return captureProject(EnumSet.allOf(ProjectHighlightScope.class), cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureProject(
            Set<ProjectHighlightScope> scopes, BooleanSupplier cancelled) {
        return captureSource(null, null, Set.copyOf(scopes), CaptureKind.DOCUMENT, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureHover(
            ProjectDocuments.Document target, BooleanSupplier cancelled) {
        return captureSource(
                Objects.requireNonNull(target), null, null, CaptureKind.HOVER, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureHover(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        if (!(request instanceof ProjectSourceReader.InstalledSource)
                && !(request instanceof ProjectSourceReader.SolutionSource))
            return Optional.empty();
        return captureSource(null, request, null, CaptureKind.HOVER, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureConsultation(
            ProjectDocuments.Document target, BooleanSupplier cancelled) {
        return captureSource(
                Objects.requireNonNull(target), null, null, CaptureKind.CONSULTATION, cancelled);
    }

    @Override
    public Optional<ProjectHighlightView> captureConsultation(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        if (!(request instanceof ProjectSourceReader.InstalledSource)
                && !(request instanceof ProjectSourceReader.SolutionSource))
            return Optional.empty();
        return captureSource(null, request, null, CaptureKind.CONSULTATION, cancelled);
    }

    private enum CaptureKind {
        DOCUMENT,
        HOVER,
        CONSULTATION
    }

    private Optional<ProjectHighlightView> captureSource(
            ProjectDocuments.Document target,
            ProjectSourceReader.Request readOnlyTarget,
            Set<ProjectHighlightScope> scopes,
            CaptureKind kind,
            BooleanSupplier cancelled) {
        boolean projectWide = scopes != null;
        boolean includeDependencies = kind != CaptureKind.DOCUMENT;
        long version;
        Map<String, ProjectHighlightSource> base;
        Map<String, p.vfs.api.VfsSnapshot> versions;
        ProjectHighlightAvailability availability;
        ProjectHighlightModuleInventory moduleInventory;
        Map<String, ProjectHighlightSource> missingMetadata;
        DependencyIndexInventory.Snapshot dependencyView;
        synchronized (this) {
            if (closed || inventory == null) return Optional.empty();
            version = generation;
            base = inventory;
            versions = inventoryVersions;
            availability = inventoryAvailability;
            moduleInventory = inventoryModules;
            missingMetadata = missingProjectSources;
            dependencyView = dependencySnapshot;
        }
        if (dependencyView == null
                || cancelled.getAsBoolean()
                || (target != null && (!target.bound() || !target.available())))
            return Optional.empty();
        var lifecycle = documents.highlightLifecycle();
        if ((lifecycle & 1) != 0) return Optional.empty();
        var stamps = documents.highlightDocumentStamps();
        var open = documents.highlightDocuments();
        if (target != null && !open.contains(target)) return Optional.empty();
        var sources = new LinkedHashMap<String, ProjectHighlightSource>();
        base.forEach((key, source) -> {
            if (!projectWide || scopes.contains(ProjectHighlightView.scopeOf(source))) {
                sources.put(key, source);
            }
        });
        var projectVersion = versions.get("project");
        if (projectVersion != null) {
            sources.replaceAll((key, source) -> {
                if (ProjectHighlightView.scopeOf(source) != ProjectHighlightScope.PROJECT
                        || !source.path().startsWith(project.rootPath())) return source;
                var entry =
                        projectVersion.entries().get(project.rootPath().relativize(source.path()));
                if (entry == null || entry.kind() != p.vfs.api.VfsEntryKind.FILE) return source;
                return new ProjectHighlightSource(
                        source.path(),
                        source.text(),
                        source.origin(),
                        source.name(),
                        source.languageId(),
                        source.readOnly(),
                        source.moduleProject(),
                        source.modulePath(),
                        source.role(),
                        source.sourceId(),
                        source.request(),
                        source.revision(),
                        Optional.of(new ProjectHighlightFileVersion(entry.id(), entry.revision())),
                        Optional.empty());
            });
        }
        for (var document : open) {
            if (!document.bound() || document.sourceId() == null) continue;
            var origin = documents.highlightOrigin(document);
            if (origin.isEmpty()) continue;
            var key = key(origin.get(), document.sourceId());
            var old = sources.get(key);
            if (old == null) old = missingMetadata.get(key);
            if (old != null && projectWide && !scopes.contains(ProjectHighlightView.scopeOf(old)))
                continue;
            if (old != null)
                sources.put(
                        key,
                        new ProjectHighlightSource(
                                old.path(),
                                document.text(),
                                old.origin(),
                                old.name(),
                                old.languageId(),
                                old.readOnly(),
                                old.moduleProject(),
                                old.modulePath(),
                                old.role(),
                                old.sourceId(),
                                old.request(),
                                old.revision(),
                                old.fileVersion(),
                                Optional.of(document)));
        }
        var ownershipCandidates = new HashSet<ProjectSourceReader.SolutionSource>();
        if (includeDependencies || projectWide && scopes.contains(ProjectHighlightScope.PROJECT)) {
            for (var source : sources.values()) {
                if (source.request().orElse(null)
                                instanceof ProjectSourceReader.SolutionSource request
                        && dependencyView.roots().stream().anyMatch(source.path()::startsWith)) {
                    ownershipCandidates.add(request);
                }
            }
        }
        var ownedByDependencies =
                ownershipCandidates.isEmpty()
                        ? Optional.of(Set.<ProjectSourceReader.SolutionSource>of())
                        : reader.dependencyMembership(ownershipCandidates, cancelled);
        var excluded = ownedByDependencies.orElse(ownershipCandidates);
        sources.values()
                .removeIf(source ->
                        source.request().orElse(null)
                                        instanceof ProjectSourceReader.SolutionSource request
                                && excluded.contains(request));
        ProjectSourceReader.DependencySources dependencySources = null;
        var dependencyMembers = new HashSet<ProjectHighlightSource>();
        if (includeDependencies
                || projectWide && scopes.contains(ProjectHighlightScope.DEPENDENCIES)) {
            dependencySources = reader.readDependencies(cancelled);
            for (var entry : dependencySources.sources().entrySet()) {
                if (cancelled.getAsBoolean()) return Optional.empty();
                var dependency = entry.getValue();
                var source =
                        convert(
                                dependency.snapshot(),
                                dependency
                                        .coordinates()
                                        .map(ProjectGroupCoordinates::owner)
                                        .orElse(null),
                                dependency
                                        .coordinates()
                                        .map(ProjectGroupCoordinates::segments)
                                        .orElse(List.of()),
                                dependency
                                        .role()
                                        .map(role ->
                                                ProjectHighlightSourceRole.valueOf(role.name()))
                                        .orElse(ProjectHighlightSourceRole.UNKNOWN),
                                entry.getKey());
                dependencyMembers.add(source);
                sources.put("dependency\0" + entry.getKey().sourceId(), source);
            }
        }
        ProjectHighlightSource targetSource = null;
        if (target != null) {
            var origin = documents.highlightOrigin(target);
            targetSource =
                    origin.isEmpty() || target.sourceId() == null
                            ? null
                            : sources.get(key(origin.get(), target.sourceId()));
        } else if (readOnlyTarget != null) {
            var matches =
                    sources.values().stream()
                            .filter(source ->
                                    source.readOnly()
                                            && (!(readOnlyTarget
                                                            instanceof
                                                            ProjectSourceReader.SolutionSource)
                                                    || dependencyMembers.contains(source)
                                                            && source.revision().isPresent())
                                            && source.request()
                                                    .filter(readOnlyTarget::equals)
                                                    .isPresent())
                            .toList();
            if (matches.size() != 1) return Optional.empty();
            targetSource = matches.getFirst();
            target =
                    new ProjectDocuments.Document(
                            targetSource.name(),
                            targetSource.path().toString(),
                            targetSource.languageId(),
                            null,
                            0,
                            targetSource.text(),
                            false,
                            true,
                            targetSource.sourceId().orElse(null));
        }
        if (!versions.equals(documents.highlightSourceSnapshots())
                || !open.equals(documents.highlightDocuments())
                || !stamps.equals(documents.highlightDocumentStamps())
                || lifecycle != documents.highlightLifecycle()) return Optional.empty();
        synchronized (this) {
            if (closed
                    || cancelled.getAsBoolean()
                    || generation != version
                    || (!projectWide && targetSource == null)
                    || !dependencyInputsCurrent(
                            projectWide, scopes, kind != CaptureKind.CONSULTATION, dependencyView))
                return Optional.empty();
            var captured =
                    new ProjectHighlightCapturedView(
                            this,
                            version,
                            dependencyGeneration,
                            target,
                            targetSource,
                            List.copyOf(sources.values()),
                            projectWide || kind == CaptureKind.CONSULTATION
                                    ? List.of()
                                    : inventoryResources,
                            kind == CaptureKind.CONSULTATION ? List.of() : dependencyView.indices(),
                            dependencyView,
                            !projectWide && kind != CaptureKind.CONSULTATION,
                            projectWide || kind == CaptureKind.CONSULTATION
                                    ? Optional.empty()
                                    : projectInputs(versions),
                            includeDependencies
                                            && (dependencySources == null
                                                    || !dependencySources.complete()
                                                    || ownedByDependencies.isEmpty())
                                    ? new ProjectHighlightAvailability(
                                            false,
                                            availability.familyComplete(),
                                            availability.missingSources(),
                                            false)
                                    : availability,
                            moduleInventory,
                            inventorySdkSourcesComplete,
                            projectWide ? scopes : Set.of(),
                            Optional.ofNullable(dependencySources),
                            dependencyMembers,
                            ownershipCandidates,
                            ownedByDependencies,
                            open,
                            versions,
                            lifecycle,
                            stamps);
            return Optional.of(captured);
        }
    }

    private boolean dependencyInputsCurrent(
            boolean projectWide,
            Set<ProjectHighlightScope> scopes,
            boolean requireIndices,
            DependencyIndexInventory.Snapshot captured) {
        var current = dependencySnapshot;
        if (!projectWide && !requireIndices)
            return current != null && current.admittedRoots().equals(captured.admittedRoots());
        return projectWide
                ? !scopes.contains(ProjectHighlightScope.PROJECT)
                        || current != null
                                && current.admittedRoots().equals(captured.admittedRoots())
                : Objects.equals(captured, current);
    }

    private synchronized Optional<ProjectAnalysisInputs> projectInputs(
            Map<String, p.vfs.api.VfsSnapshot> versions) {
        if (versions.equals(inputsVersions)) return inputsCache;
        var baseline = versions.get("project");
        inputsVersions = versions;
        if (baseline == null || baseline.degraded()) {
            inputsCache = Optional.empty();
            return inputsCache;
        }
        var files = new HashSet<Path>();
        var links = new HashSet<Path>();
        baseline.entries()
                .values()
                .forEach(entry -> {
                    if (entry.kind() == p.vfs.api.VfsEntryKind.FILE) files.add(entry.path());
                    if (entry.kind() == p.vfs.api.VfsEntryKind.SYMLINK) links.add(entry.path());
                });
        var immutableFiles = Set.copyOf(files);
        var immutableLinks = Set.copyOf(links);
        var identity = List.of(sessionIdentity, baseline.revision());
        inputsCache =
                Optional.of(
                        new ProjectAnalysisInputs() {
                            public Object identity() {
                                return identity;
                            }

                            public Object sessionIdentity() {
                                return sessionIdentity;
                            }

                            public AutoCloseable onClose(Runnable callback) {
                                synchronized (DefaultProjectHighlightContext.this) {
                                    if (!closed) {
                                        closeListeners.add(callback);
                                        return () -> closeListeners.remove(callback);
                                    }
                                }
                                callback.run();
                                return () -> {};
                            }

                            public Path projectRoot() {
                                return project.rootPath();
                            }

                            public Set<Path> files() {
                                return immutableFiles;
                            }

                            public Set<Path> symbolicLinks() {
                                return immutableLinks;
                            }

                            public byte[] read(Path path) throws java.io.IOException {
                                if (!immutableFiles.contains(path)
                                        || closed
                                        || !versions.equals(documents.highlightSourceSnapshots()))
                                    throw new java.io.IOException(
                                            "Project analysis inputs are no longer current");
                                var bytes = documents.readHighlightProjectSource(path.toString());
                                if (closed
                                        || !versions.equals(documents.highlightSourceSnapshots()))
                                    throw new java.io.IOException(
                                            "Project analysis inputs changed during read");
                                return bytes;
                            }
                        });
        return inputsCache;
    }

    @Override
    public boolean isCurrent(ProjectHighlightView view) {
        if (!(view instanceof ProjectHighlightCapturedView v) || v.owner() != this) return false;
        if (closed
                || v.generation() != generation
                || !dependencyInputsCurrent(
                        v.target() == null,
                        v.scopes(),
                        v.requireDependencyIndices(),
                        v.dependencySnapshot())) return false;
        if (v.lifecycle() != documents.highlightLifecycle()
                || !v.documentStamps().equals(documents.highlightDocumentStamps())
                || !v.versions().equals(documents.highlightSourceSnapshots())
                || v.lifecycle() != documents.highlightLifecycle()) return false;
        for (var resource : v.installedResources()) {
            if (!reader.isCurrentInstalled(
                    new ProjectSourceReader.InstalledSource(resource.sourceId()),
                    resource.revision())) return false;
        }
        return !closed && v.generation() == generation;
    }

    @Override
    public boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return false;
        try {
            documents.refreshHighlightSources();
        } catch (java.io.IOException | RuntimeException failure) {
            return false;
        }
        if (!(view instanceof ProjectHighlightCapturedView captured)
                || captured.owner() != this
                || (captured.requireDependencyIndices()
                        && !dependencyIndices.isCurrent(captured.dependencySnapshot())))
            return false;
        if ((captured.scopes().contains(ProjectHighlightScope.PROJECT)
                        || captured.target() != null && captured.dependencySources().isPresent())
                && !dependencyIndices
                        .currentRoots()
                        .equals(captured.dependencySnapshot().admittedRoots())) return false;
        if (!captured.ownershipCandidates().isEmpty()
                && !captured.ownedByDependencies()
                        .equals(
                                reader.dependencyMembership(
                                        captured.ownershipCandidates(), cancelled))) return false;
        if (captured.dependencySources().isPresent()
                && !captured.dependencySources()
                        .orElseThrow()
                        .equals(reader.readDependencies(cancelled))) return false;
        var installedVersions = new LinkedHashMap<String, SourceRevision>();
        for (var resource : captured.installedResources()) {
            installedVersions.put(resource.sourceId(), resource.revision());
        }
        if (captured.target() == null && captured.scopes().contains(ProjectHighlightScope.SDK)) {
            for (var source : captured.sources()) {
                if (source.request().orElse(null)
                                instanceof ProjectSourceReader.InstalledSource installed
                        && source.revision().isPresent()) {
                    installedVersions.put(installed.sourceId(), source.revision().orElseThrow());
                }
            }
        }
        if (!installedVersions.isEmpty()) {
            var refreshed = reader.readInstalledBatch(installedVersions.keySet(), cancelled);
            for (var expected : installedVersions.entrySet()) {
                var value = refreshed.get(expected.getKey());
                if (!(value instanceof ProjectSourceReader.Snapshot snapshot)
                        || !snapshot.revision().equals(Optional.of(expected.getValue())))
                    return false;
            }
        }
        return !cancelled.getAsBoolean() && isCurrent(view);
    }

    private static final class DependencyObservation {
        private final ProjectSourceReader.DependencySources expected;
        private final Runnable invalidated;

        DependencyObservation(
                ProjectSourceReader.DependencySources expected, Runnable invalidated) {
            this.expected = expected;
            this.invalidated = invalidated;
        }
    }

    @Override
    public synchronized AutoCloseable observeDependencySources(
            ProjectHighlightView view, Runnable invalidated) {
        if (closed
                || !(view instanceof ProjectHighlightCapturedView captured)
                || captured.owner() != this
                || captured.dependencySources().isEmpty()
                || captured.dependencySnapshot().admittedRoots().filter(List::isEmpty).isPresent()
                        && captured.dependencySources().orElseThrow().sources().isEmpty())
            return () -> {};
        var observation =
                new DependencyObservation(captured.dependencySources().orElseThrow(), invalidated);
        observedDependencies.add(observation);
        if (dependencyPoll == null) {
            dependencyPoll =
                    dependencyObservations.scheduleWithFixedDelay(
                            this::pollDependencySources, 0, 2, TimeUnit.SECONDS);
        }
        return () -> releaseDependencyObservation(observation);
    }

    private synchronized boolean releaseDependencyObservation(DependencyObservation observation) {
        boolean removed = observedDependencies.remove(observation);
        if (observedDependencies.isEmpty() && dependencyPoll != null) {
            dependencyPoll.cancel(false);
            dependencyPoll = null;
        }
        return removed;
    }

    private void pollDependencySources() {
        List<DependencyObservation> observers;
        synchronized (this) {
            if (closed || observedDependencies.isEmpty()) return;
            observers = List.copyOf(observedDependencies);
        }
        ProjectSourceReader.DependencySources current;
        try {
            current =
                    reader.readDependencies(() -> closed || Thread.currentThread().isInterrupted());
        } catch (RuntimeException unavailable) {
            current = null;
        }
        for (var observation : observers) {
            if (!observation.expected.equals(current)
                    && releaseDependencyObservation(observation)
                    && !closed) {
                try {
                    observation.invalidated.run();
                } catch (RuntimeException ignored) {
                    // Keep the remaining observations active.
                }
            }
        }
    }

    @Override
    public boolean dependenciesCurrent(ProjectHighlightView view) {
        return dependenciesCurrent(view, () -> {});
    }

    boolean dependenciesCurrent(ProjectHighlightView view, Runnable afterObservation) {
        long validatingGeneration = generation;
        if (!(view instanceof ProjectHighlightCapturedView v)
                || v.owner() != this
                || closed
                || dependencyGeneration != v.dependencyGeneration()
                || v.target() == null) return false;
        long lifecycle = documents.highlightLifecycle();
        if (lifecycle != v.lifecycle()
                || (lifecycle & 1) != 0
                || !v.versions().equals(documents.highlightSourceSnapshots())) return false;
        var target =
                documents.highlightDocument(
                        v.target().binding(), v.target().sourceId(), v.targetSource().origin());
        if (target.isEmpty() || !v.documentStamps().containsKey(target.get())) return false;
        var current = documents.highlightDocumentStamps();
        afterObservation.run();
        if (!current.keySet().equals(v.documentStamps().keySet())) return false;
        for (var entry : v.documentStamps().entrySet()) {
            if (entry.getKey() != target.get()
                    && !Objects.equals(entry.getValue(), current.get(entry.getKey()))) return false;
        }
        return !closed
                && dependencyGeneration == v.dependencyGeneration()
                && lifecycle == documents.highlightLifecycle()
                && v.versions().equals(documents.highlightSourceSnapshots())
                && generation == validatingGeneration;
    }

    @Override
    public Optional<SourceRevision> backingVersion(ProjectSourceReader.Request request) {
        var backing = backingInventory;
        if (closed || backing == null || request == null) return Optional.empty();
        var matches =
                backing.sources().values().stream()
                        .filter(source -> {
                            if (source.request().filter(request::equals).isPresent()) return true;
                            if (!(request instanceof ProjectSourceReader.FileEntry file)
                                    || !source.origin().equals("PROJECT")) return false;
                            var relative = Path.of(file.relativePath());
                            return !relative.isAbsolute()
                                    && !relative.normalize().startsWith("..")
                                    && project.rootPath()
                                            .resolve(relative)
                                            .normalize()
                                            .equals(source.path());
                        })
                        .toList();
        if (matches.size() != 1 || matches.getFirst().request().isEmpty()) return Optional.empty();
        var source = matches.getFirst();
        return backingVersion(source.request().orElseThrow(), source.path());
    }

    @Override
    public Optional<SourceRevision> backingVersion(
            ProjectSourceReader.Request request, Path sourceKey) {
        var backing = backingInventory;
        if (closed
                || backing == null
                || request == null
                || sourceKey == null
                || !backing.versions().equals(documents.highlightSourceSnapshots()))
            return Optional.empty();
        var key = sourceKey.toAbsolutePath().normalize();
        var matches =
                backing.sources().values().stream()
                        .filter(s ->
                                s.path().equals(key)
                                        && s.request().filter(request::equals).isPresent())
                        .toList();
        if (matches.size() != 1) return Optional.empty();
        var source = matches.getFirst();
        Optional<SourceRevision> result;
        if (request instanceof ProjectSourceReader.InstalledSource) {
            result = source.revision();
        } else if (request instanceof ProjectSourceReader.SolutionSource
                && key.startsWith(project.rootPath())) {
            var snapshot = backing.versions().get("project");
            var entry =
                    snapshot == null || snapshot.degraded()
                            ? null
                            : snapshot.entries().get(project.rootPath().relativize(key));
            result =
                    entry == null || entry.kind() != p.vfs.api.VfsEntryKind.FILE
                            ? Optional.empty()
                            : Optional.of(new SourceRevision(entry.id(), entry.revision()));
        } else result = Optional.empty();
        return !closed
                        && backingInventory == backing
                        && backing.versions().equals(documents.highlightSourceSnapshots())
                ? result
                : Optional.empty();
    }

    @Override
    public boolean isCurrentAfterOpening(
            ProjectHighlightView view,
            ProjectHighlightSource source,
            ProjectDocuments.Document opened) {
        if (!(view instanceof ProjectHighlightCapturedView v)
                || v.owner() != this
                || closed
                || source == null
                || opened == null
                || source.openDocument().isPresent()
                || source.sourceId().isEmpty()
                || !source.sourceId().get().equals(opened.sourceId())
                || !opened.bound()
                || !opened.available()
                || !sameDisplayText(source.text(), opened.text())
                || v.sources().stream().noneMatch(source::equals)
                || !dependencyInputsCurrent(
                        v.target() == null,
                        v.scopes(),
                        v.requireDependencyIndices(),
                        v.dependencySnapshot())) return false;
        long lifecycle = documents.highlightLifecycle();
        if (lifecycle != v.lifecycle() + 2
                || generation != v.generation() + 1
                || !v.versions().equals(documents.highlightSourceSnapshots())) return false;
        var current = documents.highlightDocumentStamps();
        if (current.size() != v.documentStamps().size() + 1) return false;
        var added =
                documents.highlightDocument(opened.binding(), opened.sourceId(), source.origin());
        if (added.isEmpty()
                || v.documentStamps().containsKey(added.get())
                || !current.containsKey(added.get())) return false;
        for (var entry : v.documentStamps().entrySet())
            if (!Objects.equals(current.get(entry.getKey()), entry.getValue())) return false;
        return !closed
                && lifecycle == documents.highlightLifecycle()
                && generation == v.generation() + 1
                && v.versions().equals(documents.highlightSourceSnapshots());
    }

    static boolean sameDisplayText(String source, String displayed) {
        var text = source.startsWith("\ufeff") ? source.substring(1) : source;
        return text.replace("\r\n", "\n").replace('\r', '\n').equals(displayed);
    }

    private void notifyChanged(boolean consultationChanged) {
        if (consultationChanged)
            consultationListeners.forEach(DefaultProjectHighlightContext::notifyListener);
        listeners.forEach(DefaultProjectHighlightContext::notifyListener);
    }

    private static void notifyListener(Runnable listener) {
        try {
            listener.run();
        } catch (RuntimeException ignored) {
            // Other consumers still need the notification.
        }
    }

    @Override
    public AutoCloseable observeConsultation(Runnable listener) {
        consultationListeners.add(listener);
        return () -> consultationListeners.remove(listener);
    }

    @Override
    public AutoCloseable observe(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            observedDependencies.clear();
            if (dependencyPoll != null) dependencyPoll.cancel(true);
            dependencyPoll = null;
            backingInventory = null;
            generation++;
            dependencyGeneration++;
            inventoryGeneration++;
        }
        worker.shutdownNow();
        dependencyObservations.shutdownNow();
        dependencyIndices.close();
        closeListeners.forEach(listener -> {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        });
        closeListeners.clear();
        installedLeases
                .values()
                .forEach(lease -> {
                    try {
                        lease.close();
                    } catch (Exception ignored) {
                    }
                });
        installedLeases.clear();
        try {
            documentObservation.close();
        } catch (Exception ignored) {
        }
        try {
            sourceObservation.close();
        } catch (Exception ignored) {
        }
        listeners.clear();
        consultationListeners.clear();
    }
}
