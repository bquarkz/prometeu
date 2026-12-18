package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.identity.TitleIdentity;

/** Versioned cartridge identity is independent of local host/media configuration. */
public record ProjectCartridgeConfiguration(
        String appId, String identitySha256, Integer memcardSlots) {
    public static ProjectCartridgeConfiguration read(JsonNode manifest) {
        if (manifest == null || !manifest.isObject())
            throw new IllegalArgumentException("Project manifest must be an object");
        JsonNode version = manifest.path("manifest_version");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 2)
            throw new IllegalArgumentException(
                    "Unsupported project manifest_version: expected 2; legacy projects are preserved without conversion");
        var identity =
                new TitleIdentity(
                        manifest.path("app_id").textValue(),
                        manifest.path("identity_sha256").textValue());
        Long slots = integer(manifest, "memcard_slots", 1, 64);
        return new ProjectCartridgeConfiguration(
                identity.appId(), identity.sha256(), slots == null ? null : slots.intValue());
    }

    private static Long integer(JsonNode manifest, String name, long min, long max) {
        if (!manifest.has(name)) return null;
        JsonNode value = manifest.get(name);
        if (!value.isIntegralNumber()
                || !value.canConvertToLong()
                || value.longValue() < min
                || value.longValue() > max)
            throw new IllegalArgumentException(name + " must be an integer in " + min + ".." + max);
        return value.longValue();
    }

    /** Validate stored identity without adopting or rewriting a project. */
    public static ProjectCartridgeConfiguration load(ProjectReference project, ObjectMapper mapper)
            throws IOException {
        return read(mapper.readTree(project.rootPath().resolve("prometeu.json").toFile()));
    }

    public static Path developmentImage(ProjectReference project) {
        return ProjectStudioPaths.studioRoot(project).resolve("memcard.pmc");
    }

    public static Path selectedImage(ProjectReference project, ProjectLocalStudioSetup setup) {
        return setup.memcardPath() == null
                ? developmentImage(project)
                : project.rootPath().resolve(setup.memcardPath()).toAbsolutePath().normalize();
    }
}
