package p.studio.compiler.workspaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import p.packer.messages.assets.SceneLayerBank;
import p.studio.compiler.messages.FESurfaceContext.ArenaBankDependencies;
import p.studio.compiler.messages.FESurfaceContext.AssetTarget;
import p.studio.compiler.messages.FESurfaceContext.BankLoad;

/** One catalog per asset-surface load. Only referenced tilemaps need their layer headers read. */
final class ArenaBankPublication implements ArenaBankDependencies {
    private record Bank(int id, String address, String family, boolean packable, Path root) {}

    private final Map<Integer, Bank> byId = new HashMap<>();
    private final Map<String, List<Bank>> byUuid = new HashMap<>();
    private final Map<Integer, List<SceneLayerBank>> layers = new ConcurrentHashMap<>();
    private final TreeMap<Integer, Bank> preloaded = new TreeMap<>();
    private final ObjectMapper mapper;

    ArenaBankPublication(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    void register(
            int id,
            String uuid,
            String address,
            String family,
            boolean packable,
            boolean preload,
            Path root) {
        var bank = new Bank(id, address, family, packable, root);
        byId.put(id, bank);
        if (uuid != null)
            byUuid.computeIfAbsent(uuid.toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                    .add(bank);
        if (packable && preload && ("glyph_bank".equals(family) || "sound_bank".equals(family)))
            preloaded.put(id, bank);
    }

    @Override
    public List<BankLoad> preloaded() {
        var next = new HashMap<String, Integer>();
        var loads = new ArrayList<BankLoad>();
        for (var bank : preloaded.values()) {
            int slot = next.merge(bank.family(), 1, Integer::sum) - 1;
            loads.add(new BankLoad(bank.id(), slot, bank.family()));
        }
        return loads;
    }

    @Override
    public List<AssetTarget> dependencies(String arena, List<BankLoad> authored) {
        var needs = new TreeMap<Integer, Bank>();
        for (var load : authored) {
            if (!"scene_bank".equalsIgnoreCase(load.family())) continue;
            var map = byId.get(load.assetId());
            if (map == null)
                throw new IllegalArgumentException(
                        "Arena " + arena + " → unknown tilemap " + load.assetId());
            String path = "Arena " + arena + " → " + map.address();
            try {
                for (var layer : layers.computeIfAbsent(map.id(), ignored -> readLayers(map))) {
                    var bank = glyph(layer, path);
                    needs.put(bank.id(), bank);
                }
            } catch (java.io.UncheckedIOException failure) {
                throw new IllegalArgumentException(path + ": " + failure.getMessage(), failure);
            }
        }
        return needs.values().stream()
                .map(bank -> new AssetTarget(bank.id(), true, null, bank.address(), bank.family()))
                .toList();
    }

    private List<SceneLayerBank> readLayers(Bank map) {
        try {
            var root = map.root().toRealPath();
            var file = root.resolve(SceneLayerBank.REQUEST_FILE).toRealPath();
            if (!file.startsWith(root)) throw new IOException("Tilemap request escapes " + root);
            return SceneLayerBank.readPublishedBanks(mapper, file).stream().distinct().toList();
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private Bank glyph(SceneLayerBank layer, String path) {
        Bank bank;
        if (layer.uuid() == null) {
            bank = byId.get(layer.assetId());
        } else {
            var matches = byUuid.getOrDefault(layer.uuid().toLowerCase(Locale.ROOT), List.of());
            if (matches.size() > 1)
                throw new IllegalArgumentException(path + ": ambiguous glyph bank " + layer.uuid());
            bank = matches.isEmpty() ? null : matches.getFirst();
        }
        if (bank == null)
            throw new IllegalArgumentException(
                    path
                            + " → unknown glyph bank "
                            + (layer.uuid() == null ? layer.assetId() : layer.uuid()));
        if (!bank.packable()) {
            String reason =
                    bank.family() == null
                            ? " is excluded from the build"
                            : " has no published artifacts";
            throw new IllegalArgumentException(path + " → " + bank.address() + reason);
        }
        if (!"glyph_bank".equalsIgnoreCase(bank.family()))
            throw new IllegalArgumentException(
                    path + " → " + bank.address() + " is not a glyph bank");
        return bank;
    }
}
