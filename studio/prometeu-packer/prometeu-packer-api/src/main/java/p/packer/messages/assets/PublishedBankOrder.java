package p.packer.messages.assets;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** The dense order used by glyph and palette payloads and references in the same build. */
public record PublishedBankOrder<T>(
        Map<Integer, Integer> bySlot, Map<String, Integer> byId, List<T> rows) {
    public static <T> PublishedBankOrder<T> from(
            Iterable<T> members, ToIntFunction<T> slot, Function<T, String> id) {
        var ordered = new ArrayList<T>();
        members.forEach(ordered::add);
        ordered.sort(Comparator.comparingInt(slot));
        var slots = new HashMap<Integer, Integer>();
        var ids = new HashMap<String, Integer>();
        for (int index = 0; index < ordered.size(); index++) {
            T member = ordered.get(index);
            slots.put(slot.applyAsInt(member), index);
            String identity = id.apply(member);
            if (identity != null) ids.put(identity, index);
        }
        return new PublishedBankOrder<>(Map.copyOf(slots), Map.copyOf(ids), List.copyOf(ordered));
    }
}
