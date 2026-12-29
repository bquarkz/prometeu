package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightFileVersion;
import p.studio.api.session.ProjectHighlightScope;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.ProjectSymbol;
import p.studio.language.api.ProjectSymbolsLanguage;
import p.studio.language.api.ProjectSymbolsResult;

class CodeProjectSymbolsTest {
    @Test
    void behaviourNavigationRequiresAnUnambiguousStructInTheRequestedModule() {
        var source =
                new ProjectHighlightSource(
                        Path.of("motor.pbs"),
                        "Motor",
                        "PROJECT",
                        "motor.pbs",
                        "pbs",
                        false,
                        "game",
                        List.of("actors"),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("motor"),
                        Optional.of(new ProjectSourceReader.SolutionSource("motor")),
                        Optional.empty());
        var target =
                new DefinitionTarget(
                        "motor",
                        "motor.pbs",
                        new ProjectSourceReader.SolutionSource("motor"),
                        "Motor",
                        new Position(0, 0),
                        new Position(0, 5));
        var symbol =
                new ProjectSymbol(
                        "Motor",
                        "STRUCT",
                        "",
                        "",
                        new DeclarationTarget(
                                source.path(), 0, 5, "Motor", DeclarationTargetKind.DECLARATION));
        var entry = new CodeProjectSymbols.Entry(symbol, source, target);
        assertEquals(
                entry,
                CodeProjectSymbols.behaviourDeclaration(List.of(entry), "@game:actors", "Motor"));
        assertNull(
                CodeProjectSymbols.behaviourDeclaration(List.of(entry), "@other:actors", "Motor"));
        assertNull(
                CodeProjectSymbols.behaviourDeclaration(
                        List.of(entry, entry), "@game:actors", "Motor"));
    }

    @Test
    void searchesSelectedScopeWithoutActiveDocumentAndRejectsCrossScopeDestinations() {
        var project = source("game.pbs", "PROJECT");
        var dependency = source("lib.pbs", "STUDIO_MANAGED");
        var sdk = source("math.pbs", "SDK");
        var inputs = new ArrayList<Path>();
        var providers =
                catalog((sources, _, _, _) -> {
                    inputs.addAll(sources.stream().map(HighlightSource::path).toList());
                    return new ProjectSymbolsResult(
                            DeclarationStatus.FOUND, List.of(symbol(dependency), symbol(project)));
                });
        var result =
                CodeProjectSymbols.search(
                        context(
                                List.of(project, dependency, sdk),
                                true,
                                Set.of(ProjectHighlightScope.DEPENDENCIES)),
                        providers,
                        CodeProjectSymbols.Scope.DEPENDENCIES,
                        "find",
                        () -> false);
        assertEquals(List.of(dependency.path()), inputs);
        assertNotNull(result);
        assertEquals("partial", result.status());
        assertEquals(
                List.of(dependency),
                result.entries().stream().map(CodeProjectSymbols.Entry::source).toList());
        assertEquals(new Position(1, 0), result.entries().getFirst().target().start());
    }

    @Test
    void distinguishesEmptyProjectFromExpiredCaptureAndCancellation() {
        var providers = new LanguageCatalog(List.of());
        var ready = context(List.of(), true, Set.of(ProjectHighlightScope.PROJECT));
        var empty =
                CodeProjectSymbols.search(
                        ready, providers, CodeProjectSymbols.Scope.PROJECT, "", () -> false);
        assertNotNull(empty);
        assertEquals("empty", empty.status());
        var stale =
                CodeProjectSymbols.search(
                        context(List.of(), false, Set.of(ProjectHighlightScope.PROJECT)),
                        providers,
                        CodeProjectSymbols.Scope.PROJECT,
                        "",
                        () -> false);
        assertNotNull(stale);
        assertEquals("stale", stale.status());
        assertEquals(List.of(), stale.entries());
        assertNull(
                CodeProjectSymbols.search(
                        ready, providers, CodeProjectSymbols.Scope.PROJECT, "", () -> true));
    }

    @Test
    void labelsInstalledSourcesWithModuleAndFileInsteadOfCaptureKey() {
        var sdk =
                new ProjectHighlightSource(
                        Path.of(".highlight-installed", "c2RrLW1hdGg"),
                        "",
                        "SDK",
                        "math.pbs",
                        "pbs",
                        true,
                        "sdk",
                        List.of("numeric", "math"),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("sdk-math"),
                        Optional.of(new ProjectSourceReader.InstalledSource("sdk-math")),
                        Optional.empty());
        assertEquals("sdk / numeric / math · math.pbs", CodeSourceLabel.location(sdk));
        assertEquals("core · root.pbs", CodeSourceLabel.location(source("root.pbs", "CORE")));
        assertEquals(
                Path.of("game.pbs").toAbsolutePath().toString(),
                CodeSourceLabel.location(source("game.pbs", "PROJECT")));
        assertEquals(
                Path.of("lib.pbs").toAbsolutePath().toString(),
                CodeSourceLabel.location(source("lib.pbs", "STUDIO_MANAGED")));
    }

    @Test
    void rejectsNavigationWhenProjectSourceIsOpenedAsDependency() {
        var path = Path.of("lib.pbs");
        var source =
                new ProjectHighlightSource(
                        path,
                        "find",
                        "PROJECT",
                        "lib.pbs",
                        "pbs",
                        false,
                        null,
                        List.of(),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("lib"),
                        Optional.of(new ProjectSourceReader.SolutionSource("lib")),
                        Optional.empty(),
                        Optional.of(new ProjectHighlightFileVersion(UUID.randomUUID(), 1)),
                        Optional.empty());
        var format =
                new ProjectSourceReader.Format(
                        false, ProjectSourceReader.LineEndings.NONE, false, "0".repeat(64), 4);
        var project =
                new ProjectSourceReader.Snapshot(
                        "lib",
                        path.toString(),
                        ProjectSourceReader.Origin.PROJECT,
                        "pbs",
                        "find",
                        format);
        var dependency =
                new ProjectSourceReader.Snapshot(
                        "lib",
                        path.toString(),
                        ProjectSourceReader.Origin.STUDIO_MANAGED,
                        "pbs",
                        "find",
                        format);
        assertTrue(CodeNavigation.acceptsProjectSymbolSource(source, project));
        assertFalse(CodeNavigation.acceptsProjectSymbolSource(source, dependency));
    }

    private static ProjectSymbol symbol(ProjectHighlightSource source) {
        return new ProjectSymbol(
                "find",
                "FUNCTION",
                "()",
                "",
                new DeclarationTarget(
                        source.path(), 5, 9, "find", DeclarationTargetKind.DECLARATION));
    }

    private static ProjectHighlightSource source(String name, String origin) {
        return new ProjectHighlightSource(
                Path.of(name),
                "\ufeff😀\r\nfind",
                origin,
                name,
                "pbs",
                !origin.equals("PROJECT"),
                null,
                List.of(),
                ProjectHighlightSourceRole.SOURCE,
                Optional.of(name),
                Optional.of(new ProjectSourceReader.SolutionSource(name)),
                Optional.empty());
    }

    private static ProjectHighlightContext context(
            List<ProjectHighlightSource> sources,
            boolean current,
            Set<ProjectHighlightScope> expectedScopes) {
        return new ProjectHighlightContext() {
            @Override
            public Optional<ProjectHighlightView> capture(
                    ProjectDocuments.Document target, BooleanSupplier cancelled) {
                throw new AssertionError("Project search must not require a document");
            }

            @Override
            public Optional<ProjectHighlightView> captureProject(
                    Set<ProjectHighlightScope> scopes, BooleanSupplier cancelled) {
                assertEquals(expectedScopes, scopes);
                return Optional.of(
                        new ProjectHighlightView() {
                            public ProjectDocuments.Document target() {
                                return null;
                            }

                            public ProjectHighlightSource targetSource() {
                                return null;
                            }

                            public List<ProjectHighlightSource> sources() {
                                return sources;
                            }

                            public ProjectHighlightScope sourceScope(
                                    ProjectHighlightSource source) {
                                if (source.name().equals("lib.pbs"))
                                    return ProjectHighlightScope.DEPENDENCIES;
                                return ProjectHighlightView.super.sourceScope(source);
                            }

                            public boolean scopeComplete(ProjectHighlightScope scope) {
                                return true;
                            }
                        });
            }

            public boolean isCurrent(ProjectHighlightView view) {
                return current;
            }

            public AutoCloseable observe(Runnable listener) {
                return () -> {};
            }

            public void close() {}
        };
    }

    private static LanguageCatalog catalog(ProjectSymbolsLanguage provider) {
        return new LanguageCatalog(
                List.of(
                        new LanguageProvider() {
                            public String id() {
                                return "pbs";
                            }

                            public Optional<LexicalLanguage> lexical() {
                                return Optional.empty();
                            }

                            public Optional<ProjectSymbolsLanguage> projectSymbols() {
                                return Optional.of(provider);
                            }
                        }));
    }
}
