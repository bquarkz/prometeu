package p.studio.core.project;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectLocalStudioState.CodeLayout;
import p.studio.api.project.ProjectLocalStudioState.CodeTreeState;
import p.studio.api.project.ProjectReference;

public final class ProjectLocalStudioStateStore {
    private final ObjectMapper mapper;

    public ProjectLocalStudioStateStore(ObjectMapper mapper) {
        this.mapper =
                Objects.requireNonNull(mapper, "mapper")
                        .copy()
                        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .enable(SerializationFeature.INDENT_OUTPUT);
    }

    public ProjectLocalStudioState load(ProjectReference project) {
        final Path path = ProjectStudioPaths.statePath(project);
        if (!Files.isRegularFile(path)) {
            return ProjectLocalStudioState.defaults();
        }
        try {
            if (!(mapper.readTree(path.toFile()) instanceof ObjectNode document)) {
                return ProjectLocalStudioState.defaults();
            }
            JsonNode codeLayout = document.remove("codeLayout");
            JsonNode codeTreeState = document.remove("codeTreeState");
            JsonNode codeDocumentsState = document.remove("codeDocumentsState");
            JsonNode codeEditorState = document.remove("codeEditorState");
            JsonNode logLayout = document.remove("logLayout");
            JsonNode sceneViewState = document.remove("sceneViewState");
            var loaded = mapper.treeToValue(document, ProjectLocalStudioState.class);
            return loaded.version() == ProjectLocalStudioState.CURRENT_VERSION
                    ? loaded.withCodeLayout(readCodeLayout(codeLayout))
                            .withCodeTreeState(readCodeTreeState(codeTreeState))
                            .withCodeDocumentsState(readCodeDocumentsState(codeDocumentsState))
                            .withCodeEditorState(readCodeEditorState(codeEditorState))
                            .withLogLayout(readLogLayout(logLayout))
                            .withSceneViewState(readSceneViewState(sceneViewState))
                    : ProjectLocalStudioState.defaults();
        } catch (IOException | RuntimeException ignored) {
            return ProjectLocalStudioState.defaults();
        }
    }

    private static ProjectLocalStudioState.SceneViewState readSceneViewState(JsonNode node) {
        if (node == null || !node.isObject()) return ProjectLocalStudioState.SceneViewState.DEFAULT;
        var entries = new ArrayList<ProjectLocalStudioState.SceneViewEntry>();
        if (node.path("scenes").isArray()) {
            for (var entry : node.path("scenes")) {
                if (!entry.path("name").isTextual() || entry.path("name").asText().isBlank())
                    continue;
                entries.add(
                        new ProjectLocalStudioState.SceneViewEntry(
                                entry.path("name").textValue(),
                                !entry.path("visible").isBoolean()
                                        || entry.path("visible").booleanValue(),
                                !entry.path("objectsVisible").isBoolean()
                                        || entry.path("objectsVisible").booleanValue(),
                                entry.path("locked").isBoolean()
                                        && entry.path("locked").booleanValue(),
                                readBranchIds(entry.path("hiddenObjects")),
                                !entry.path("tilemapsVisible").isBoolean()
                                        || entry.path("tilemapsVisible").booleanValue(),
                                readBranchIds(entry.path("hiddenTilemaps"))));
                if (entries.size() == 4096) break;
            }
        }
        var prefabViews = new ArrayList<ProjectLocalStudioState.PrefabViewEntry>();
        if (node.path("prefabViews").isArray()) {
            for (var item : node.path("prefabViews")) {
                if (!item.path("id").isTextual() || item.path("id").asText().isBlank()) continue;
                try {
                    prefabViews.add(
                            new ProjectLocalStudioState.PrefabViewEntry(
                                    item.path("id").textValue(),
                                    number(item, "zoom"),
                                    number(item, "centerX"),
                                    number(item, "centerY"),
                                    item.path("framed").asBoolean(false),
                                    readBranchIds(item.path("hiddenObjects"))));
                } catch (IllegalArgumentException ignored) {
                    // A malformed local preference must not reset other editor state.
                }
                if (prefabViews.size() == 4096) break;
            }
        }
        return new ProjectLocalStudioState.SceneViewState(
                node.path("activeScene").isTextual() ? node.path("activeScene").textValue() : null,
                entries,
                number(node, "zoom"),
                number(node, "centerX"),
                number(node, "centerY"),
                number(node, "inactiveOpacity"),
                prefabViews,
                readAuthoringLog(node.path("sceneLog")),
                readAuthoringLog(node.path("prefabLog")));
    }

    private static ProjectLocalStudioState.AuthoringLogLayout readAuthoringLog(JsonNode node) {
        if (!node.isObject()) return ProjectLocalStudioState.AuthoringLogLayout.DEFAULT;
        return new ProjectLocalStudioState.AuthoringLogLayout(
                !node.path("visible").isBoolean() || node.path("visible").booleanValue(),
                number(node, "divider"));
    }

    private static ProjectLocalStudioState.LogLayout readLogLayout(JsonNode node) {
        if (node == null || !node.isObject()) return ProjectLocalStudioState.LogLayout.DEFAULT;
        return new ProjectLocalStudioState.LogLayout(
                readWidths(node.path("gameplay")), readWidths(node.path("code")));
    }

    private static List<Double> readWidths(JsonNode node) {
        if (!node.isArray() || node.size() != 5) return List.of();
        var widths = new ArrayList<Double>();
        for (var entry : node) {
            if (!entry.isNumber()) return List.of();
            widths.add(entry.doubleValue());
        }
        return widths;
    }

    private static CodeLayout readCodeLayout(JsonNode node) {
        if (node == null || !node.isObject()) {
            return CodeLayout.DEFAULT;
        }
        return new CodeLayout(
                number(node, "leftWidth"),
                number(node, "rightWidth"),
                number(node, "leftDivider"),
                number(node, "rightDivider"),
                number(node, "editorDivider"),
                number(node, "lowerDivider"),
                number(node, "stackMemoryDivider"),
                number(node, "problemsDivider"));
    }

    private static CodeTreeState readCodeTreeState(JsonNode node) {
        return node != null && node.isObject()
                ? new CodeTreeState(
                        readBranchIds(node.path("files")),
                        readBranchIds(node.path("solution")),
                        readBranchIds(node.path("dependencies")))
                : CodeTreeState.DEFAULT;
    }

    private static List<String> readBranchIds(JsonNode node) {
        if (!node.isArray()) {
            return null;
        }
        final var ids = new ArrayList<String>();
        for (final var element : node) {
            if (element.isTextual()) {
                ids.add(element.textValue());
            }
        }
        return ids.isEmpty() && !node.isEmpty() ? null : ids;
    }

    private static CodeDocumentsState readCodeDocumentsState(JsonNode node) {
        if (node == null || !node.path("ordered").isArray()) {
            return CodeDocumentsState.DEFAULT;
        }
        return new CodeDocumentsState(
                readCodeDocumentRefs(node.path("ordered")),
                readCodeDocumentRef(node.path("active")),
                readCodeDocumentRefs(node.path("pinned")));
    }

    private static List<CodeDocumentRef> readCodeDocumentRefs(JsonNode node) {
        if (!node.isArray()) {
            return List.of();
        }
        final var references = new ArrayList<CodeDocumentRef>();
        for (final var element : node) {
            final var reference = readCodeDocumentRef(element);
            if (reference != null) {
                references.add(reference);
            }
        }
        return references;
    }

    private static CodeDocumentRef readCodeDocumentRef(JsonNode node) {
        final var kind = node.path("kind");
        final var value = node.path("value");
        if (!kind.isTextual() || !value.isTextual()) {
            return null;
        }
        try {
            return new CodeDocumentRef(
                    CodeDocumentRef.Kind.valueOf(kind.textValue()), value.textValue());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static CodeEditorState readCodeEditorState(JsonNode node) {
        if (node == null || !node.isObject()) return CodeEditorState.DEFAULT;
        var points = new ArrayList<CodeBreakpoint>();
        var entries = node.path("breakpoints");
        if (entries.isArray())
            for (var entry : entries) {
                var source = readCodeDocumentRef(entry.path("source"));
                var revision = entry.path("revision");
                var line = entry.path("line");
                var enabled = entry.path("enabled");
                if (source == null
                        || !revision.isTextual()
                        || !line.isIntegralNumber()
                        || !line.canConvertToInt()
                        || !enabled.isBoolean()) continue;
                try {
                    points.add(
                            new CodeBreakpoint(
                                    source,
                                    revision.textValue(),
                                    line.intValue(),
                                    enabled.booleanValue()));
                } catch (IllegalArgumentException ignored) {
                }
                if (points.size() == 4096) break;
            }
        return new CodeEditorState(number(node, "fontScale"), points);
    }

    private static double number(JsonNode node, String name) {
        var value = node.path(name);
        return value.isNumber() ? value.doubleValue() : Double.NaN;
    }

    public void save(ProjectReference project, ProjectLocalStudioState state) {
        final Path path = ProjectStudioPaths.statePath(project);
        AtomicProjectJson.write(path, mapper, Objects.requireNonNull(state, "state"));
    }
}
