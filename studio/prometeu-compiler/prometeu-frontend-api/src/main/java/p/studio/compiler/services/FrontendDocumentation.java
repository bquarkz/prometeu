package p.studio.compiler.services;

import java.util.Objects;

public record FrontendDocumentation(
        FrontendDocumentationFormat format,
        String text) {

    public FrontendDocumentation {
        format = Objects.requireNonNull(format, "format");
        text = text == null ? "" : text;
    }

    public boolean isBlank() {
        return text.isBlank();
    }

    public static FrontendDocumentation markdown(final String text) {
        return new FrontendDocumentation(FrontendDocumentationFormat.MARKDOWN, text);
    }
}
