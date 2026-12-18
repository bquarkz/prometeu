package p.studio.compiler.messages;

import java.util.*;
import p.studio.compiler.messages.FESurfaceContext.AssetTarget;
import p.studio.compiler.messages.FESurfaceContext.BankLoad;

/** Allocates one set of family-local slots for the arenas that start together. */
public record ArenaBankPlan(List<BankLoad> loads, Map<Integer, Integer> slots) {
    public record Requirements(List<BankLoad> explicit, Collection<AssetTarget> referenced) {}

    public static Map<String, ArenaBankPlan> allocate(
            Map<String, Requirements> arenas, List<BankLoad> preloads) {
        var occupied = new HashMap<String, Map<Integer, Integer>>();
        var assigned = new HashMap<Integer, BankLoad>();
        var resident = new HashSet<>(preloads);
        for (var preload : preloads) {
            reserve("preload", preload, occupied, assigned);
        }
        var needed = new TreeMap<Integer, AssetTarget>();
        arenas.forEach((name, inputs) -> {
            for (var load : inputs.explicit()) reserve(name, load, occupied, assigned);
            for (var target : inputs.referenced()) needed.put(target.assetId(), target);
        });
        for (var target : needed.values()) {
            if (assigned.containsKey(target.assetId())) continue;
            var family = target.bankFamily();
            var slots = occupied.computeIfAbsent(family, ignored -> new HashMap<>());
            int slot = 0;
            while (slots.containsKey(slot)) slot++;
            // SoundBank and GlyphBank resident arrays each have sixteen entries in the runtime.
            if (slot >= 16)
                throw new IllegalArgumentException(
                        "Arenas "
                                + arenas.keySet()
                                + ": no free "
                                + family
                                + " slot for "
                                + target.address());
            slots.put(slot, target.assetId());
            assigned.put(target.assetId(), new BankLoad(target.assetId(), slot, family));
        }

        var plans = new LinkedHashMap<String, ArenaBankPlan>();
        arenas.forEach((name, inputs) -> {
            var loads = new LinkedHashSet<>(inputs.explicit());
            var slots = new HashMap<Integer, Integer>();
            var local = new HashMap<Integer, BankLoad>();
            for (var load : inputs.explicit()) local.putIfAbsent(load.assetId(), load);
            for (int id :
                    inputs.referenced().stream()
                            .map(AssetTarget::assetId)
                            .distinct()
                            .sorted()
                            .toList()) {
                var load = local.getOrDefault(id, assigned.get(id));
                slots.put(id, load.slot());
                if (!resident.contains(load)) loads.add(load);
            }
            plans.put(name, new ArenaBankPlan(List.copyOf(loads), Map.copyOf(slots)));
        });
        return plans;
    }

    private static void reserve(
            String owner,
            BankLoad load,
            Map<String, Map<Integer, Integer>> occupied,
            Map<Integer, BankLoad> assigned) {
        var previous =
                occupied.computeIfAbsent(load.family(), ignored -> new HashMap<>())
                        .putIfAbsent(load.slot(), load.assetId());
        if (previous != null && previous != load.assetId())
            throw new IllegalArgumentException(
                    owner + ": conflicting " + load.family() + " banks at slot " + load.slot());
        assigned.putIfAbsent(load.assetId(), load);
    }
}
