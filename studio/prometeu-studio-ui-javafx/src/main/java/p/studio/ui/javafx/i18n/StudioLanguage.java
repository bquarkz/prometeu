package p.studio.ui.javafx.i18n;

import java.util.Locale;

public enum StudioLanguage {
    PORTUGUESE("pt-BR", "Português (Brasil)"),
    ENGLISH("en", "English");
    private final String tag;
    private final String label;

    StudioLanguage(String tag, String label) {
        this.tag = tag;
        this.label = label;
    }

    public Locale locale() {
        return Locale.forLanguageTag(tag);
    }

    public String label() {
        return label;
    }

    public static StudioLanguage system(Locale locale) {
        return "pt".equals(locale.getLanguage())
                        && (locale.getCountry().isEmpty() || "BR".equals(locale.getCountry()))
                ? PORTUGUESE
                : ENGLISH;
    }
}
