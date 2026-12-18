package p.studio.api.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ordered membership of the editor's Play session, independent of Scene authoring. */
public record ScenePlayComposition(List<Row> scenes) {
    public record Row(String name, boolean loaded) {}

    public ScenePlayComposition {
        scenes = List.copyOf(scenes);
        if (scenes.stream().anyMatch(row -> row.name() == null || row.name().isBlank())
                || scenes.stream().map(Row::name).distinct().count() != scenes.size())
            throw new IllegalArgumentException("Expected unique Scene names in Play composition");
        if (!scenes.isEmpty() && scenes.stream().noneMatch(Row::loaded))
            throw new IllegalArgumentException("Play requires a loaded Scene");
    }

    public Map<String, Boolean> selection() {
        var entries = new LinkedHashMap<String, Boolean>();
        for (Row row : scenes) entries.put(row.name(), row.loaded());
        return Collections.unmodifiableMap(entries);
    }

    public ScenePlayComposition change(String name, boolean loaded) {
        var next = new ArrayList<>(scenes);
        next.replaceAll(row -> row.name().equals(name) ? new Row(name, loaded) : row);
        if (next.stream().noneMatch(row -> row.name().equals(name)))
            next.add(new Row(name, loaded));
        return new ScenePlayComposition(next);
    }

    public ScenePlayComposition remove(String name) {
        if (scenes.size() == 1)
            throw new IllegalArgumentException("Keep at least one loaded Scene");
        return new ScenePlayComposition(
                scenes.stream().filter(row -> !row.name().equals(name)).toList());
    }

    public ScenePlayComposition move(int from, int to) {
        var next = new ArrayList<>(scenes);
        next.add(to, next.remove(from));
        return new ScenePlayComposition(next);
    }
}
