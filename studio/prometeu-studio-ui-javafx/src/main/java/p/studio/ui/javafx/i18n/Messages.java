package p.studio.ui.javafx.i18n;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.*;
import java.util.function.Consumer;

/** UTF-8 classpath bundles with explicit English fallback and observable missing keys. */
public final class Messages {
    private final Map<StudioLanguage, Map<String, String>> bundles;
    private final Consumer<String> diagnostics;

    public Messages(
            Map<StudioLanguage, Map<String, String>> bundles, Consumer<String> diagnostics) {
        this.bundles = Map.copyOf(bundles);
        this.diagnostics = diagnostics;
    }

    public static Messages load(Consumer<String> diagnostics) {
        Map<StudioLanguage, Map<String, String>> bundles = new EnumMap<>(StudioLanguage.class);
        for (StudioLanguage language : StudioLanguage.values()) {
            String suffix = language == StudioLanguage.ENGLISH ? "en" : "pt_BR";
            String path = "/p/studio/ui/javafx/i18n/messages_" + suffix + ".properties";
            Properties bundle = new Properties();
            try (var input =
                            Objects.requireNonNull(Messages.class.getResourceAsStream(path), path);
                    var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                bundle.load(reader);
            } catch (IOException ex) {
                throw new IllegalStateException("Cannot load " + path, ex);
            }
            Map<String, String> values = new HashMap<>();
            bundle.forEach((key, value) -> values.put((String) key, (String) value));
            bundles.put(language, Map.copyOf(values));
        }
        return new Messages(bundles, diagnostics);
    }

    public String text(StudioLanguage language, String key, Object... arguments) {
        String pattern = bundles.getOrDefault(language, Map.of()).get(key);
        if (pattern == null) {
            diagnostics.accept("Missing UI key " + language + ": " + key);
            pattern = bundles.getOrDefault(StudioLanguage.ENGLISH, Map.of()).get(key);
        }
        return pattern == null
                ? "[" + key + "]"
                : new MessageFormat(pattern, language.locale()).format(arguments);
    }

    public Set<String> keys(StudioLanguage language) {
        return bundles.getOrDefault(language, Map.of()).keySet();
    }

    public Optional<String> raw(StudioLanguage language, String key) {
        return Optional.ofNullable(bundles.getOrDefault(language, Map.of()).get(key));
    }
}
