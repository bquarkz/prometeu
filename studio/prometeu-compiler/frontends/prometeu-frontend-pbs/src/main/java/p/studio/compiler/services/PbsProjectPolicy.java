package p.studio.compiler.services;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import p.studio.compiler.models.FrontendProjectPolicy;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.Association;
import p.studio.compiler.models.ProjectOrganization.Group;
import p.studio.compiler.models.ProjectOrganization.GroupKey;
import p.studio.compiler.models.ProjectOrganization.GroupKind;
import p.studio.compiler.models.ProjectOrganization.GroupPresentation;
import p.studio.compiler.models.ProjectOrganization.Inventory;
import p.studio.compiler.models.ProjectOrganization.Owner;
import p.studio.compiler.models.ProjectOrganization.SourceRole;

/** PBS identifies a module by the directory relative to the first effective source root. */
public final class PbsProjectPolicy implements FrontendProjectPolicy {
    @Override
    public ProjectOrganization describe(Inventory inventory, Runnable checkCancelled) {
        checkCancelled.run();
        final var groups = new LinkedHashMap<GroupKey, Group>();
        final var associations = new ArrayList<Association>();
        for (final var source : inventory.sources()) {
            checkCancelled.run();
            final var path =
                    source.rootBindings().isEmpty()
                            ? source.originalRelativePath()
                            : source.rootBindings().getFirst().relativePath();
            final var segments = new ArrayList<String>();
            final var directory = path.getParent();
            if (directory != null) {
                for (final var segment : directory) {
                    segments.add(segment.toString());
                }
            }

            final var group = registerGroups(inventory.owner(), segments, groups);
            final var role =
                    "mod.barrel".equals(source.filename())
                            ? SourceRole.MODULE_SURFACE
                            : SourceRole.SOURCE;
            associations.add(new Association(source.participation(), group, role));
        }
        checkCancelled.run();
        return new ProjectOrganization(new ArrayList<>(groups.values()), associations);
    }

    private static GroupKey registerGroups(
            Owner owner, List<String> segments, Map<GroupKey, Group> groups) {
        var parent = Optional.<GroupKey>empty();
        for (int length = 1; length < segments.size(); length++) {
            final var key = new GroupKey(owner, segments.subList(0, length));
            groups.putIfAbsent(
                    key,
                    new Group(key, parent, groupName(owner, key.segments()), GroupKind.CONTAINER));
            parent = Optional.of(key);
        }
        final var unit = new GroupKey(owner, segments);
        final var presentation =
                segments.isEmpty() ? GroupPresentation.ROOT_CONTENTS : GroupPresentation.GROUP_NODE;
        groups.put(
                unit,
                new Group(unit, parent, groupName(owner, segments), GroupKind.UNIT, presentation));
        return unit;
    }

    private static String groupName(Owner owner, List<String> segments) {
        return segments.isEmpty() ? owner.name() : segments.getLast();
    }
}
