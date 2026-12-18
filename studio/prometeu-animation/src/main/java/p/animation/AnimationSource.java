package p.animation;

import java.nio.file.Path;
import java.util.Objects;

/** Validated language-neutral build input, owned by one project and registered bank. */
public record AnimationSource(
        String projectName,
        Path projectRoot,
        Path definitionPath,
        String documentRevision,
        AnimationDocument document,
        GlyphBankLayout bank) {
    public AnimationSource {
        Objects.requireNonNull(projectName);
        Objects.requireNonNull(projectRoot);
        Objects.requireNonNull(definitionPath);
        Objects.requireNonNull(documentRevision);
        Objects.requireNonNull(document);
        Objects.requireNonNull(bank);
    }
}
