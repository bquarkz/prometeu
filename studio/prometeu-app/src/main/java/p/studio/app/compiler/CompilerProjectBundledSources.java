package p.studio.app.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.AppMode;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectReference;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.core.project.SourceText;

/** Adapts the installed frontend catalogue selected by this project session. */
public final class CompilerProjectBundledSources implements ProjectBundledSources {
    private final Selection selection;

    public CompilerProjectBundledSources(ProjectReference project) {
        Objects.requireNonNull(project);
        selection = new Selection(project.languageId(), project.stdlibVersion(), project.target());
    }

    @Override
    public Snapshot scan(BooleanSupplier cancelled) {
        final var checkCancelled = cancellationCheck(cancelled);
        try {
            return project(load(checkCancelled), Optional.empty(), checkCancelled).snapshot();
        } catch (CancellationException cancelledScan) {
            throw cancelledScan;
        } catch (IOException | RuntimeException failure) {
            final var message = failure.getMessage();
            return unavailable(
                    message == null
                            ? "The installed source catalogue could not be loaded"
                            : message,
                    checkCancelled);
        }
    }

    Optional<InstalledMember> findSource(String sourceId, Runnable checkCancelled)
            throws IOException {
        return project(load(checkCancelled), Optional.of(sourceId), checkCancelled).member();
    }

    java.util.Map<String, InstalledMember> findSources(
            java.util.Set<String> sourceIds, Runnable checkCancelled) throws IOException {
        var modules = load(checkCancelled);
        project(modules, Optional.empty(), checkCancelled);
        var members = new java.util.HashMap<String, InstalledMember>();
        for (var module : modules) {
            checkCancelled.run();
            var family = Family.valueOf(module.family().name());
            var base = moduleId(family, module.pathSegments());
            var prefix = String.join("/", module.pathSegments());
            var membersForModule = new ArrayList<FrontendBundledSources.Source>(module.sources());
            membersForModule.addAll(module.resources());
            for (var source : membersForModule) {
                checkCancelled.run();
                var id =
                        appendId(
                                base
                                        + (module.resources().contains(source)
                                                ? ":resource"
                                                : ":source"),
                                source.name());
                if (!sourceIds.contains(id)) continue;
                var path = prefix.isEmpty() ? source.name() : prefix + "/" + source.name();
                members.put(
                        id,
                        new InstalledMember(
                                family,
                                path,
                                source.opener(),
                                new InstalledSelection(
                                        module.family(), module.pathSegments(), source.name())));
            }
        }
        return java.util.Map.copyOf(members);
    }

    public Optional<InstalledSelection> installedSelection(String sourceId, Runnable checkCancelled)
            throws IOException {
        return findSource(sourceId, checkCancelled)
                .filter(member -> member.opener().isPresent())
                .map(InstalledMember::selection);
    }

    public record DefinitionCandidate(
            String sourceId, String displayPath, InstalledSelection selection) {}

    /** Shortlists installed members. The language bridge must confirm canonical identity. */
    public List<DefinitionCandidate> definitionCandidates(
            Path compilerPath, Runnable checkCancelled) throws IOException {
        final var candidates = new ArrayList<DefinitionCandidate>();
        for (final var module : load(checkCancelled)) {
            final var family = Family.valueOf(module.family().name());
            final String prefix = String.join("/", module.pathSegments());
            final String id = moduleId(family, module.pathSegments());
            for (final var source : module.sources()) {
                checkCancelled.run();
                final String path = prefix.isEmpty() ? source.name() : prefix + "/" + source.name();
                if (source.opener().isPresent() && compilerPath.endsWith(path)) {
                    candidates.add(
                            new DefinitionCandidate(
                                    appendId(id + ":source", source.name()),
                                    path,
                                    new InstalledSelection(
                                            module.family(),
                                            module.pathSegments(),
                                            source.name())));
                }
            }
        }
        return List.copyOf(candidates);
    }

    private List<FrontendBundledSources.Module> load(Runnable checkCancelled) throws IOException {
        checkCancelled.run();
        final var catalogue =
                FrontendRegistryService.getFrontendSpec(selection.languageId())
                        .flatMap(spec -> spec.getBundledSources())
                        .orElseThrow(() ->
                                new IOException(
                                        "The selected frontend does not publish an installed source catalogue"));
        return catalogue.modules(
                selection.stdlibVersion(),
                AppMode.valueOf(selection.target().name()),
                checkCancelled);
    }

    static Runnable cancellationCheck(BooleanSupplier cancelled) {
        return () -> {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
        };
    }

    public record InstalledSelection(
            FrontendBundledSources.Family family, List<String> module, String member) {}

    public record DebugSource(Path path, String revision) {}

    /** Resolves the exact catalogue member and fingerprints its current bytes. */
    public Optional<DebugSource> debugSource(String sourceId, BooleanSupplier cancelled)
            throws IOException {
        var check = cancellationCheck(cancelled);
        var selected = findSource(sourceId, check);
        if (selected.isEmpty()) return Optional.empty();
        var member = selected.orElseThrow();
        var identity = member.selection();
        if (member.opener().isEmpty()
                || !sourceId.equals(
                        sourceId(member.family(), identity.module(), identity.member())))
            return Optional.empty();
        try (var input = member.opener().orElseThrow().open()) {
            var revision = SourceText.readViewer(input, cancelled).format().sha256();
            return Optional.of(
                    new DebugSource(
                            Path.of("/virtual/stdlib")
                                    .resolve(
                                            member.family()
                                                    .name()
                                                    .toLowerCase(java.util.Locale.ROOT))
                                    .resolve(String.join("/", identity.module()))
                                    .resolve(identity.member()),
                            revision));
        }
    }

    /** Translates a compiler-confirmed installed input to the editor catalogue namespace. */
    Optional<String> debugSourceId(Path relative) {
        if (relative.getNameCount() < 3 || !relative.startsWith("@stdlib")) return Optional.empty();
        var family =
                switch (relative.getName(1).toString()) {
                    case "core" -> Family.CORE;
                    case "sdk" -> Family.SDK;
                    default -> null;
                };
        if (family == null) return Optional.empty();
        var segments = new ArrayList<String>();
        for (int i = 2; i < relative.getNameCount() - 1; i++)
            segments.add(relative.getName(i).toString());
        return Optional.of(sourceId(family, segments, relative.getFileName().toString()));
    }

    private String sourceId(Family family, List<String> segments, String member) {
        return appendId(moduleId(family, segments) + ":source", member);
    }

    record InstalledMember(
            Family family,
            String displayPath,
            Optional<FrontendBundledSources.Opener> opener,
            InstalledSelection selection) {}

    private record Projection(Snapshot snapshot, Optional<InstalledMember> member) {}

    private Projection project(
            List<FrontendBundledSources.Module> installed,
            Optional<String> requestedId,
            Runnable checkCancelled) {
        Optional<InstalledMember> member = Optional.empty();
        final var modules = new EnumMap<Family, List<Module>>(Family.class);
        final var knownModules = new HashSet<String>();
        for (final var module : installed) {
            checkCancelled.run();
            final var family =
                    switch (module.family()) {
                        case SDK -> Family.SDK;
                        case CORE -> Family.CORE;
                    };
            final var id = moduleId(family, module.pathSegments());
            if (!knownModules.add(id)) {
                throw new IllegalArgumentException(
                        "The installed source catalogue contains a duplicate module");
            }
            final var sources = new ArrayList<Source>();
            final var names = new HashSet<String>();
            for (final var source : module.sources()) {
                checkCancelled.run();
                if (source.name() == null || source.name().isBlank() || !names.add(source.name())) {
                    throw new IllegalArgumentException(
                            "The installed source catalogue contains an invalid source name");
                }
                final var role =
                        switch (source.role()) {
                            case SOURCE -> Role.SOURCE;
                            case MODULE_SURFACE -> Role.MODULE_SURFACE;
                        };
                final var sourceId = appendId(id + ":source", source.name());
                sources.add(new Source(sourceId, source.name(), role));
                if (requestedId.filter(sourceId::equals).isPresent()) {
                    final var modulePath = String.join("/", module.pathSegments());
                    final var displayPath =
                            modulePath.isEmpty() ? source.name() : modulePath + "/" + source.name();
                    member =
                            Optional.of(
                                    new InstalledMember(
                                            family,
                                            displayPath,
                                            source.opener(),
                                            new InstalledSelection(
                                                    module.family(),
                                                    module.pathSegments(),
                                                    source.name())));
                }
            }
            final var resources = new ArrayList<Resource>();
            for (final var resource : module.resources()) {
                checkCancelled.run();
                if (resource.name() == null
                        || resource.name().isBlank()
                        || !names.add(resource.name()))
                    throw new IllegalArgumentException("Invalid installed resource name");
                var resourceId = appendId(id + ":resource", resource.name());
                resources.add(new Resource(resourceId, resource.name()));
                if (requestedId.filter(resourceId::equals).isPresent()) {
                    var modulePath = String.join("/", module.pathSegments());
                    var displayPath =
                            modulePath.isEmpty()
                                    ? resource.name()
                                    : modulePath + "/" + resource.name();
                    member =
                            Optional.of(
                                    new InstalledMember(
                                            family,
                                            displayPath,
                                            resource.opener(),
                                            new InstalledSelection(
                                                    module.family(),
                                                    module.pathSegments(),
                                                    resource.name())));
                }
            }
            if (!sources.isEmpty()) {
                sources.sort(Comparator.comparing(Source::role).thenComparing(Source::name));
                modules.computeIfAbsent(family, ignored -> new ArrayList<>())
                        .add(new Module(id, module.pathSegments(), sources, resources));
            }
        }
        final var roots = new ArrayList<Root>();
        for (final var family : Family.values()) {
            final var familyModules = modules.get(family);
            if (familyModules == null) {
                roots.add(
                        unavailableRoot(
                                family,
                                "No sources for this family in the selected installed environment"));
            } else {
                familyModules.sort(
                        Comparator.comparing(
                                        (Module module) -> String.join("/", module.pathSegments()))
                                .thenComparing(Module::id));
                roots.add(new Root(family, State.AVAILABLE, familyModules, Optional.empty()));
            }
        }
        checkCancelled.run();
        return new Projection(new Snapshot(selection, roots), member);
    }

    private Snapshot unavailable(String diagnostic, Runnable checkCancelled) {
        checkCancelled.run();
        return new Snapshot(
                selection,
                Arrays.stream(Family.values())
                        .map(family -> unavailableRoot(family, diagnostic))
                        .toList());
    }

    private static Root unavailableRoot(Family family, String diagnostic) {
        return new Root(family, State.UNAVAILABLE, List.of(), Optional.of(diagnostic));
    }

    private String moduleId(Family family, List<String> segments) {
        var id = appendId("installed", selection.languageId());
        id = appendId(id, selection.target().name());
        id = appendId(id, Integer.toString(selection.stdlibVersion()));
        id = appendId(id, family.name());
        for (final var segment : segments) {
            if (segment.isBlank()) {
                throw new IllegalArgumentException(
                        "The installed source catalogue contains an invalid module path segment");
            }
            id = appendId(id, segment);
        }
        return id;
    }

    private static String appendId(String id, String part) {
        return id + ":" + part.length() + ":" + part;
    }
}
