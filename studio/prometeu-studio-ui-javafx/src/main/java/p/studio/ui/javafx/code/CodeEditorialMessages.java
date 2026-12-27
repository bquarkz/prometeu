package p.studio.ui.javafx.code;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import p.studio.api.session.ViewDiagnostic;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.QuickFix;

final class CodeEditorialMessages {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]*)\\}");

    private CodeEditorialMessages() {}

    private static Optional<String> lookup(
            LanguageCatalog catalog, String languageId, Locale locale, String key) {
        if (languageId == null || key == null || key.isBlank()) return Optional.empty();
        try {
            return catalog.find(languageId)
                    .flatMap(provider -> provider.editorialMessage(locale, key))
                    .filter(message -> !message.isBlank());
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(CodeEditorialMessages.class)
                    .warn(
                            "Could not localize editor message {} for language {}",
                            key,
                            languageId,
                            failure);
            return Optional.empty();
        }
    }

    static String quickFixTitle(
            LanguageCatalog catalog, String languageId, Locale locale, QuickFix fix) {
        return lookup(catalog, languageId, locale, fix.titleKey()).orElse(fix.title());
    }

    static String diagnostic(LanguageCatalog catalog, Locale locale, ViewDiagnostic issue) {
        var pattern = lookup(catalog, issue.language(), locale, issue.template());
        if (pattern.isEmpty()) return issue.message();
        var matcher = PLACEHOLDER.matcher(pattern.orElseThrow());
        var result = new StringBuilder();
        while (matcher.find()) {
            var value = issue.parameters().get(matcher.group(1));
            if (value == null) return issue.message();
            matcher.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
