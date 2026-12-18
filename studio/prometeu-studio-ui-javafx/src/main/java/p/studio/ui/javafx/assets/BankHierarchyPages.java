package p.studio.ui.javafx.assets;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import p.assets.AssetNamespace;
import p.studio.api.assets.BankIndex;
import p.studio.api.assets.GlyphBanks.Bank;
import p.studio.api.assets.SoundBanks;

/**
 * One hierarchy snapshot shared by successive searches. Only materialize metadata for matching
 * paths.
 */
final class BankHierarchyPages {
    private final Path assets;
    private final BankIndex<Bank> index;
    private final Map<Path, SoundBanks.Bank> sounds;
    private final List<Path> roots;
    private final Map<Path, Bank> cache = new ConcurrentHashMap<>();

    private final Set<Path> unavailable = ConcurrentHashMap.newKeySet();

    BankHierarchyPages(Path assets, BankIndex<Bank> index, List<SoundBanks.Bank> audio) {
        this.assets = assets;
        this.index = index;
        var audioByPath = new HashMap<Path, SoundBanks.Bank>();
        for (var bank : audio) if (!bank.music()) audioByPath.put(soundRoot(assets, bank), bank);
        sounds = Map.copyOf(audioByPath);
        var all =
                new TreeSet<>(
                        Comparator.comparing(this::address, String.CASE_INSENSITIVE_ORDER)
                                .thenComparing(Comparator.naturalOrder()));
        all.addAll(index.roots());
        all.addAll(sounds.keySet());
        roots = List.copyOf(all);
    }

    static Path soundRoot(Path assets, SoundBanks.Bank bank) {
        return assets.resolve(bank.relativeRoot());
    }

    BankHierarchyPages withGlyphIndex(BankIndex<Bank> glyphs) {
        return new BankHierarchyPages(assets, glyphs, List.copyOf(sounds.values()));
    }

    Bank glyph(Path path) {
        return cache.get(path);
    }

    SoundBanks.Bank sound(Path path) {
        return sounds.get(path);
    }

    String address(Path path) {
        var bank = sounds.get(path);
        String address =
                bank == null
                        ? AssetNamespace.GLYPH_BANK.address(assets.relativize(path).toString())
                        : bank.address();
        return address.substring("assets.".length());
    }

    void update(Bank bank) {
        cache.put(bank.root(), bank);
    }

    List<Path> search(String text) {
        String query = text.strip().toLowerCase(Locale.ROOT);
        if (query.isEmpty() && unavailable.isEmpty()) return roots;
        return roots.stream()
                .filter(path -> !unavailable.contains(path))
                .filter(path ->
                        query.isEmpty()
                                || ("assets." + address(path))
                                        .toLowerCase(Locale.ROOT)
                                        .contains(query))
                .toList();
    }

    boolean hasUnavailable(List<Path> paths) {
        return !unavailable.isEmpty() && !Collections.disjoint(unavailable, paths);
    }

    List<Path> read(List<Path> page) {
        var missing =
                page.stream()
                        .filter(path -> !cache.containsKey(path) && !sounds.containsKey(path))
                        .toList();
        if (!missing.isEmpty()) {
            for (var bank : index.reader().apply(missing)) cache.putIfAbsent(bank.root(), bank);
            for (var path : missing) if (!cache.containsKey(path)) unavailable.add(path);
        }
        return page.stream().filter(path -> !unavailable.contains(path)).toList();
    }
}
