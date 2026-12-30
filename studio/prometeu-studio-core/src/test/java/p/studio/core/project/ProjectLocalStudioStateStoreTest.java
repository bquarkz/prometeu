package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

final class ProjectLocalStudioStateStoreTest {
    @TempDir Path tempDir;

    @Test
    void authoringLogLayoutSurvivesSceneAndPrefabChanges() {
        var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        var project = project("authoring-layout");
        var original = ProjectLocalStudioState.defaults();
        var scene = new ProjectLocalStudioState.AuthoringLogLayout(false, .62);
        var prefab = new ProjectLocalStudioState.AuthoringLogLayout(true, .77);
        var state =
                original.withSceneViewState(
                        original.sceneViewState().withAuthoringLogs(scene, prefab));
        store.save(project, state);
        var restored = store.load(project).sceneViewState();
        assertEquals(scene, restored.sceneLog());
        assertEquals(prefab, restored.prefabLog());
        assertEquals(scene, restored.withPrefabViews(List.of()).sceneLog());
    }

    @Test
    void sceneViewStateIsProjectLocalAndSurvivesOtherLayoutChanges() throws Exception {
        var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        var project = project("scene-view");
        var view =
                new ProjectLocalStudioState.SceneViewState(
                        "Arena",
                        List.of(
                                new ProjectLocalStudioState.SceneViewEntry(
                                        "Arena",
                                        true,
                                        false,
                                        false,
                                        List.of("parent", "child"),
                                        false,
                                        List.of("hidden-map"))),
                        2,
                        -10,
                        7,
                        .4);
        var state =
                ProjectLocalStudioState.defaults()
                        .withSceneViewState(view)
                        .withArenaLayout(new ProjectLocalStudioState.ArenaLayout(.5, .8));
        store.save(project, state);
        assertEquals(state, store.load(project));
        assertEquals(
                ProjectLocalStudioState.SceneViewState.DEFAULT,
                store.load(project("other")).sceneViewState());
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                "{\"version\":1,\"sceneViewState\":{\"zoom\":\"invalid\",\"scenes\":[{\"name\":\"A\"}]}}");
        var restored = store.load(project).sceneViewState();
        assertEquals(1, restored.zoom());
        assertEquals(
                new ProjectLocalStudioState.SceneViewEntry("A", true, true, false),
                restored.scenes().getFirst());
    }

    @Test
    void prefabViewportsAndVisibilitySurviveAlongsideSceneState() throws Exception {
        var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        var project = project("prefab-view");
        var entries =
                List.of(
                        new ProjectLocalStudioState.PrefabViewEntry(
                                "6bff1d27-b339-406a-a8dd-1a1b40e95e13",
                                3,
                                10,
                                -20,
                                true,
                                List.of("child")));
        var original = ProjectLocalStudioState.defaults();
        var state = original.withSceneViewState(original.sceneViewState().withPrefabViews(entries));
        store.save(project, state);
        assertEquals(entries, store.load(project).sceneViewState().prefabViews());
        assertEquals(
                original.sceneViewState().scenes(), store.load(project).sceneViewState().scenes());
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {"version":1,"sceneViewState":{"activeScene":"Arena","prefabViews":[
                 {"id":"invalid","zoom":2},{"id":"6bff1d27-b339-406a-a8dd-1a1b40e95e13",
                  "zoom":3,"centerX":10,"centerY":-20,"framed":true,"hiddenObjects":["child"]}]}}
                """);
        var restored = store.load(project).sceneViewState();
        assertEquals("Arena", restored.activeScene());
        assertEquals(entries, restored.prefabViews());
    }

    @Test
    void savesIndependentLogWidthsPerProjectAndHandlesInvalidValues() throws Exception {
        var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        var first = project("log-first");
        var second = project("log-second");
        var layout =
                new ProjectLocalStudioState.LogLayout(
                        List.of(140d, 70d, 90d, 210d, 55d), List.of(110d, 65d, 85d, 180d, 45d));
        var state = ProjectLocalStudioState.defaults().withLogLayout(layout);
        store.save(first, state);
        assertEquals(state, store.load(first));
        assertEquals(ProjectLocalStudioState.LogLayout.DEFAULT, store.load(second).logLayout());
        assertEquals(
                layout,
                state.withCodeLayout(ProjectLocalStudioState.CodeLayout.DEFAULT).logLayout());
        Files.writeString(
                ProjectStudioPaths.statePath(first),
                "{\"version\":1,\"logLayout\":{\"gameplay\":[1,2],\"code\":[100,90,80,70,60]}}");
        assertEquals(
                new ProjectLocalStudioState.LogLayout(List.of(), List.of(100d, 90d, 80d, 70d, 60d)),
                store.load(first).logLayout());
    }

    @Test
    void problemsDividerIsIndependentAndBackwardsCompatible() throws Exception {
        var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        var project = project("problems-layout");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        var layout = new ProjectLocalStudioState.CodeLayout(.24, .20, .58, .62, .68, .47, .39, .52);
        var state = ProjectLocalStudioState.defaults().withCodeLayout(layout);
        store.save(project, state);
        assertEquals(state, store.load(project));

        for (var field : List.of("", ",\"problemsDivider\":\"bad\"", ",\"problemsDivider\":1.2")) {
            Files.writeString(
                    ProjectStudioPaths.statePath(project),
                    """
                    {"version":1,"codeLayout":{"leftWidth":0.24,"lowerDivider":0.47,"stackMemoryDivider":0.39%s}}
                    """
                            .formatted(field));
            var restored = store.load(project).codeLayout();
            assertEquals(.24, restored.leftWidth());
            assertEquals(.47, restored.lowerDivider());
            assertEquals(.39, restored.stackMemoryDivider());
            assertEquals(
                    ProjectLocalStudioState.CodeLayout.DEFAULT.problemsDivider(),
                    restored.problemsDivider());
        }
    }

    @Test
    void savesAndLoadsSingleFileProjectLocalStudioState() {
        final ProjectLocalStudioStateStore service =
                new ProjectLocalStudioStateStore(new ObjectMapper());
        final ProjectReference project = project("main");
        final ProjectLocalStudioState state =
                new ProjectLocalStudioState(
                                ProjectLocalStudioState.CURRENT_VERSION,
                                new ProjectLocalStudioState.ShellLayout(
                                        new ProjectLocalStudioState.AssetsLayoutState(
                                                List.of(0.42d))),
                                new ProjectLocalStudioState.OpenShellState("ASSETS"),
                                new ProjectLocalStudioState.ArenaLayout(.55, .78))
                        .withCodeLayout(
                                new ProjectLocalStudioState.CodeLayout(
                                        .24, .20, .58, .62, .68, .47, .39))
                        .withPrefabLayout(new ProjectLocalStudioState.ArenaLayout(.60, .82));

        service.save(project, state);

        assertTrue(Files.isRegularFile(ProjectStudioPaths.statePath(project)));
        assertEquals(state, service.load(project));
    }

    @Test
    void persistsIndependentTreePreferencesAlongsideOtherLocalState() {
        final var service = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("tree-project");
        final var file = new CodeDocumentRef(Kind.FILE, "src/main.pbs");
        final var solution = new CodeDocumentRef(Kind.SOLUTION, "src/main.pbs");
        final var installed = new CodeDocumentRef(Kind.INSTALLED, "  sdk:module/source  ");
        final var documents =
                new CodeDocumentsState(
                        List.of(file, installed, solution, file),
                        installed,
                        List.of(solution, file, file));
        final var editor =
                new CodeEditorState(
                        1.35,
                        List.of(
                                new ProjectLocalStudioState.CodeBreakpoint(
                                        file, "ab".repeat(32), 12, true),
                                new ProjectLocalStudioState.CodeBreakpoint(
                                        installed, "cd".repeat(32), 5, false)));
        final var trees =
                ProjectLocalStudioState.CodeTreeState.DEFAULT
                        .withFiles(List.of("src/nested", "src/nested"))
                        .withSolution(List.of())
                        .withDependencies(null);
        final var state =
                ProjectLocalStudioState.defaults()
                        .withCodeEditorState(editor)
                        .withCodeDocumentsState(documents)
                        .withCodeTreeState(trees)
                        .withOpenShellState(new ProjectLocalStudioState.OpenShellState("CODE"))
                        .withCodeLayout(
                                new ProjectLocalStudioState.CodeLayout(
                                        .24, .20, .58, .62, .68, .47))
                        .withShellLayout(ProjectLocalStudioState.ShellLayout.defaults())
                        .withArenaLayout(new ProjectLocalStudioState.ArenaLayout(.51, .81))
                        .withPrefabLayout(new ProjectLocalStudioState.ArenaLayout(.61, .91));
        service.save(project, state);
        final var reopened = service.load(project);
        assertEquals(state, reopened);
        assertEquals(List.of("src/nested"), reopened.codeTreeState().files());
        assertEquals(List.of(), reopened.codeTreeState().solution());
        assertNull(reopened.codeTreeState().dependencies());
        assertEquals(List.of(file, installed, solution), reopened.codeDocumentsState().ordered());
        assertEquals(installed, reopened.codeDocumentsState().active());
        assertEquals(List.of(file, solution), reopened.codeDocumentsState().pinned());
        assertEquals(editor, reopened.codeEditorState());
        assertEquals(
                editor.breakpoints(), reopened.codeEditorState().withFontScale(2).breakpoints());
        assertEquals(
                reopened,
                reopened.withCodeDocumentsState(CodeDocumentsState.DEFAULT)
                        .withCodeDocumentsState(documents));
        assertEquals(
                reopened,
                reopened.withCodeEditorState(CodeEditorState.DEFAULT).withCodeEditorState(editor));
        assertEquals(
                ProjectLocalStudioState.CodeTreeState.DEFAULT,
                service.load(project("untouched")).codeTreeState());
    }

    @Test
    void invalidEditorScaleFallsBackAlongsideValidVersionOneState() throws Exception {
        final var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("editor-scale");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        final var file = new CodeDocumentRef(Kind.FILE, "src/main.pbs");
        final var installed = new CodeDocumentRef(Kind.INSTALLED, "sdk:module/source");
        final var expected =
                new ProjectLocalStudioState(
                        1,
                        ProjectLocalStudioState.ShellLayout.defaults(),
                        new ProjectLocalStudioState.OpenShellState("CODE"),
                        ProjectLocalStudioState.ArenaLayout.DEFAULT,
                        ProjectLocalStudioState.ArenaLayout.DEFAULT,
                        new ProjectLocalStudioState.CodeLayout(.24, .15, .55, .50, .70, .53),
                        new ProjectLocalStudioState.CodeTreeState(List.of("src"), List.of(), null),
                        new CodeDocumentsState(List.of(file, installed), installed));
        assertEquals(1.0, expected.codeEditorState().fontScale());

        for (final var editorField :
                List.of(
                        "",
                        ",\"codeEditorState\":null",
                        ",\"codeEditorState\":[]",
                        ",\"codeEditorState\":{}",
                        ",\"codeEditorState\":{\"fontScale\":\"1.5\"}",
                        ",\"codeEditorState\":{\"fontScale\":false}",
                        ",\"codeEditorState\":{\"fontScale\":1e309}",
                        ",\"codeEditorState\":{\"fontScale\":0.49}",
                        ",\"codeEditorState\":{\"fontScale\":3.01}")) {
            Files.writeString(
                    ProjectStudioPaths.statePath(project),
                    """
                    {"version":1,"openShellState":{"selectedWorkspaceId":"CODE"},
                     "codeLayout":{"leftWidth":0.24},"codeTreeState":{"files":["src"],"solution":[]},
                     "codeDocumentsState":{"ordered":[{"kind":"FILE","value":"src/main.pbs"},
                       {"kind":"INSTALLED","value":"sdk:module/source"}],
                       "active":{"kind":"INSTALLED","value":"sdk:module/source"}}%s}
                    """
                            .formatted(editorField));
            assertEquals(expected, store.load(project), editorField);
        }
    }

    @Test
    void editorScaleAcceptsBothLimitsAndDefaultsInvalidValues() {
        assertEquals(0.5, new CodeEditorState(0.5).fontScale());
        assertEquals(3.0, new CodeEditorState(3.0).fontScale());
        for (final double invalid :
                new double[] {
                    0.49, 3.01, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY
                }) {
            assertEquals(CodeEditorState.DEFAULT, new CodeEditorState(invalid));
        }
    }

    @Test
    void loadsVersionOneWithMissingOrMalformedDocumentsAlongsideOtherState() throws Exception {
        final var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("legacy-documents");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        final var expected =
                new ProjectLocalStudioState(
                        1,
                        ProjectLocalStudioState.ShellLayout.defaults(),
                        new ProjectLocalStudioState.OpenShellState("DEBUG"),
                        ProjectLocalStudioState.ArenaLayout.DEFAULT,
                        ProjectLocalStudioState.ArenaLayout.DEFAULT,
                        new ProjectLocalStudioState.CodeLayout(.22, .15, .55, .50, .70, .53),
                        new ProjectLocalStudioState.CodeTreeState(List.of("src"), List.of(), null));
        assertEquals(CodeDocumentsState.DEFAULT, expected.codeDocumentsState());

        for (final var documentsField :
                List.of(
                        "",
                        ",\"codeDocumentsState\":[]",
                        ",\"codeDocumentsState\":{\"ordered\":false,\"active\":{\"kind\":\"FILE\",\"value\":\"src/main.pbs\"}}")) {
            Files.writeString(
                    ProjectStudioPaths.statePath(project),
                    """
                    {"version":1,"openShellState":{"selectedWorkspaceId":"DEBUG"},
                     "codeLayout":{"leftWidth":0.22},"codeTreeState":{"files":["src"],"solution":[]}%s}
                    """
                            .formatted(documentsField));
            assertEquals(expected, store.load(project));
        }
    }

    @Test
    void legacyAndMalformedPinListsKeepOpenDocumentsUnpinned() throws Exception {
        final var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("pin-state");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        final var document = new CodeDocumentRef(Kind.FILE, "src/game.pbs");
        final var expected = new CodeDocumentsState(List.of(document), document);
        for (final var pins :
                List.of(
                        "",
                        ",\"pinned\":true",
                        ",\"pinned\":{\"kind\":\"FILE\",\"value\":\"src/game.pbs\"}")) {
            Files.writeString(
                    ProjectStudioPaths.statePath(project),
                    """
                    {"version":1,"codeDocumentsState":{"ordered":[{"kind":"FILE","value":"src/game.pbs"}],
                     "active":{"kind":"FILE","value":"src/game.pbs"}%s}}
                    """
                            .formatted(pins));
            assertEquals(expected, store.load(project).codeDocumentsState());
        }
    }

    @Test
    void skipsMalformedDocumentReferencesAndKeepsValidSiblingsAndLocalState() throws Exception {
        final var store = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("malformed-documents");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {"version":1,"openShellState":{"selectedWorkspaceId":"ASSETS"},
                 "codeLayout":{"editorDivider":0.61},"codeTreeState":{"dependencies":["family:SDK"]},
                 "codeDocumentsState":{"ordered":[null,{"kind":"FILE","value":"src/game.pbs"},
                   [],{"kind":"FUTURE","value":"src/next.pbs"},{"kind":0,"value":"src/numeric.pbs"},
                   {"kind":"FILE","value":17},{"kind":"SOLUTION","value":"  "},{"kind":"FILE"},
                   {"kind":"INSTALLED","value":"  sdk:collection/module  "},{"kind":"FILE","value":"src/game.pbs"}],
                   "active":{"kind":"INSTALLED","value":["sdk:collection/module"]},
                   "pinned":[{"kind":"FILE","value":"../not-open.pbs"},null,
                     {"kind":"INSTALLED","value":"  sdk:collection/module  "},
                     {"kind":"FILE","value":"src/game.pbs"},{"kind":"FILE","value":"src/game.pbs"}]}}
                """);

        final var loaded = store.load(project);
        assertEquals("ASSETS", loaded.openShellState().selectedWorkspaceId());
        assertEquals(.61, loaded.codeLayout().editorDivider());
        assertEquals(List.of("family:SDK"), loaded.codeTreeState().dependencies());
        assertEquals(
                List.of(
                        new CodeDocumentRef(Kind.FILE, "src/game.pbs"),
                        new CodeDocumentRef(Kind.INSTALLED, "  sdk:collection/module  ")),
                loaded.codeDocumentsState().ordered());
        assertNull(loaded.codeDocumentsState().active());
        assertEquals(loaded.codeDocumentsState().ordered(), loaded.codeDocumentsState().pinned());
    }

    @Test
    void boundsDocumentReferencesDuringCreationAndLoad() throws Exception {
        final var mapper = new ObjectMapper();
        final var store = new ProjectLocalStudioStateStore(mapper);
        final var project = project("bounded-documents");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        final var many =
                IntStream.range(0, 4100)
                        .mapToObj(index -> new CodeDocumentRef(Kind.FILE, "src/" + index + ".pbs"))
                        .toList();
        final var nearBudget =
                IntStream.range(0, 31)
                        .mapToObj(index ->
                                new CodeDocumentRef(
                                        Kind.SOLUTION, "x".repeat(4094) + "%02d".formatted(index)))
                        .toList();
        final var almostFills = new CodeDocumentRef(Kind.SOLUTION, "y".repeat(4092));
        final var exceedsRemainingBudget = new CodeDocumentRef(Kind.SOLUTION, "12345");
        final var fitsRemainingBudget = new CodeDocumentRef(Kind.SOLUTION, "1234");
        final var all = new ArrayList<>(nearBudget);
        all.add(almostFills);
        all.add(exceedsRemainingBudget);
        all.add(fitsRemainingBudget);
        final var fitting = new ArrayList<>(nearBudget);
        fitting.add(almostFills);
        fitting.add(fitsRemainingBudget);
        final var oversized = "\uD83D\uDE00".repeat(2049);
        assertThrows(
                IllegalArgumentException.class, () -> new CodeDocumentRef(Kind.FILE, oversized));

        final var countBounded =
                new CodeDocumentsState(many, many.getLast(), List.of(many.getLast()));
        final var sizeBounded =
                new CodeDocumentsState(
                        all, exceedsRemainingBudget, List.of(exceedsRemainingBudget));
        assertEquals(many.subList(0, 4096), countBounded.ordered());
        assertNull(countBounded.active());
        assertTrue(countBounded.pinned().isEmpty());
        assertEquals(fitting, sizeBounded.ordered());
        assertNull(sizeBounded.active());
        assertTrue(sizeBounded.pinned().isEmpty());

        final var raw = mapper.createObjectNode().put("version", 1);
        final var rawDocuments = raw.putObject("codeDocumentsState");
        rawDocuments.set("active", mapper.valueToTree(many.getLast()));
        rawDocuments.set("ordered", mapper.valueToTree(many));
        mapper.writeValue(ProjectStudioPaths.statePath(project).toFile(), raw);
        assertEquals(countBounded, store.load(project).codeDocumentsState());

        final var rawOrdered = rawDocuments.putArray("ordered");
        rawOrdered.addObject().put("kind", "FILE").put("value", oversized);
        rawOrdered.addAll(mapper.<ArrayNode>valueToTree(all));
        rawDocuments.set("active", mapper.valueToTree(exceedsRemainingBudget));
        mapper.writeValue(ProjectStudioPaths.statePath(project).toFile(), raw);
        assertEquals(sizeBounded, store.load(project).codeDocumentsState());

        all.clear();
        assertEquals(fitting, sizeBounded.ordered());
    }

    @Test
    void ignoresMalformedTreeFieldsAndBoundsThePersistedIds() throws Exception {
        final var service = new ProjectLocalStudioStateStore(new ObjectMapper());
        final var project = project("tree-project");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {"version":1,"codeLayout":{"leftWidth":0.26},"openShellState":{"selectedWorkspaceId":"CODE"},
                 "codeTreeState":{"files":{"src":true},"solution":[],"dependencies":[9,"","family:CORE"]}}
                """);
        final var loaded = service.load(project);
        assertEquals(.26, loaded.codeLayout().leftWidth());
        assertEquals("CODE", loaded.openShellState().selectedWorkspaceId());
        assertNull(loaded.codeTreeState().files());
        assertEquals(List.of(), loaded.codeTreeState().solution());
        assertEquals(List.of("family:CORE"), loaded.codeTreeState().dependencies());

        final var manyIds = IntStream.range(0, 4200).mapToObj(i -> "id-" + i).toList();
        final var longIds = IntStream.range(0, 50).mapToObj(i -> "x".repeat(4090) + i).toList();
        final var oversized = "x".repeat(4100);
        service.save(
                project,
                loaded.withCodeTreeState(
                        new ProjectLocalStudioState.CodeTreeState(
                                manyIds, longIds, List.of(oversized, "family:SDK"))));
        final var bounded = service.load(project).codeTreeState();
        assertEquals(4096, bounded.files().size());
        assertEquals(32, bounded.solution().size());
        assertEquals(List.of("family:SDK"), bounded.dependencies());
    }

    @Test
    void missingOrInvalidAnalysisDividerPreservesTheExistingCodeRatios() throws Exception {
        var service = new ProjectLocalStudioStateStore(new ObjectMapper());
        var project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        for (String analysisField : List.of("", ", \"stackMemoryDivider\": \"invalid\"")) {
            Files.writeString(
                    ProjectStudioPaths.statePath(project),
                    """
                    {
                      "version": 1,
                      "codeLayout": {
                        "leftWidth": 0.24, "rightWidth": 0.20,
                        "leftDivider": 0.58, "rightDivider": 0.62,
                        "editorDivider": 0.68, "lowerDivider": 0.47%s
                      }
                    }
                    """
                            .formatted(analysisField));
            assertEquals(
                    new ProjectLocalStudioState.CodeLayout(.24, .20, .58, .62, .68, .47, .50),
                    service.load(project).codeLayout());
        }
    }

    @Test
    void malformedCodeFieldsFallBackIndependentlyAndPreserveOtherLayouts() throws Exception {
        final ProjectLocalStudioStateStore service =
                new ProjectLocalStudioStateStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {
                  "version": 1,
                  "arenaLayout": {"firstDivider": 0.62, "secondDivider": 0.81},
                  "codeLayout": {
                    "leftWidth": "invalid",
                    "rightWidth": 0.21,
                    "leftDivider": [],
                    "rightDivider": 0.61,
                    "editorDivider": 1.5,
                    "lowerDivider": 0.47
                  }
                }
                """);

        assertEquals(
                ProjectLocalStudioState.defaults()
                        .withArenaLayout(new ProjectLocalStudioState.ArenaLayout(.62, .81))
                        .withCodeLayout(
                                new ProjectLocalStudioState.CodeLayout(
                                        .15, .21, .55, .61, .70, .47)),
                service.load(project));
        assertEquals(
                new ProjectLocalStudioState.CodeLayout(.15, .15, .59, .61, .68, .47),
                new ProjectLocalStudioState.CodeLayout(.60, .50, .59, .61, .68, .47));
    }

    @Test
    void malformedStateFallsBackToDefaults() throws Exception {
        final ProjectLocalStudioStateStore service =
                new ProjectLocalStudioStateStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(ProjectStudioPaths.statePath(project), "{ not valid json");

        assertEquals(ProjectLocalStudioState.defaults(), service.load(project));
    }

    @Test
    void unsupportedVersionFallsBackToDefaults() throws Exception {
        final ProjectLocalStudioStateStore service =
                new ProjectLocalStudioStateStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {
                  "version": 99
                }
                """);

        assertEquals(ProjectLocalStudioState.defaults(), service.load(project));
    }

    @Test
    void legacyEditorStateLoadsWithAssetsFallbackAndIgnoresEditorFields() throws Exception {
        final ProjectLocalStudioStateStore service =
                new ProjectLocalStudioStateStore(new ObjectMapper());
        final ProjectReference project = project("main");
        Files.createDirectories(ProjectStudioPaths.studioRoot(project));
        Files.writeString(
                ProjectStudioPaths.statePath(project),
                """
                {
                  "version": 1,
                  "shellLayout": {
                    "editorLayout": {
                      "contentSplitDividers": [0.2, 0.8]
                    },
                    "assetsLayout": {
                      "contentSplitDividers": [0.42]
                    }
                  },
                  "openShellState": {
                    "selectedWorkspaceId": "EDITOR"
                  },
                  "arenaLayout": {
                    "firstDivider": 0.6,
                    "secondDivider": 0.8
                  },
                  "editorRestoration": {
                    "openTabPaths": ["src/main.pbs"],
                    "activeTabPath": "src/main.pbs"
                  }
                }
                """);

        assertEquals(
                new ProjectLocalStudioState(
                        ProjectLocalStudioState.CURRENT_VERSION,
                        new ProjectLocalStudioState.ShellLayout(
                                new ProjectLocalStudioState.AssetsLayoutState(List.of(0.42d))),
                        new ProjectLocalStudioState.OpenShellState("ASSETS"),
                        new ProjectLocalStudioState.ArenaLayout(.60, .80)),
                service.load(project));
    }

    private ProjectReference project(final String name) {
        final Path projectRoot = tempDir.resolve(name);
        return new ProjectReference("Main", "1.0.0", "pbs", 1, ProjectTarget.Game, projectRoot);
    }
}
