package p.studio.api.project;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record ProjectLocalStudioState(
        int version,
        ShellLayout shellLayout,
        OpenShellState openShellState,
        ArenaLayout arenaLayout,
        ArenaLayout prefabLayout,
        CodeLayout codeLayout,
        CodeTreeState codeTreeState,
        CodeDocumentsState codeDocumentsState,
        CodeEditorState codeEditorState,
        LogLayout logLayout,
        SceneViewState sceneViewState) {
    public static final int CURRENT_VERSION = 1;

    public ProjectLocalStudioState(
            int version, ShellLayout shellLayout, OpenShellState openShellState) {
        this(version, shellLayout, openShellState, ArenaLayout.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout) {
        this(version, shellLayout, openShellState, arenaLayout, ArenaLayout.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout) {
        this(version, shellLayout, openShellState, arenaLayout, prefabLayout, CodeLayout.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout,
            CodeLayout codeLayout) {
        this(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                CodeTreeState.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout,
            CodeLayout codeLayout,
            CodeTreeState codeTreeState) {
        this(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                CodeDocumentsState.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout,
            CodeLayout codeLayout,
            CodeTreeState codeTreeState,
            CodeDocumentsState codeDocumentsState) {
        this(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                CodeEditorState.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout,
            CodeLayout codeLayout,
            CodeTreeState codeTreeState,
            CodeDocumentsState codeDocumentsState,
            CodeEditorState codeEditorState) {
        this(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                LogLayout.DEFAULT);
    }

    public ProjectLocalStudioState(
            int version,
            ShellLayout shellLayout,
            OpenShellState openShellState,
            ArenaLayout arenaLayout,
            ArenaLayout prefabLayout,
            CodeLayout codeLayout,
            CodeTreeState codeTreeState,
            CodeDocumentsState codeDocumentsState,
            CodeEditorState codeEditorState,
            LogLayout logLayout) {
        this(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                SceneViewState.DEFAULT);
    }

    public ProjectLocalStudioState {
        codeLayout = codeLayout == null ? CodeLayout.DEFAULT : codeLayout;
        codeTreeState = codeTreeState == null ? CodeTreeState.DEFAULT : codeTreeState;
        codeDocumentsState =
                codeDocumentsState == null ? CodeDocumentsState.DEFAULT : codeDocumentsState;
        codeEditorState = codeEditorState == null ? CodeEditorState.DEFAULT : codeEditorState;
        logLayout = logLayout == null ? LogLayout.DEFAULT : logLayout;
        sceneViewState = sceneViewState == null ? SceneViewState.DEFAULT : sceneViewState;
        arenaLayout = arenaLayout == null ? ArenaLayout.DEFAULT : arenaLayout;
        prefabLayout = prefabLayout == null ? ArenaLayout.DEFAULT : prefabLayout;
        version = version <= 0 ? CURRENT_VERSION : version;
        shellLayout = shellLayout == null ? ShellLayout.defaults() : shellLayout.normalize();
        openShellState =
                openShellState == null ? OpenShellState.defaults() : openShellState.normalize();
    }

    public static ProjectLocalStudioState defaults() {
        return new ProjectLocalStudioState(
                CURRENT_VERSION, ShellLayout.defaults(), OpenShellState.defaults());
    }

    public ProjectLocalStudioState withShellLayout(ShellLayout value) {
        return new ProjectLocalStudioState(
                version,
                value,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withOpenShellState(OpenShellState value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                value,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withArenaLayout(ArenaLayout value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                value,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withPrefabLayout(ArenaLayout value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                value,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withCodeLayout(CodeLayout value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                value,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withCodeTreeState(CodeTreeState value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                value,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withCodeDocumentsState(CodeDocumentsState value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                value,
                codeEditorState,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withCodeEditorState(CodeEditorState value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                value,
                logLayout,
                sceneViewState);
    }

    public ProjectLocalStudioState withLogLayout(LogLayout value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                value,
                sceneViewState);
    }

    public ProjectLocalStudioState withSceneViewState(SceneViewState value) {
        return new ProjectLocalStudioState(
                version,
                shellLayout,
                openShellState,
                arenaLayout,
                prefabLayout,
                codeLayout,
                codeTreeState,
                codeDocumentsState,
                codeEditorState,
                logLayout,
                value);
    }

    /** Local presentation settings, separate from the Play composition. */
    public record SceneViewState(
            String activeScene,
            List<SceneViewEntry> scenes,
            double zoom,
            double centerX,
            double centerY,
            double inactiveOpacity,
            List<PrefabViewEntry> prefabViews,
            AuthoringLogLayout sceneLog,
            AuthoringLogLayout prefabLog) {
        public SceneViewState(
                String activeScene,
                List<SceneViewEntry> scenes,
                double zoom,
                double centerX,
                double centerY,
                double inactiveOpacity,
                List<PrefabViewEntry> prefabViews) {
            this(
                    activeScene,
                    scenes,
                    zoom,
                    centerX,
                    centerY,
                    inactiveOpacity,
                    prefabViews,
                    null,
                    null);
        }

        public SceneViewState(
                String activeScene,
                List<SceneViewEntry> scenes,
                double zoom,
                double centerX,
                double centerY,
                double inactiveOpacity) {
            this(activeScene, scenes, zoom, centerX, centerY, inactiveOpacity, List.of());
        }

        public SceneViewState withPrefabViews(List<PrefabViewEntry> views) {
            return new SceneViewState(
                    activeScene,
                    scenes,
                    zoom,
                    centerX,
                    centerY,
                    inactiveOpacity,
                    views,
                    sceneLog,
                    prefabLog);
        }

        public SceneViewState withAuthoringLogs(
                AuthoringLogLayout scene, AuthoringLogLayout prefab) {
            return new SceneViewState(
                    activeScene,
                    scenes,
                    zoom,
                    centerX,
                    centerY,
                    inactiveOpacity,
                    prefabViews,
                    scene,
                    prefab);
        }

        public static final SceneViewState DEFAULT =
                new SceneViewState(null, List.of(), 1, 0, 0, 0.5);

        public SceneViewState {
            sceneLog = sceneLog == null ? AuthoringLogLayout.DEFAULT : sceneLog;
            prefabLog = prefabLog == null ? AuthoringLogLayout.DEFAULT : prefabLog;
            if (activeScene != null && activeScene.isBlank()) activeScene = null;
            if (!Double.isFinite(zoom) || zoom < 0.05 || zoom > 64) zoom = 1;
            if (!Double.isFinite(centerX)) centerX = 0;
            if (!Double.isFinite(centerY)) centerY = 0;
            if (!Double.isFinite(inactiveOpacity) || inactiveOpacity < 0 || inactiveOpacity > 1)
                inactiveOpacity = 0.5;
            var filtered = new ArrayList<SceneViewEntry>();
            var names = new HashSet<String>();
            if (scenes != null)
                for (var entry : scenes) {
                    if (entry != null && names.add(entry.name())) filtered.add(entry);
                    if (filtered.size() == 4096) break;
                }
            scenes = List.copyOf(filtered);
            var views = new ArrayList<PrefabViewEntry>();
            var ids = new HashSet<String>();
            if (prefabViews != null)
                for (var entry : prefabViews) {
                    if (entry != null && ids.add(entry.id())) views.add(entry);
                    if (views.size() == 4096) break;
                }
            prefabViews = List.copyOf(views);
        }
    }

    public record AuthoringLogLayout(boolean visible, double divider) {
        public static final AuthoringLogLayout DEFAULT = new AuthoringLogLayout(true, .70);

        public AuthoringLogLayout {
            if (!Double.isFinite(divider) || divider < .1 || divider > .9) divider = .70;
        }
    }

    public record PrefabViewEntry(
            String id,
            double zoom,
            double centerX,
            double centerY,
            boolean framed,
            List<String> hiddenObjects) {
        public PrefabViewEntry {
            if (id == null || id.isBlank())
                throw new IllegalArgumentException("Expected a prefab id");
            id = UUID.fromString(id).toString();
            if (!Double.isFinite(zoom) || zoom < .05 || zoom > 64) zoom = 1;
            if (!Double.isFinite(centerX)) centerX = 0;
            if (!Double.isFinite(centerY)) centerY = 0;
            hiddenObjects =
                    hiddenObjects == null
                            ? List.of()
                            : hiddenObjects.stream()
                                    .filter(value -> value != null && !value.isBlank())
                                    .distinct()
                                    .limit(4096)
                                    .toList();
        }
    }

    public record SceneViewEntry(
            String name,
            boolean visible,
            boolean objectsVisible,
            boolean locked,
            List<String> hiddenObjects,
            boolean tilemapsVisible,
            List<String> hiddenTilemaps) {
        public SceneViewEntry(
                String name, boolean visible, boolean objectsVisible, boolean locked) {
            this(name, visible, objectsVisible, locked, List.of(), true, List.of());
        }

        public SceneViewEntry(
                String name,
                boolean visible,
                boolean objectsVisible,
                boolean locked,
                List<String> hiddenObjects) {
            this(name, visible, objectsVisible, locked, hiddenObjects, true, List.of());
        }

        public SceneViewEntry {
            if (name == null || name.isBlank())
                throw new IllegalArgumentException("Expected a Scene name");
            hiddenObjects =
                    hiddenObjects == null
                            ? List.of()
                            : hiddenObjects.stream()
                                    .filter(id -> id != null && !id.isBlank())
                                    .distinct()
                                    .limit(4096)
                                    .toList();
            hiddenTilemaps =
                    hiddenTilemaps == null
                            ? List.of()
                            : hiddenTilemaps.stream()
                                    .filter(id -> id != null && !id.isBlank())
                                    .distinct()
                                    .limit(4096)
                                    .toList();
        }
    }

    /** User-resized metadata columns; the message column fills the remaining width. */
    public record LogLayout(List<Double> gameplay, List<Double> code) {
        public static final LogLayout DEFAULT = new LogLayout(List.of(), List.of());

        public LogLayout {
            gameplay = widths(gameplay);
            code = widths(code);
        }

        private static List<Double> widths(List<Double> value) {
            if (value == null
                    || value.size() != 5
                    || value.stream()
                            .anyMatch(width ->
                                    width == null
                                            || !Double.isFinite(width)
                                            || width < 10
                                            || width > 4000)) return List.of();
            return List.copyOf(value);
        }

        public LogLayout withGameplay(List<Double> value) {
            return new LogLayout(value, code);
        }

        public LogLayout withCode(List<Double> value) {
            return new LogLayout(gameplay, value);
        }
    }

    /** Project-local multiplier for the Code editor font size. */
    public record CodeEditorState(double fontScale, List<CodeBreakpoint> breakpoints) {
        public static final double MIN_FONT_SCALE = 0.5;
        public static final double MAX_FONT_SCALE = 3.0;
        private static final double DEFAULT_FONT_SCALE = 1.0;
        public static final CodeEditorState DEFAULT =
                new CodeEditorState(DEFAULT_FONT_SCALE, List.of());

        public CodeEditorState(double fontScale) {
            this(fontScale, List.of());
        }

        public CodeEditorState {
            if (!(fontScale >= MIN_FONT_SCALE && fontScale <= MAX_FONT_SCALE)) {
                fontScale = DEFAULT_FONT_SCALE;
            }
            if (breakpoints == null) breakpoints = List.of();
            var unique = new LinkedHashSet<CodeBreakpoint>();
            int units = 0;
            for (var point : breakpoints) {
                if (point == null || unique.contains(point)) continue;
                int size = point.source().value().length() + 64;
                if (units + size > 131072) continue;
                unique.add(point);
                units += size;
                if (unique.size() == 4096) break;
            }
            breakpoints = List.copyOf(unique);
        }

        public CodeEditorState withFontScale(double value) {
            return new CodeEditorState(value, breakpoints);
        }

        public CodeEditorState withBreakpoints(List<CodeBreakpoint> value) {
            return new CodeEditorState(fontScale, value);
        }
    }

    /** A project-local source breakpoint intent, bound to the text revision where it was placed. */
    public record CodeBreakpoint(
            CodeDocumentRef source, String revision, int line, boolean enabled) {
        public CodeBreakpoint {
            Objects.requireNonNull(source, "source");
            if (revision == null || !revision.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid source revision");
            if (line < 1) throw new IllegalArgumentException("Invalid breakpoint line");
        }
    }

    /** Ordered references to open Code documents with their selected and pinned members. */
    public record CodeDocumentsState(
            List<CodeDocumentRef> ordered, CodeDocumentRef active, List<CodeDocumentRef> pinned) {
        public static final CodeDocumentsState DEFAULT = new CodeDocumentsState(List.of(), null);

        public CodeDocumentsState(List<CodeDocumentRef> ordered, CodeDocumentRef active) {
            this(ordered, active, List.of());
        }

        public CodeDocumentsState {
            ordered = bounded(ordered);
            if (active != null && !ordered.contains(active)) {
                active = null;
            }
            if (pinned == null || pinned.isEmpty()) {
                pinned = List.of();
            } else {
                var references = new HashSet<>(pinned);
                pinned = ordered.stream().filter(references::contains).toList();
            }
        }

        private static List<CodeDocumentRef> bounded(List<CodeDocumentRef> references) {
            if (references == null) {
                return List.of();
            }
            final var saved = new LinkedHashSet<CodeDocumentRef>();
            int units = 0;
            for (final var reference : references) {
                if (reference == null
                        || saved.contains(reference)
                        || units + reference.value().length() > 131072) {
                    continue;
                }
                saved.add(reference);
                units += reference.value().length();
                if (saved.size() == 4096 || units == 131072) {
                    break;
                }
            }
            return List.copyOf(saved);
        }
    }

    /** The original value supplied to the corresponding project document request. */
    public record CodeDocumentRef(Kind kind, String value) {
        public enum Kind {
            FILE,
            SOLUTION,
            INSTALLED,
            GENERATED
        }

        public CodeDocumentRef {
            Objects.requireNonNull(kind, "kind");
            if (value == null || value.length() > 4096 || value.isBlank()) {
                throw new IllegalArgumentException(
                        "Code document reference must be nonblank and at most 4096 UTF-16 units");
            }
        }
    }

    /** Null keeps a navigator's default. An empty list explicitly collapses it. */
    public record CodeTreeState(
            List<String> files, List<String> solution, List<String> dependencies) {
        public static final CodeTreeState DEFAULT = new CodeTreeState(null, null, null);

        public CodeTreeState {
            files = bounded(files);
            solution = bounded(solution);
            dependencies = bounded(dependencies);
        }

        public CodeTreeState withFiles(List<String> value) {
            return new CodeTreeState(value, solution, dependencies);
        }

        public CodeTreeState withSolution(List<String> value) {
            return new CodeTreeState(files, value, dependencies);
        }

        public CodeTreeState withDependencies(List<String> value) {
            return new CodeTreeState(files, solution, value);
        }

        private static List<String> bounded(List<String> ids) {
            if (ids == null) {
                return null;
            }
            final var saved = new LinkedHashSet<String>();
            int units = 0;
            for (final var id : ids) {
                if (id == null || id.length() > 4096 || id.isBlank() || saved.contains(id)) {
                    continue;
                }
                if (saved.size() == 4096 || units + id.length() > 131072) {
                    break;
                }
                saved.add(id);
                units += id.length();
            }
            return saved.isEmpty() && !ids.isEmpty() ? null : List.copyOf(saved);
        }
    }

    /** Preferred divider ratios for Code. Widths measure each side from its own edge. */
    public record CodeLayout(
            double leftWidth,
            double rightWidth,
            double leftDivider,
            double rightDivider,
            double editorDivider,
            double lowerDivider,
            double stackMemoryDivider,
            double problemsDivider) {
        private static final double DEFAULT_LEFT_WIDTH = .15;
        private static final double DEFAULT_RIGHT_WIDTH = .15;
        private static final double DEFAULT_LEFT_DIVIDER = .55;
        private static final double DEFAULT_RIGHT_DIVIDER = .50;
        private static final double DEFAULT_EDITOR_DIVIDER = .70;
        private static final double DEFAULT_LOWER_DIVIDER = .53;
        private static final double DEFAULT_STACK_MEMORY_DIVIDER = .50;
        private static final double DEFAULT_PROBLEMS_DIVIDER = .60;

        public static final CodeLayout DEFAULT =
                new CodeLayout(
                        DEFAULT_LEFT_WIDTH,
                        DEFAULT_RIGHT_WIDTH,
                        DEFAULT_LEFT_DIVIDER,
                        DEFAULT_RIGHT_DIVIDER,
                        DEFAULT_EDITOR_DIVIDER,
                        DEFAULT_LOWER_DIVIDER,
                        DEFAULT_STACK_MEMORY_DIVIDER,
                        DEFAULT_PROBLEMS_DIVIDER);

        public CodeLayout(
                double leftWidth,
                double rightWidth,
                double leftDivider,
                double rightDivider,
                double editorDivider,
                double lowerDivider) {
            this(
                    leftWidth,
                    rightWidth,
                    leftDivider,
                    rightDivider,
                    editorDivider,
                    lowerDivider,
                    DEFAULT_STACK_MEMORY_DIVIDER);
        }

        public CodeLayout(
                double leftWidth,
                double rightWidth,
                double leftDivider,
                double rightDivider,
                double editorDivider,
                double lowerDivider,
                double stackMemoryDivider) {
            this(
                    leftWidth,
                    rightWidth,
                    leftDivider,
                    rightDivider,
                    editorDivider,
                    lowerDivider,
                    stackMemoryDivider,
                    DEFAULT_PROBLEMS_DIVIDER);
        }

        public CodeLayout {
            leftWidth = ratio(leftWidth, DEFAULT_LEFT_WIDTH);
            rightWidth = ratio(rightWidth, DEFAULT_RIGHT_WIDTH);
            if (leftWidth + rightWidth >= 1) {
                leftWidth = DEFAULT_LEFT_WIDTH;
                rightWidth = DEFAULT_RIGHT_WIDTH;
            }
            leftDivider = ratio(leftDivider, DEFAULT_LEFT_DIVIDER);
            rightDivider = ratio(rightDivider, DEFAULT_RIGHT_DIVIDER);
            editorDivider = ratio(editorDivider, DEFAULT_EDITOR_DIVIDER);
            lowerDivider = ratio(lowerDivider, DEFAULT_LOWER_DIVIDER);
            stackMemoryDivider = ratio(stackMemoryDivider, DEFAULT_STACK_MEMORY_DIVIDER);
            problemsDivider = ratio(problemsDivider, DEFAULT_PROBLEMS_DIVIDER);
        }

        private static double ratio(double value, double fallback) {
            return value > 0 && value < 1 ? value : fallback;
        }
    }

    public record ArenaLayout(double firstDivider, double secondDivider) {
        public static final ArenaLayout DEFAULT = new ArenaLayout(.70, .85);

        public ArenaLayout {
            if (!(firstDivider > 0 && firstDivider < secondDivider && secondDivider < 1)) {
                firstDivider = .70;
                secondDivider = .85;
            }
        }
    }

    public record ShellLayout(AssetsLayoutState assetsLayout) {
        public ShellLayout {
            assetsLayout =
                    assetsLayout == null ? AssetsLayoutState.defaults() : assetsLayout.normalize();
        }

        public static ShellLayout defaults() {
            return new ShellLayout(AssetsLayoutState.defaults());
        }

        private ShellLayout normalize() {
            return new ShellLayout(assetsLayout);
        }
    }

    public record AssetsLayoutState(List<Double> contentSplitDividers) {
        public AssetsLayoutState {
            contentSplitDividers = normalizeDividerPositions(contentSplitDividers);
        }

        public static AssetsLayoutState defaults() {
            return new AssetsLayoutState(List.of());
        }

        private AssetsLayoutState normalize() {
            return new AssetsLayoutState(contentSplitDividers);
        }
    }

    public record OpenShellState(String selectedWorkspaceId) {
        public OpenShellState {
            selectedWorkspaceId = normalizeText(selectedWorkspaceId);
            if ("EDITOR".equals(selectedWorkspaceId)) {
                selectedWorkspaceId = "ASSETS";
            }
        }

        public static OpenShellState defaults() {
            return new OpenShellState(null);
        }

        private OpenShellState normalize() {
            return new OpenShellState(selectedWorkspaceId);
        }
    }

    private static String normalizeText(String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static List<Double> normalizeDividerPositions(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        final List<Double> normalized = new ArrayList<>();
        for (Double value : values) {
            if (value != null && !value.isNaN() && !value.isInfinite()) {
                normalized.add(Math.max(0.0d, Math.min(1.0d, value)));
            }
        }
        return List.copyOf(normalized);
    }
}
