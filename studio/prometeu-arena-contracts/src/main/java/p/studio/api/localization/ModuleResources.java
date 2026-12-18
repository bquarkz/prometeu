package p.studio.api.localization;

import java.util.Locale;
import java.util.Objects;

/** Language-neutral lookup of authoring resources belonging to a resolved module. */
public final class ModuleResources {
    private ModuleResources() {}

    public enum Format {
        TEXT,
        MARKDOWN
    }

    /** Module identity is supplied by the language provider, not inferred from the key. */
    public record ResourceId(String module, String key, Format format) {
        public ResourceId {
            if (module == null || module.isBlank() || key == null || key.isBlank())
                throw new IllegalArgumentException("Module and resource key are required");
            Objects.requireNonNull(format, "format");
        }
    }

    /** A standalone helper and its original document. */
    public record Helper(ResourceId resource, String original) {
        public Helper {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(original, "original");
            if (resource.format() != Format.MARKDOWN)
                throw new IllegalArgumentException("Helpers must be Markdown");
        }
    }

    /** Providers and consumer supplements expose the same logical lookup regardless of layout. */
    @FunctionalInterface
    public interface Catalog {
        String find(ResourceId resource, String normalizedLocale);
    }

    /**
     * Resolve regional producer, regional supplement, base producer, base supplement, then
     * original.
     */
    public static String resolve(
            ResourceId resource,
            Locale locale,
            Catalog producer,
            Catalog supplement,
            String original) {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(locale, "locale");
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(supplement, "supplement");
        Objects.requireNonNull(original, "original");
        String exact = locale.toLanguageTag();
        String value = producer.find(resource, exact);
        if (value == null) value = supplement.find(resource, exact);
        String base = locale.getLanguage();
        if (value == null && !base.isEmpty() && !base.equals(exact)) {
            value = producer.find(resource, base);
            if (value == null) value = supplement.find(resource, base);
        }
        return value == null ? original : value;
    }
}
