package p.studio.compiler.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.ProjectOrganization.AdmittedSource;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.Inventory;
import p.studio.compiler.models.ProjectOrganization.Owner;
import p.studio.compiler.models.ProjectOrganization.Participation;
import p.studio.compiler.models.ProjectOrganization.RootBinding;
import p.studio.compiler.models.ProjectOrganization.Target;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.utilities.structures.ReadOnlyList;

class ProjectOrganizationTest {
    @Test
    void leavesOrganizationOptionalForExistingFrontendSpecs() {
        assertTrue(
                FrontendSpec.builder().languageId("fixture").build().getProjectPolicy().isEmpty());
    }

    @Test
    void adaptsAllEffectiveRootsInOrderWithoutReadingSourceContents() {
        final var root = Path.of("fixture").toAbsolutePath();
        final var broad = root.resolve("src");
        final var narrow = broad.resolve("nested");
        final var file = narrow.resolve("group/main.lang");
        final var relative = root.relativize(file);
        final var handle =
                new SourceHandle(
                        new ProjectId(0),
                        relative,
                        file,
                        0,
                        0,
                        ignored ->
                                () -> {
                                    throw new AssertionError("organization must not read the file");
                                });
        final var descriptor =
                ProjectDescriptor.builder()
                        .rootPath(root)
                        .name("fixture")
                        .sourceRoots(ReadOnlyList.from(narrow, broad))
                        .buildTargetId("selected")
                        .entrypoint(file)
                        .build();

        final var inventory = ProjectOrganization.fromAdmittedSources(descriptor, List.of(handle));
        final var reference = DocumentRef.forPath(file);
        assertEquals(
                List.of(new Target("selected", List.of(narrow, broad), Optional.of(reference))),
                inventory.targets());
        assertEquals(
                List.of(
                        new AdmittedSource(
                                new Participation(reference, "selected"),
                                "main.lang",
                                relative,
                                List.of(
                                        new RootBinding(narrow, Path.of("group/main.lang")),
                                        new RootBinding(
                                                broad, Path.of("nested/group/main.lang"))))),
                inventory.sources());
    }

    @Test
    void copiesInventoryAndItsRootLists() {
        final var roots = new ArrayList<>(List.of(Path.of("src")));
        final var bindings =
                new ArrayList<>(List.of(new RootBinding(roots.getFirst(), Path.of("main.lang"))));
        final var targets =
                new ArrayList<>(List.of(new Target("production", roots, Optional.empty())));
        final var sources =
                new ArrayList<>(
                        List.of(
                                new AdmittedSource(
                                        new Participation(
                                                new DocumentRef("logical-document"), "production"),
                                        "main.lang",
                                        Path.of("src/main.lang"),
                                        bindings)));

        final var inventory =
                new Inventory(
                        new Owner("origin/fixture", "fixture"),
                        Optional.of("revision"),
                        targets,
                        sources);
        roots.clear();
        bindings.clear();
        targets.clear();
        sources.clear();

        assertEquals(List.of(Path.of("src")), inventory.targets().getFirst().sourceRoots());
        assertEquals(1, inventory.sources().getFirst().rootBindings().size());
        assertThrows(UnsupportedOperationException.class, () -> inventory.sources().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> inventory.targets().getFirst().sourceRoots().clear());
    }
}
