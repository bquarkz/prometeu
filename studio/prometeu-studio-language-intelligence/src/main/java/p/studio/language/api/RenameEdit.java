package p.studio.language.api;

import java.nio.file.Path;
import java.util.Objects;

public record RenameEdit(
        Path sourceKey, int startUtf16, int endUtf16, String expectedText, String replacementText) {
    public RenameEdit {
        sourceKey = Objects.requireNonNull(sourceKey).toAbsolutePath().normalize();
        Objects.requireNonNull(expectedText);
        Objects.requireNonNull(replacementText);
        if (startUtf16 < 0
                || endUtf16 < startUtf16
                || endUtf16 - startUtf16 != expectedText.length())
            throw new IllegalArgumentException("invalid edit range");
    }
}
