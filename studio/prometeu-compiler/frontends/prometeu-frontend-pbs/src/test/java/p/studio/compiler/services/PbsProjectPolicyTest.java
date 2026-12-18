package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.PBSFrontendProvider;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.GroupKind;
import p.studio.compiler.models.ProjectOrganization.GroupPresentation;
import p.studio.compiler.models.ProjectOrganization.Inventory;
import p.studio.compiler.models.ProjectOrganization.SourceRole;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.pbs.linking.PbsLinkErrors;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class PbsProjectPolicyTest {
    @TempDir Path root;

    @Test
    void compilerAndPublicPolicyUseTheSameModuleIdentityForBothRootOrders() {
        final var broad = root.resolve("src");
        final var narrow = broad.resolve("zones");
        for (final var roots : List.of(List.of(broad, narrow), List.of(narrow, broad))) {
            final var descriptor = descriptor("production", roots);
            final var projectTable = new ProjectTable();
            final var owner = projectTable.register(descriptor);
            final var files = new FileTable(1);
            final var source =
                    source(owner, "src/zones/combat/frame.pbs", "[Frame] fn frame() -> void {}");
            final var barrel =
                    source(owner, "src/zones/combat/mod.barrel", "pub fn frame() -> void;");
            files.register(source);
            files.register(barrel);

            final var organization =
                    describe(
                            ProjectOrganization.fromAdmittedSources(
                                    descriptor, List.of(source, barrel)));
            final var unit = organization.associations().getFirst().group();
            assertEquals(
                    roots.getFirst().equals(broad) ? List.of("zones", "combat") : List.of("combat"),
                    unit.segments());
            assertEquals(unit, organization.associations().getLast().group());
            assertEquals(SourceRole.MODULE_SURFACE, organization.associations().getLast().role());

            final var context =
                    new FrontendPhaseContext(
                            projectTable,
                            files,
                            new BuildStack(ReadOnlyList.from(owner)),
                            AppMode.Game);
            final var diagnostics = DiagnosticSink.empty();
            final var issues = BuildingIssueSink.empty();
            final var backend =
                    new PBSFrontendPhaseService()
                            .compile(context, diagnostics, LogAggregator.empty(), issues);
            assertFalse(issues.hasErrors(), issues.asCollection()::toString);
            assertEquals(
                    0,
                    diagnostics.errorCount(),
                    () -> diagnostics.stream().map(d -> d.getMessage()).toList().toString());
            final var frame =
                    backend.getExecutableFunctions().stream()
                            .filter(function -> function.callableName().equals("frame"))
                            .findFirst()
                            .orElseThrow();
            final var compiledModule = backend.getModulePool().get(frame.moduleId().getIndex());
            assertEquals(unit.owner().name(), compiledModule.project());
            assertEquals(unit.segments(), compiledModule.pathSegments().asList());
        }
    }

    @Test
    void sharesUnitsAcrossRootsAndTargetsAndPromotesAParentWithSources() {
        final var owner = new ProjectId(0);
        final var production =
                ProjectOrganization.fromAdmittedSources(
                        descriptor("production", List.of(root.resolve("src"))),
                        List.of(
                                source(owner, "src/combat/melee/hit.pbs", ""),
                                source(owner, "src/combat/mod.barrel", "")));
        final var test =
                ProjectOrganization.fromAdmittedSources(
                        descriptor(
                                "combat-tests",
                                List.of(root.resolve("src"), root.resolve("tests"))),
                        List.of(
                                source(owner, "src/combat/melee/hit.pbs", ""),
                                source(owner, "tests/combat/melee/check.pbs", "")));
        final var inventory =
                new Inventory(
                        production.owner(),
                        Optional.of("one-snapshot"),
                        Stream.concat(production.targets().stream(), test.targets().stream())
                                .toList(),
                        Stream.concat(production.sources().stream(), test.sources().stream())
                                .toList());

        final var organization = describe(inventory);
        final var melee =
                organization.groups().stream()
                        .filter(group -> group.name().equals("melee"))
                        .findFirst()
                        .orElseThrow();
        final var combat =
                organization.groups().stream()
                        .filter(group -> group.name().equals("combat"))
                        .findFirst()
                        .orElseThrow();

        assertEquals(Optional.of(combat.key()), melee.parent());
        assertEquals(GroupKind.UNIT, combat.kind());
        assertTrue(combat.parent().isEmpty());
        assertTrue(
                organization.groups().stream()
                        .noneMatch(group -> group.key().segments().isEmpty()));
        final var meleeAssociations =
                organization.associations().stream()
                        .filter(link -> link.group().equals(melee.key()))
                        .toList();
        assertEquals(
                List.of("production", "combat-tests", "combat-tests"),
                meleeAssociations.stream().map(link -> link.participation().targetId()).toList());
        assertEquals(
                meleeAssociations.getFirst().participation().document(),
                meleeAssociations.get(1).participation().document());
        assertEquals(
                DocumentRef.forPath(root.resolve("tests/combat/melee/check.pbs")),
                meleeAssociations.getLast().participation().document());
    }

    @Test
    void keepsRealRootModuleAsItsOwnUnitAlongsideNamedGroups() {
        final var owner = new ProjectId(0);
        final var descriptor = descriptor("production", List.of(root.resolve("src")));
        final var rootSource = source(owner, "src/main.pbs", "");
        final var nested = source(owner, "src/zone/combat/hit.pbs", "");
        final var rootOnly =
                describe(ProjectOrganization.fromAdmittedSources(descriptor, List.of(rootSource)));
        assertEquals(1, rootOnly.groups().size());
        final var group = rootOnly.groups().getFirst();
        assertEquals(GroupKind.UNIT, group.kind());
        assertTrue(group.parent().isEmpty());
        assertTrue(group.key().segments().isEmpty());
        assertEquals(GroupPresentation.ROOT_CONTENTS, group.presentation());

        final var barrel = source(owner, "src/mod.barrel", "");
        final var alongside =
                describe(
                        ProjectOrganization.fromAdmittedSources(
                                descriptor, List.of(rootSource, barrel, nested)));
        assertTrue(alongside.groups().contains(group));
        final var zone =
                alongside.groups().stream()
                        .filter(item -> item.name().equals("zone"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(GroupKind.CONTAINER, zone.kind());
        assertTrue(zone.parent().isEmpty());
        assertEquals(GroupPresentation.GROUP_NODE, zone.presentation());
        assertEquals(group.key(), alongside.associations().getFirst().group());
        final var surface =
                alongside.associations().stream()
                        .filter(link -> link.role() == SourceRole.MODULE_SURFACE)
                        .findFirst()
                        .orElseThrow();
        assertEquals(group.key(), surface.group());
        assertEquals(
                DocumentRef.forPath(root.resolve("src/mod.barrel")),
                surface.participation().document());
    }

    @Test
    void preservesExactSurfaceSpellingAndCompilerBarrelDiagnostics() {
        final var projectTable = new ProjectTable();
        final var descriptor = descriptor("production", List.of(root.resolve("src")));
        final var owner = projectTable.register(descriptor);
        final var source = source(owner, "src/frame.pbs", "[Frame] fn frame() -> void {}");
        final var barrel = source(owner, "src/mod.barrel", "pub fn frame() -> void;");
        final var wrongName = source(owner, "src/MOD.barrel", "pub fn frame() -> void;");
        final var uppercaseExtension = source(owner, "src/mod.BARREL", "not parsed");
        final var files = new FileTable(1);
        files.register(source);
        files.register(barrel);
        final var invalidText = "// módulo inválido";
        final var invalidBarrel = source(owner, "src/other.barrel", invalidText);
        final var invalidId = files.register(invalidBarrel);
        files.register(source(owner, "src/ignored.BARREL", "not parsed"));

        final var organization =
                describe(
                        ProjectOrganization.fromAdmittedSources(
                                descriptor,
                                List.of(
                                        source,
                                        barrel,
                                        wrongName,
                                        uppercaseExtension,
                                        invalidBarrel)));
        assertEquals(
                List.of(
                        SourceRole.SOURCE,
                        SourceRole.MODULE_SURFACE,
                        SourceRole.SOURCE,
                        SourceRole.SOURCE,
                        SourceRole.SOURCE),
                organization.associations().stream().map(link -> link.role()).toList());
        assertTrue(
                organization.associations().stream()
                        .allMatch(link -> link.group().segments().isEmpty()));

        final var context =
                new FrontendPhaseContext(
                        projectTable,
                        files,
                        new BuildStack(ReadOnlyList.from(owner)),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        final var issues = BuildingIssueSink.empty();
        new PBSFrontendPhaseService().compile(context, diagnostics, LogAggregator.empty(), issues);
        assertFalse(issues.hasErrors(), issues.asCollection()::toString);
        final var invalidSpans =
                diagnostics.stream()
                        .filter(diagnostic ->
                                diagnostic
                                        .getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_INVALID_BARREL_FILENAME
                                                        .name()))
                        .map(diagnostic -> diagnostic.getSpan())
                        .toList();
        assertEquals(
                List.of(invalidId), invalidSpans.stream().map(span -> span.getFileId()).toList());
        assertEquals(0, invalidSpans.getFirst().getStart());
        assertEquals(
                invalidText.getBytes(StandardCharsets.UTF_8).length,
                invalidSpans.getFirst().getEnd());
    }

    @Test
    void checksForCancellationWhileOrganizingSources() {
        final var inventory =
                ProjectOrganization.fromAdmittedSources(
                        descriptor("production", List.of(root.resolve("src"))),
                        List.of(source(new ProjectId(0), "src/main.pbs", "")));
        final var policy =
                new PBSFrontendProvider().specification().getProjectPolicy().orElseThrow();
        assertThrows(
                CancellationException.class,
                () ->
                        policy.describe(
                                inventory,
                                () -> {
                                    throw new CancellationException();
                                }));
    }

    @Test
    void checksForCancellationBeforeReturningEvenForAnEmptyInventory() {
        final var inventory =
                ProjectOrganization.fromAdmittedSources(
                        descriptor("production", List.of(root.resolve("src"))), List.of());
        final var policy =
                new PBSFrontendProvider().specification().getProjectPolicy().orElseThrow();
        assertThrows(
                CancellationException.class,
                () ->
                        policy.describe(
                                inventory,
                                () -> {
                                    throw new CancellationException();
                                }));

        final var checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        policy.describe(
                                inventory,
                                () -> {
                                    if (checks.incrementAndGet() == 2) {
                                        throw new CancellationException();
                                    }
                                }));
    }

    private ProjectDescriptor descriptor(String target, List<Path> roots) {
        return ProjectDescriptor.builder()
                .rootPath(root)
                .name("fixture")
                .version("1.0.0")
                .buildTargetId(target)
                .sourceRoots(ReadOnlyList.wrap(roots))
                .build();
    }

    private SourceHandle source(ProjectId owner, String relative, String text) {
        final var bytes = text.getBytes(StandardCharsets.UTF_8);
        return new SourceHandle(
                owner,
                Path.of(relative),
                root.resolve(relative),
                bytes.length,
                0,
                ignored -> () -> bytes);
    }

    private static ProjectOrganization describe(Inventory inventory) {
        return new PBSFrontendProvider()
                .specification()
                .getProjectPolicy()
                .orElseThrow()
                .describe(inventory, () -> {});
    }
}
