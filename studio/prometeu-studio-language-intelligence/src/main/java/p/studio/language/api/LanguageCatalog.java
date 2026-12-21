package p.studio.language.api;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class LanguageCatalog {
    private final Map<String, LanguageProvider> providers;

    public LanguageCatalog(Collection<? extends LanguageProvider> providers) {
        var entries = new HashMap<String, LanguageProvider>();
        for (var provider : providers) {
            if (entries.putIfAbsent(provider.id(), provider) != null) {
                throw new IllegalArgumentException("Duplicate language: " + provider.id());
            }
        }
        this.providers = Map.copyOf(entries);
    }

    public Optional<LanguageProvider> find(String id) {
        return Optional.ofNullable(providers.get(id));
    }
}
