package p.studio.compiler.models;

import java.util.Objects;
import java.util.function.Function;

/** An ordered catalogue entry contributed by a language frontend. */
public record FrontendSourceTemplate(
        String id,
        String label,
        String suggestedBasename,
        String extension,
        boolean fixedBasename,
        Function<String, String> starter) {
    public FrontendSourceTemplate {
        Objects.requireNonNull(starter);
        if (id == null
                || !id.matches("[a-z][a-z0-9-]*")
                || label == null
                || label.isBlank()
                || !validPart(suggestedBasename)
                || !validPart(extension)
                || extension.indexOf('.') >= 0) {
            throw new IllegalArgumentException("Invalid source template metadata");
        }
    }

    private static boolean validPart(String value) {
        return value != null
                && !value.isBlank()
                && value.equals(value.strip())
                && !value.endsWith(".")
                && value.chars()
                        .noneMatch(character ->
                                Character.isISOControl(character)
                                        || "/\\:*?\"<>|".indexOf(character) >= 0);
    }

    /** Renders the template for the selected filename stem, without its extension. */
    public String render(String basename) {
        if (!validPart(basename)) throw new IllegalArgumentException("Invalid filename stem");
        if (fixedBasename && !suggestedBasename.equals(basename)) {
            throw new IllegalArgumentException("This template requires its registered filename");
        }
        return Objects.requireNonNull(starter.apply(basename));
    }
}
