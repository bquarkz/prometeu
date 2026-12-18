package p.studio.api.assets;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

/** Ordered roots of the indexed banks. Row metadata is read by page. */
public record BankIndex<T>(List<Path> roots, Function<List<Path>, List<T>> reader) {
    public BankIndex {
        roots = List.copyOf(roots);
    }

    public static <T> BankIndex<T> of(List<T> rows, Function<T, Path> root) {
        var indexed = new LinkedHashMap<Path, T>();
        rows.forEach(row -> indexed.put(root.apply(row), row));
        return new BankIndex<>(
                List.copyOf(indexed.keySet()), paths -> paths.stream().map(indexed::get).toList());
    }
}
