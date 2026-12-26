package p.studio.ui.javafx.code;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.language.api.DeclarationTarget;

final class CodeCallHierarchyGraph {
    enum Direction {
        INCOMING,
        OUTGOING
    }

    record Key(Path source, int start, int end) {
        static Key of(DeclarationTarget target) {
            return new Key(target.sourceKey(), target.startUtf16(), target.endUtf16());
        }
    }

    record Destination(DefinitionTarget target, ProjectHighlightSource source, String label) {}

    record Edge(Key caller, Key callee, Key site) {}

    record Branch(Key target, List<Key> sites) {}

    private final Map<Key, Destination> destinations;
    private final Map<Key, List<Branch>> incoming;
    private final Map<Key, List<Branch>> outgoing;

    CodeCallHierarchyGraph(Map<Key, Destination> destinations, List<Edge> edges) {
        this.destinations = Map.copyOf(destinations);
        incoming = index(edges, Direction.INCOMING);
        outgoing = index(edges, Direction.OUTGOING);
    }

    Destination destination(Key key) {
        return destinations.get(key);
    }

    List<Branch> branches(Key key, Direction direction) {
        return (direction == Direction.INCOMING ? incoming : outgoing).getOrDefault(key, List.of());
    }

    private static Map<Key, List<Branch>> index(List<Edge> edges, Direction direction) {
        var index = new LinkedHashMap<Key, Map<Key, LinkedHashSet<Key>>>();
        for (var edge : edges) {
            var parent = direction == Direction.INCOMING ? edge.callee() : edge.caller();
            var child = direction == Direction.INCOMING ? edge.caller() : edge.callee();
            index.computeIfAbsent(parent, key -> new LinkedHashMap<>())
                    .computeIfAbsent(child, key -> new LinkedHashSet<>())
                    .add(edge.site());
        }
        var result = new LinkedHashMap<Key, List<Branch>>();
        index.forEach((root, groups) -> {
            var branches = new ArrayList<Branch>();
            groups.forEach((target, sites) -> branches.add(new Branch(target, List.copyOf(sites))));
            result.put(root, List.copyOf(branches));
        });
        return Map.copyOf(result);
    }
}
