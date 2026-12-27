package p.studio.app.compiler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.GroupKey;
import p.studio.compiler.models.SourceRoot;
import p.studio.compiler.workspaces.ProjectSourceQuery;

/** Projects compiler admission and frontend organization into Studio navigation metadata. */
public final class CompilerProjectSolution implements ProjectSolution {
    private final Path projectRoot;
    private final String fallbackName;

    public CompilerProjectSolution(ProjectReference project) {
        this(project.rootPath(), project.name());
    }

    CompilerProjectSolution(Path projectRoot, String fallbackName) {
        this.projectRoot = Objects.requireNonNull(projectRoot);
        this.fallbackName = Objects.requireNonNull(fallbackName);
    }

    @Override
    public Snapshot scan(BooleanSupplier cancelled) {
        final Runnable checkCancelled =
                () -> {
                    if (cancelled.getAsBoolean()) {
                        throw new CancellationException();
                    }
                };
        return project(ProjectSourceQuery.inspectAll(projectRoot, checkCancelled), checkCancelled);
    }

    Snapshot project(ProjectSourceQuery.Result query, Runnable checkCancelled) {
        final var observation = query.observation();
        final var targets = new ArrayList<Target>();
        final var inventories = new ArrayList<ProjectOrganization.Inventory>();
        final var sources = new LinkedHashMap<DocumentRef, Source>();
        final var participations =
                new LinkedHashMap<ProjectOrganization.Participation, Participation>();
        for (final var target : query.targets()) {
            checkCancelled.run();
            targets.add(
                    new Target(
                            target.targetId(),
                            state(target.state()),
                            target.diagnostics().stream()
                                    .map(CompilerProjectSolution::diagnostic)
                                    .toList()));
            if (target.inventory().isEmpty()) {
                continue;
            }

            final var inventory = target.inventory().orElseThrow();
            inventories.add(inventory);
            for (final var file : target.files()) {
                checkCancelled.run();
                final var location = file.location();
                final var reference = DocumentRef.forPath(location.canonicalPath());
                final var relative = location.originalRelativePath();
                final var path =
                        relative.toString().replace(relative.getFileSystem().getSeparator(), "/");
                sources.putIfAbsent(
                        reference,
                        new Source(reference.value(), relative.getFileName().toString(), path));
            }
            final var entrypoint = inventory.targets().getFirst().entrypoint();
            for (final var source : inventory.sources()) {
                checkCancelled.run();
                final var participation = source.participation();
                final var roles = EnumSet.noneOf(RootRole.class);
                for (final var binding : source.rootBindings()) {
                    if (binding.sourceRoot().roles().contains(SourceRoot.Role.SOURCE)) {
                        roles.add(RootRole.SOURCE);
                    }
                    if (binding.sourceRoot().roles().contains(SourceRoot.Role.SUPPORT)) {
                        roles.add(RootRole.SUPPORT);
                    }
                }
                participations.put(
                        participation,
                        new Participation(
                                target.targetId(),
                                roles,
                                entrypoint.filter(participation.document()::equals).isPresent(),
                                Optional.empty()));
            }
        }

        Projection projection = null;
        Optional<Diagnostic> organizationFailure = Optional.empty();
        if (observation.isPresent()
                && query.state() != ProjectSourceQuery.State.UNAVAILABLE
                && !inventories.isEmpty()) {
            final var spec =
                    FrontendRegistryService.getFrontendSpec(observation.orElseThrow().languageId());
            final var policy = spec.flatMap(frontend -> frontend.getProjectPolicy());
            if (policy.isPresent()) {
                try {
                    final var combined =
                            new ProjectOrganization.Inventory(
                                    inventories.getFirst().owner(),
                                    Optional.empty(),
                                    inventories.stream()
                                            .flatMap(inventory -> inventory.targets().stream())
                                            .toList(),
                                    inventories.stream()
                                            .flatMap(inventory -> inventory.sources().stream())
                                            .toList());
                    final var organization =
                            policy.orElseThrow().describe(combined, checkCancelled);
                    projection =
                            project(
                                    organization,
                                    combined.owner(),
                                    sources,
                                    participations,
                                    checkCancelled);
                } catch (CancellationException cancelledScan) {
                    throw cancelledScan;
                } catch (RuntimeException failure) {
                    organizationFailure =
                            Optional.of(
                                    new Diagnostic(
                                            true,
                                            Optional.of("SOLUTION_ORGANIZATION_INVALID"),
                                            "Could not organize the admitted sources",
                                            Optional.ofNullable(failure.getMessage())));
                }
            }
        }

        if (projection == null) {
            projection = fallback(sources, participations, checkCancelled);
        }
        checkCancelled.run();
        return new Snapshot(
                observation.map(ProjectSourceQuery.Observation::id),
                observation.map(ProjectSourceQuery.Observation::projectName).orElse(fallbackName),
                state(query.state()),
                targets,
                projection.groups(),
                projection.occurrences(),
                query.diagnostics().stream().map(CompilerProjectSolution::diagnostic).toList(),
                organizationFailure);
    }

    private static Projection project(
            ProjectOrganization organization,
            ProjectOrganization.Owner owner,
            Map<DocumentRef, Source> sources,
            Map<ProjectOrganization.Participation, Participation> participations,
            Runnable checkCancelled) {
        final var groups = new LinkedHashMap<GroupKey, ProjectOrganization.Group>();
        boolean hasRootContents = false;
        for (final var group : organization.groups()) {
            checkCancelled.run();
            if (!owner.equals(group.key().owner())
                    || group.name() == null
                    || group.name().isBlank()
                    || group.kind() == null
                    || groups.putIfAbsent(group.key(), group) != null) {
                throw new IllegalArgumentException("Invalid or duplicate group");
            }
            if (group.presentation() == ProjectOrganization.GroupPresentation.ROOT_CONTENTS) {
                if (hasRootContents
                        || group.kind() != ProjectOrganization.GroupKind.UNIT
                        || group.parent().isPresent()) {
                    throw new IllegalArgumentException(
                            "Only one top-level language unit can display its contents at the root");
                }
                hasRootContents = true;
            }
        }

        final var completed = new HashSet<GroupKey>();
        for (final var group : groups.values()) {
            final var passed = new HashSet<GroupKey>();
            var current = Optional.of(group.key());
            while (current.isPresent() && !completed.contains(current.orElseThrow())) {
                checkCancelled.run();
                final var key = current.orElseThrow();
                if (!groups.containsKey(key) || !passed.add(key)) {
                    throw new IllegalArgumentException("Missing parent or cyclic groups");
                }
                current = groups.get(key).parent();
            }
            completed.addAll(passed);
        }

        final var assigned = new HashSet<ProjectOrganization.Participation>();
        final var occurrences =
                new LinkedHashMap<Placement, LinkedHashMap<String, Participation>>();
        for (final var link : organization.associations()) {
            checkCancelled.run();
            final var group = groups.get(link.group());
            final var admitted = participations.get(link.participation());
            if (group == null
                    || group.kind() != ProjectOrganization.GroupKind.UNIT
                    || admitted == null
                    || !sources.containsKey(link.participation().document())
                    || link.role() == null) {
                throw new IllegalArgumentException(
                        "Association does not identify an admitted source and language unit");
            }
            final var role =
                    switch (link.role()) {
                        case SOURCE -> SourceRole.SOURCE;
                        case MODULE_SURFACE -> SourceRole.MODULE_SURFACE;
                    };
            final var placement =
                    new Placement(
                            Optional.of(groupId(group.key())), link.participation().document());
            final var context =
                    new Participation(
                            admitted.targetId(),
                            admitted.rootRoles(),
                            admitted.entrypoint(),
                            Optional.of(role));
            final var previous =
                    occurrences
                            .computeIfAbsent(placement, ignored -> new LinkedHashMap<>())
                            .putIfAbsent(context.targetId(), context);
            if (previous != null && !previous.equals(context)) {
                throw new IllegalArgumentException(
                        "Conflicting roles for one source participation");
            }
            assigned.add(link.participation());
        }
        addUngrouped(occurrences, participations, assigned, checkCancelled);

        final var displayGroups =
                groups.values().stream()
                        .map(group ->
                                new Group(
                                        groupId(group.key()),
                                        group.parent().map(CompilerProjectSolution::groupId),
                                        group.name(),
                                        group.kind() == ProjectOrganization.GroupKind.UNIT
                                                ? GroupKind.UNIT
                                                : GroupKind.CONTAINER,
                                        switch (group.presentation()) {
                                            case GROUP_NODE -> GroupPresentation.GROUP_NODE;
                                            case ROOT_CONTENTS -> GroupPresentation.ROOT_CONTENTS;
                                        },
                                        Optional.of(
                                                new p.studio.api.project.ProjectGroupCoordinates(
                                                        group.key().owner().name(),
                                                        group.key().segments()))))
                        .sorted(
                                Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER)
                                        .thenComparing(Group::id))
                        .toList();
        return new Projection(displayGroups, toOccurrences(occurrences, sources, checkCancelled));
    }

    private static Projection fallback(
            Map<DocumentRef, Source> sources,
            Map<ProjectOrganization.Participation, Participation> participations,
            Runnable checkCancelled) {
        final var occurrences =
                new LinkedHashMap<Placement, LinkedHashMap<String, Participation>>();
        addUngrouped(occurrences, participations, Set.of(), checkCancelled);
        return new Projection(List.of(), toOccurrences(occurrences, sources, checkCancelled));
    }

    private static void addUngrouped(
            Map<Placement, LinkedHashMap<String, Participation>> occurrences,
            Map<ProjectOrganization.Participation, Participation> participations,
            Set<ProjectOrganization.Participation> assigned,
            Runnable checkCancelled) {
        for (final var entry : participations.entrySet()) {
            checkCancelled.run();
            if (!assigned.contains(entry.getKey())) {
                final var placement = new Placement(Optional.empty(), entry.getKey().document());
                final var context = entry.getValue();
                occurrences
                        .computeIfAbsent(placement, ignored -> new LinkedHashMap<>())
                        .put(context.targetId(), context);
            }
        }
    }

    private static List<Occurrence> toOccurrences(
            Map<Placement, LinkedHashMap<String, Participation>> occurrences,
            Map<DocumentRef, Source> sources,
            Runnable checkCancelled) {
        final var result = new ArrayList<Occurrence>();
        for (final var entry : occurrences.entrySet()) {
            checkCancelled.run();
            final var placement = entry.getKey();
            result.add(
                    new Occurrence(
                            placement.groupId(),
                            sources.get(placement.document()),
                            List.copyOf(entry.getValue().values())));
        }
        result.sort(Comparator.comparing(occurrence -> occurrence.source().relativePath()));
        return result;
    }

    private static String groupId(GroupKey key) {
        final var id = new StringBuilder("group");
        appendId(id, key.owner().reference());
        key.segments().forEach(segment -> appendId(id, segment));
        return id.toString();
    }

    private static void appendId(StringBuilder id, String part) {
        id.append(':').append(part.length()).append(':').append(part);
    }

    private static State state(ProjectSourceQuery.State state) {
        return switch (state) {
            case COMPLETE -> State.COMPLETE;
            case PARTIAL -> State.PARTIAL;
            case UNAVAILABLE -> State.UNAVAILABLE;
        };
    }

    private static Diagnostic diagnostic(ProjectSourceQuery.Diagnostic diagnostic) {
        return new Diagnostic(
                diagnostic.error(),
                Optional.ofNullable(diagnostic.code()),
                diagnostic.message(),
                diagnostic.detail());
    }

    private record Placement(Optional<String> groupId, DocumentRef document) {}

    private record Projection(List<Group> groups, List<Occurrence> occurrences) {}
}
