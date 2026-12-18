package p.studio.api.project;

import java.nio.file.Path;
import java.util.Objects;
import p.studio.identity.TitleIdentity;

public record ProjectReference(
        String name,
        String version,
        String languageId,
        int stdlibVersion,
        ProjectTarget target,
        Path rootPath,
        String appId,
        String identitySha256,
        Integer memcardSlots) {
    public ProjectReference(
            String name,
            String version,
            String languageId,
            int stdlibVersion,
            ProjectTarget target,
            Path rootPath) {
        this(name, version, languageId, stdlibVersion, target, rootPath, null, null, null);
    }

    public ProjectReference {
        name = requireText(name, "name");
        version = requireText(version, "version");
        languageId = requireText(languageId, "languageId");
        if (stdlibVersion <= 0) {
            throw new IllegalArgumentException("stdlibVersion must be positive");
        }
        Objects.requireNonNull(target, "target");
        rootPath = Objects.requireNonNull(rootPath, "rootPath").toAbsolutePath().normalize();
        if (appId != null || identitySha256 != null) new TitleIdentity(appId, identitySha256);
        if (memcardSlots != null && (memcardSlots < 1 || memcardSlots > 64))
            throw new IllegalArgumentException("memcard_slots must be in 1..64");
    }

    @Override
    public String toString() {
        return name;
    }

    private static String requireText(String value, String label) {
        final String normalized = Objects.requireNonNull(value, label).trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return normalized;
    }
}
