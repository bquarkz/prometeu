package p.studio.ui.javafx.code;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import p.studio.language.api.FoldingRegion;

final class CodeFoldingRegions {
    private CodeFoldingRegions() {}

    record Region(int first, int last, Optional<String> identity) {
        boolean contains(int line) {
            return line >= first && line <= last;
        }

        boolean hides(int line) {
            return line > first && line <= last;
        }
    }

    private record Lines(int first, int last) {}

    static List<Region> project(String text, List<FoldingRegion> source) {
        var lineStarts = new ArrayList<Integer>();
        lineStarts.add(0);
        for (int offset = 0; offset < text.length(); offset++) {
            if (text.charAt(offset) == '\n') lineStarts.add(offset + 1);
        }

        var counts = new HashMap<String, Integer>();
        var byLines = new LinkedHashMap<Lines, Set<String>>();
        for (var region : source) {
            int start = region.startUtf16();
            int end = region.endUtf16();
            if (start >= end || !validBoundary(text, start) || !validBoundary(text, end)) continue;
            var identity = region.identity().filter(value -> !value.isBlank());
            identity.ifPresent(value -> counts.merge(value, 1, Integer::sum));
            var lines = new Lines(lineOf(lineStarts, start), lineOf(lineStarts, end - 1));
            if (lines.last() > lines.first()) {
                var identities = byLines.computeIfAbsent(lines, ignored -> new HashSet<>());
                identity.ifPresent(identities::add);
            }
        }

        var sorted =
                byLines.entrySet().stream()
                        .map(entry ->
                                new Region(
                                        entry.getKey().first(),
                                        entry.getKey().last(),
                                        uniqueIdentity(entry.getValue(), counts)))
                        .sorted(
                                Comparator.comparingInt(Region::first)
                                        .thenComparing(
                                                Comparator.comparingInt(Region::last).reversed()))
                        .toList();
        var containing = new ArrayDeque<Region>();
        var result = new ArrayList<Region>();
        for (var region : sorted) {
            while (!containing.isEmpty() && containing.peek().last() <= region.first()) {
                containing.pop();
            }
            if (!containing.isEmpty() && containing.peek().last() < region.last()) continue;
            containing.push(region);
            result.add(region);
        }
        return List.copyOf(result);
    }

    private static Optional<String> uniqueIdentity(
            Set<String> identities, Map<String, Integer> counts) {
        if (identities.size() != 1) return Optional.empty();
        var identity = identities.iterator().next();
        return counts.get(identity) == 1 ? Optional.of(identity) : Optional.empty();
    }

    private static boolean validBoundary(String text, int offset) {
        return offset >= 0
                && offset <= text.length()
                && (offset == 0
                        || offset == text.length()
                        || !Character.isSurrogatePair(
                                text.charAt(offset - 1), text.charAt(offset)));
    }

    private static int lineOf(List<Integer> starts, int offset) {
        int position = Collections.binarySearch(starts, offset);
        return position >= 0 ? position : -position - 2;
    }

    static Set<String> identities(Set<Region> collapsed) {
        return collapsed.stream()
                .flatMap(region -> region.identity().stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    static Set<Region> reconcile(List<Region> regions, Set<String> previous) {
        return regions.stream()
                .filter(region -> region.identity().filter(previous::contains).isPresent())
                .collect(Collectors.toUnmodifiableSet());
    }
}
