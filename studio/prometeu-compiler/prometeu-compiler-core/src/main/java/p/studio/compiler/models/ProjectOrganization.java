package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Language-provided logical groups and their associations with admitted sources. */
public record ProjectOrganization(List<Group> groups, List<Association> associations) {
    public ProjectOrganization {
        groups = List.copyOf(groups);
        associations = List.copyOf(associations);
    }

    public record Owner(String reference, String name) {}

    /** A caller-provided identity for a physical or logical document. */
    public record DocumentRef(String value) {
        public static DocumentRef forPath(Path path) {
            return new DocumentRef(path.toAbsolutePath().normalize().toString());
        }
    }

    public record Target(String id, List<SourceRoot> roots, Optional<DocumentRef> entrypoint) {
        public Target {
            roots = List.copyOf(roots);
        }

        public Target(String id, Collection<Path> sourceRoots, Optional<DocumentRef> entrypoint) {
            this(id, sourceRoots.stream().map(SourceRoot::unclassified).toList(), entrypoint);
        }

        public List<Path> sourceRoots() {
            return roots.stream().map(SourceRoot::canonicalPath).toList();
        }
    }

    public record RootBinding(SourceRoot sourceRoot, Path relativePath) {
        public RootBinding(Path root, Path relativePath) {
            this(SourceRoot.unclassified(root), relativePath);
        }

        public Path root() {
            return sourceRoot.canonicalPath();
        }
    }

    public record SourceLocation(Path canonicalPath, Path originalRelativePath) {}

    public record Participation(DocumentRef document, String targetId) {}

    public record AdmittedSource(
            Participation participation,
            String filename,
            Path originalRelativePath,
            List<RootBinding> rootBindings) {
        public AdmittedSource {
            rootBindings = List.copyOf(rootBindings);
        }
    }

    public record Inventory(
            Owner owner,
            Optional<String> revision,
            List<Target> targets,
            List<AdmittedSource> sources) {
        public Inventory {
            targets = List.copyOf(targets);
            sources = List.copyOf(sources);
        }
    }

    public record GroupKey(Owner owner, List<String> segments) {
        public GroupKey {
            segments = List.copyOf(segments);
        }
    }

    public enum GroupKind {
        UNIT,
        CONTAINER
    }

    /** How the frontend wants the group's existing content to appear in navigation. */
    public enum GroupPresentation {
        GROUP_NODE,
        ROOT_CONTENTS
    }

    public record Group(
            GroupKey key,
            Optional<GroupKey> parent,
            String name,
            GroupKind kind,
            GroupPresentation presentation) {
        public Group {
            Objects.requireNonNull(presentation, "presentation");
        }

        public Group(GroupKey key, Optional<GroupKey> parent, String name, GroupKind kind) {
            this(key, parent, name, kind, GroupPresentation.GROUP_NODE);
        }
    }

    public enum SourceRole {
        SOURCE,
        MODULE_SURFACE
    }

    public record Association(Participation participation, GroupKey group, SourceRole role) {}

    /**
     * Adapts the sources already selected for an effective compiler project descriptor. The caller
     * may combine inventories for the same owner across targets. No files are read.
     */
    public static Inventory fromAdmittedSources(
            ProjectDescriptor project, List<SourceHandle> sources) {
        final var locations =
                sources.stream()
                        .map(source ->
                                new SourceLocation(source.getCanonPath(), source.getRelativePath()))
                        .toList();
        return fromLocations(project, locations);
    }

    /** Projects neutral filesystem locations into the policy's admitted inventory. */
    public static Inventory fromLocations(ProjectDescriptor project, List<SourceLocation> sources) {
        return fromLocations(project, sources, () -> {});
    }

    public static Inventory fromLocations(
            ProjectDescriptor project, List<SourceLocation> sources, Runnable checkCancelled) {
        checkCancelled.run();
        final var owner =
                new Owner(
                        project.getRootPath().toAbsolutePath().normalize().toString(),
                        project.getName());
        final var target =
                new Target(
                        project.getBuildTargetId(),
                        project.getSourceRootInfo().asList(),
                        Optional.ofNullable(project.getEntrypoint()).map(DocumentRef::forPath));
        final var admitted = new ArrayList<AdmittedSource>(sources.size());
        for (final var source : sources) {
            checkCancelled.run();
            final var path = source.canonicalPath();
            final var bindings = new ArrayList<RootBinding>();
            for (final var root : target.roots()) {
                if (path.startsWith(root.canonicalPath())) {
                    bindings.add(new RootBinding(root, root.canonicalPath().relativize(path)));
                }
            }
            admitted.add(
                    new AdmittedSource(
                            new Participation(DocumentRef.forPath(path), target.id()),
                            path.getFileName().toString(),
                            source.originalRelativePath(),
                            bindings));
        }
        checkCancelled.run();
        return new Inventory(owner, Optional.empty(), List.of(target), admitted);
    }
}
