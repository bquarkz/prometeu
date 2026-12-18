package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectTarget;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendProjectPolicy;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.Association;
import p.studio.compiler.models.ProjectOrganization.Group;
import p.studio.compiler.models.ProjectOrganization.GroupKey;
import p.studio.compiler.models.ProjectOrganization.GroupKind;
import p.studio.compiler.models.ProjectOrganization.GroupPresentation;
import p.studio.compiler.models.ProjectOrganization.Inventory;
import p.studio.compiler.models.ProjectOrganization.SourceRole;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.utilities.structures.ReadOnlySet;

class CompilerProjectSolutionTest {
    @TempDir Path root;

    @Test
    void organizesPbsAcrossProductionAndTestsWithKnownSourcesDuringPartialAdmission()
            throws IOException {
        write(
                "prometeu.json",
                """
                {"name":"Fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "testTargets":{"schemaVersion":1,"targets":[
                   {"id":"checks","entrypoint":"tests/combat/check.pbs","sourceRoots":["src","tests","missing"],
                    "supportRoots":["support"],"exclusions":[],"cases":[],"logTag":1}]}}
                """);
        write("src/combat/hit.pbs", "");
        write("src/combat/mod.barrel", "");
        write("tests/combat/check.pbs", "");
        write("support/combat/helper.pbs", "");

        final var snapshot = scan();
        final var combat =
                snapshot.groups().stream()
                        .filter(group -> group.name().equals("combat"))
                        .findFirst()
                        .orElseThrow();
        final var occurrences = snapshot.occurrences();
        assertEquals(ProjectSolution.State.PARTIAL, snapshot.state());
        assertTrue(snapshot.observationId().isPresent());
        assertTrue(snapshot.organizationFailure().isEmpty());
        assertEquals(
                List.of("production", "checks"),
                snapshot.targets().stream().map(ProjectSolution.Target::id).toList());
        assertTrue(
                occurrences.stream()
                        .allMatch(row -> row.groupId().equals(Optional.of(combat.id()))));
        assertEquals(
                List.of("production", "checks"),
                row(snapshot, "hit.pbs").participations().stream()
                        .map(ProjectSolution.Participation::targetId)
                        .toList());
        assertTrue(
                row(snapshot, "mod.barrel").participations().stream()
                        .allMatch(context ->
                                context.role().orElseThrow()
                                        == ProjectSolution.SourceRole.MODULE_SURFACE));
        assertTrue(row(snapshot, "check.pbs").participations().getFirst().entrypoint());
        assertEquals(
                Set.of(ProjectSolution.RootRole.SUPPORT),
                row(snapshot, "helper.pbs").participations().getFirst().rootRoles());
    }

    @Test
    void coalescesEquivalentAssociationsAndPreservesMultiplePlacementsAndUnassignedSources()
            throws Exception {
        try (var registration =
                register(inventory -> {
                    final var firstUnit = unit(inventory, List.of("a:b"), "First");
                    final var one =
                            new Group(
                                    firstUnit.key(),
                                    firstUnit.parent(),
                                    firstUnit.name(),
                                    firstUnit.kind(),
                                    GroupPresentation.ROOT_CONTENTS);
                    final var two = unit(inventory, List.of("a", "b"), "Second");
                    final var source = inventory.sources().getFirst().participation();
                    final var first = new Association(source, one.key(), SourceRole.SOURCE);
                    return new ProjectOrganization(
                            List.of(two, one),
                            List.of(
                                    first,
                                    first,
                                    new Association(source, two.key(), SourceRole.MODULE_SURFACE)));
                })) {
            final var snapshot = scan();
            final var occurrences =
                    snapshot.occurrences().stream()
                            .filter(occurrence ->
                                    occurrence.source().name().equals("first.fixture"))
                            .toList();
            assertTrue(snapshot.organizationFailure().isEmpty());
            assertEquals(
                    2,
                    snapshot.groups().stream().map(ProjectSolution.Group::id).distinct().count());
            final var promoted =
                    snapshot.groups().stream()
                            .filter(group -> group.name().equals("First"))
                            .findFirst()
                            .orElseThrow();
            final var legacy =
                    snapshot.groups().stream()
                            .filter(group -> group.name().equals("Second"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(ProjectSolution.GroupPresentation.ROOT_CONTENTS, promoted.presentation());
            assertEquals(ProjectSolution.GroupPresentation.GROUP_NODE, legacy.presentation());
            assertTrue(
                    occurrences.stream()
                            .anyMatch(row -> row.groupId().equals(Optional.of(promoted.id()))));
            assertTrue(
                    occurrences.stream()
                            .anyMatch(row -> row.groupId().equals(Optional.of(legacy.id()))));
            assertEquals(2, occurrences.size());
            assertEquals(occurrences.getFirst().source().id(), occurrences.getLast().source().id());
            assertEquals(
                    2,
                    occurrences.stream()
                            .map(ProjectSolution.Occurrence::groupId)
                            .distinct()
                            .count());
            assertTrue(occurrences.stream().allMatch(row -> row.participations().size() == 1));
            assertTrue(row(snapshot, "second.fixture").groupId().isEmpty());
        }
    }

    @Test
    void preservesNeutralSourcesWhenOrganizationIsAbsent() throws Exception {
        try (var registration = register(null)) {
            final var snapshot = scan();
            assertTrue(snapshot.organizationFailure().isEmpty());
            assertNeutralSources(snapshot);
        }
    }

    @Test
    void rejectsInvalidContributionsWithoutHidingAdmittedSources() throws Exception {
        final var malformed =
                List.<Function<Inventory, ProjectOrganization>>of(
                        inventory -> {
                            final var group = unit(inventory, List.of("cycle"), "Cycle");
                            final var cyclic =
                                    new Group(
                                            group.key(),
                                            Optional.of(group.key()),
                                            group.name(),
                                            group.kind());
                            return new ProjectOrganization(List.of(cyclic), List.of());
                        },
                        inventory -> {
                            final var group = unit(inventory, List.of("conflict"), "Conflict");
                            final var participation =
                                    inventory.sources().getFirst().participation();
                            return new ProjectOrganization(
                                    List.of(group),
                                    List.of(
                                            new Association(
                                                    participation, group.key(), SourceRole.SOURCE),
                                            new Association(
                                                    participation,
                                                    group.key(),
                                                    SourceRole.MODULE_SURFACE)));
                        },
                        inventory -> {
                            final var group = unit(inventory, List.of("unknown"), "Unknown");
                            final var forged =
                                    new ProjectOrganization.Participation(
                                            new ProjectOrganization.DocumentRef("invented"),
                                            "production");
                            return new ProjectOrganization(
                                    List.of(group),
                                    List.of(
                                            new Association(
                                                    forged, group.key(), SourceRole.SOURCE)));
                        },
                        inventory -> {
                            final var key =
                                    unit(inventory, List.of("container"), "Container").key();
                            return new ProjectOrganization(
                                    List.of(
                                            new Group(
                                                    key,
                                                    Optional.empty(),
                                                    "Container",
                                                    GroupKind.CONTAINER,
                                                    GroupPresentation.ROOT_CONTENTS)),
                                    List.of());
                        },
                        inventory -> {
                            final var parent = unit(inventory, List.of("parent"), "Parent");
                            final var key =
                                    unit(inventory, List.of("parent", "child"), "Child").key();
                            final var child =
                                    new Group(
                                            key,
                                            Optional.of(parent.key()),
                                            "Child",
                                            GroupKind.UNIT,
                                            GroupPresentation.ROOT_CONTENTS);
                            return new ProjectOrganization(List.of(parent, child), List.of());
                        },
                        inventory -> {
                            final var one = unit(inventory, List.of("one"), "One").key();
                            final var two = unit(inventory, List.of("two"), "Two").key();
                            return new ProjectOrganization(
                                    List.of(
                                            new Group(
                                                    one,
                                                    Optional.empty(),
                                                    "One",
                                                    GroupKind.UNIT,
                                                    GroupPresentation.ROOT_CONTENTS),
                                            new Group(
                                                    two,
                                                    Optional.empty(),
                                                    "Two",
                                                    GroupKind.UNIT,
                                                    GroupPresentation.ROOT_CONTENTS)),
                                    List.of());
                        },
                        inventory -> {
                            throw new IllegalStateException("Policy fixture failed");
                        });
        for (final var policy : malformed) {
            try (var registration = register(policy)) {
                final var snapshot = scan();
                assertEquals(ProjectSolution.State.COMPLETE, snapshot.state());
                assertTrue(snapshot.organizationFailure().isPresent());
                assertNeutralSources(snapshot);
            }
        }
    }

    @Test
    void distinguishesCompleteEmptyFromUnavailableAndPropagatesPolicyCancellation()
            throws Exception {
        try (var registration =
                register(inventory -> {
                    throw new CancellationException();
                })) {
            assertThrows(CancellationException.class, this::scan);
        }
        Files.delete(root.resolve("src/first.fixture"));
        Files.delete(root.resolve("src/second.fixture"));
        write(
                "prometeu.json",
                """
                {"name":"Fixture","version":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        final var empty = scan();
        assertEquals(ProjectSolution.State.COMPLETE, empty.state());
        assertTrue(empty.occurrences().isEmpty());
        Files.delete(root.resolve("src"));
        final var unavailable = scan();
        assertEquals(ProjectSolution.State.UNAVAILABLE, unavailable.state());
        assertTrue(unavailable.occurrences().isEmpty());
        assertFalse(unavailable.targets().getFirst().diagnostics().isEmpty());
    }

    private static void assertNeutralSources(ProjectSolution.Snapshot snapshot) {
        assertTrue(snapshot.groups().isEmpty());
        assertEquals(
                List.of("src/first.fixture", "src/second.fixture"),
                snapshot.occurrences().stream().map(row -> row.source().relativePath()).toList());
        assertTrue(snapshot.occurrences().stream().allMatch(row -> row.groupId().isEmpty()));
    }

    private ProjectSolution.Snapshot scan() {
        final var reference =
                new ProjectReference("Fixture", "1", "pbs", 1, ProjectTarget.Game, root);
        return new CompilerProjectSolution(reference).scan(() -> false);
    }

    private AutoCloseable register(Function<Inventory, ProjectOrganization> policy)
            throws IOException {
        final var language = "solution-test";
        write(
                "prometeu.json",
                """
                {"name":"Fixture","version":"1","language":"solution-test","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        write("src/first.fixture", "");
        write("src/second.fixture", "");
        final Optional<FrontendProjectPolicy> wrapped =
                Optional.ofNullable(policy)
                        .map(describe -> (inventory, checkCancelled) -> describe.apply(inventory));
        final var spec =
                FrontendSpec.builder()
                        .languageId(language)
                        .sourceRoots(ReadOnlySet.from("src"))
                        .allowedExtensions(ReadOnlySet.from("fixture"))
                        .projectPolicy(wrapped)
                        .build();
        FrontendRegistryService.register(
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return spec;
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        throw new AssertionError("Solution should never request a compiler");
                    }
                });
        return () -> FrontendRegistryService.unregister(language);
    }

    private void write(String relative, String text) throws IOException {
        final var path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private static Group unit(Inventory inventory, List<String> path, String name) {
        return new Group(
                new GroupKey(inventory.owner(), path), Optional.empty(), name, GroupKind.UNIT);
    }

    private static ProjectSolution.Occurrence row(ProjectSolution.Snapshot snapshot, String name) {
        return snapshot.occurrences().stream()
                .filter(occurrence -> occurrence.source().name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
