package p.studio.compiler.utilities;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.StringUtils;
import p.studio.AppMode;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.dtos.PrometeuManifestDTO;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.PrometeuManifest;
import p.studio.compiler.models.TestTargets;
import p.studio.compiler.workspaces.phases.DependencyResolver;
import p.studio.identity.TitleIdentity;
import p.studio.utilities.structures.ReadOnlyCollection;
import p.studio.utilities.structures.ReadOnlyList;

@UtilityClass
public final class PrometeuManifestUtils {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectReader SOURCE_MANIFEST_READER =
            MAPPER.readerFor(SourceManifestDTO.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static PrometeuManifestDTO read(Path manifestPath) {
        try {
            return MAPPER.readValue(manifestPath.toFile(), PrometeuManifestDTO.class);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read manifest " + manifestPath, e);
        }
    }

    public static Optional<PrometeuManifest> buildManifest(
            final Path mainProjectRootPathCanon,
            final Path manifestPathCanon,
            final BuildingIssueSink issues) {
        final var issuesLocal = BuildingIssueSink.empty();
        final PrometeuManifestDTO dto;
        final String manifestSha256;
        try {
            var bytes = Files.readAllBytes(manifestPathCanon);
            dto = MAPPER.readValue(bytes, PrometeuManifestDTO.class);
            manifestSha256 = sha256(bytes);
        } catch (IOException failure) {
            throw new IllegalStateException(
                    "failed to read manifest " + manifestPathCanon, failure);
        }
        validateProjectFields(
                dto.name(), dto.version(), dto.target(), manifestPathCanon, issuesLocal);
        final var stdlibMaybe = parseStdlib(dto.stdlib(), manifestPathCanon, issuesLocal);
        final var target = parseTarget(dto.target(), manifestPathCanon, issuesLocal);
        final var language = FrontendRegistryService.languageIdOrDefault(dto.language());
        final var dependencies =
                DependencyResolver.resolveDependencies(
                        mainProjectRootPathCanon, dto.dependencies(), issuesLocal);
        TitleIdentity identity = null;
        try {
            if (dto.manifestVersion() == null
                    || !dto.manifestVersion().isIntegralNumber()
                    || !dto.manifestVersion().canConvertToInt()
                    || dto.manifestVersion().intValue() != 2)
                throw new IllegalArgumentException(
                        "Unsupported project manifest_version: expected 2");
            identity =
                    new TitleIdentity(
                            dto.appId() == null ? null : dto.appId().textValue(),
                            dto.identitySha256() == null ? null : dto.identitySha256().textValue());
        } catch (IllegalArgumentException invalid) {
            issuesLocal.report(b ->
                    b.error(true)
                            .code("TITLE_IDENTITY_INVALID")
                            .message("[DEPS]: " + invalid.getMessage()));
        }
        final var slots = optionalInteger(dto.memcardSlots(), "memcard_slots", 1, 64, issuesLocal);
        final var testTargets = parseTestTargets(dto.testTargets(), manifestPathCanon, issuesLocal);
        if (ReadOnlyCollection.isNotEmpty(issuesLocal)) {
            issues.merge(issuesLocal);
            return Optional.empty();
        }
        return Optional.of(
                new PrometeuManifest(
                        dto.name(),
                        dto.version(),
                        language,
                        stdlibMaybe.getAsInt(),
                        target,
                        ReadOnlyList.wrap(dependencies),
                        identity.appId(),
                        identity.sha256(),
                        slots == null ? null : slots.intValue(),
                        testTargets,
                        manifestSha256));
    }

    public static Optional<Path> canonicalizeManifestPath(
            final Path rootPathCanon, final BuildingIssueSink issues) {
        final var manifestPath = rootPathCanon.resolve("prometeu.json");
        final Path manifestPathCanon;
        // Resolves manifest path; reports errors on failure
        try {
            manifestPathCanon = manifestPath.toRealPath();
        } catch (IOException e) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: manifest canonPath does not exist: " + manifestPath)
                            .exception(e));
            return Optional.empty();
        }
        if (!Files.isRegularFile(manifestPathCanon)) {
            issues.report(builder ->
                    builder.error(true)
                            .message(
                                    "[DEPS]: manifest not found: expected a file "
                                            + manifestPathCanon));
            return Optional.empty();
        }
        return Optional.of(manifestPathCanon);
    }

    /** Local project fields used by source admission. */
    public record SourceManifest(
            String name,
            String version,
            String language,
            AppMode target,
            TestTargets testTargets,
            String manifestSha256) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SourceManifestDTO(
            String name, String version, String language, String target, JsonNode testTargets) {}

    public static Optional<SourceManifest> readSourceManifest(
            Path manifestPath, BuildingIssueSink issues) {
        final SourceManifestDTO dto;
        final byte[] bytes;
        try {
            bytes = Files.readAllBytes(manifestPath);
            dto = SOURCE_MANIFEST_READER.readValue(bytes);
            if (dto == null) {
                issues.report(builder ->
                        builder.error(true)
                                .message("[DEPS]: expected a manifest object: " + manifestPath));
                return Optional.empty();
            }
        } catch (IOException failure) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: failed to read manifest " + manifestPath)
                            .exception(failure));
            return Optional.empty();
        }

        final var local = BuildingIssueSink.empty();
        validateProjectFields(dto.name(), dto.version(), dto.target(), manifestPath, local);
        final var target = parseTarget(dto.target(), manifestPath, local);
        final var testTargets = parseTestTargets(dto.testTargets(), manifestPath, local);
        issues.merge(local);
        if (local.hasErrors()) {
            return Optional.empty();
        }
        return Optional.of(
                new SourceManifest(
                        dto.name(),
                        dto.version(),
                        FrontendRegistryService.languageIdOrDefault(dto.language()),
                        target,
                        testTargets,
                        sha256(bytes)));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void validateProjectFields(
            String name,
            String version,
            String target,
            Path manifestPath,
            BuildingIssueSink issues) {
        if (StringUtils.isBlank(name)) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: manifest missing 'name': " + manifestPath));
        }
        if (StringUtils.isBlank(version)) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: manifest missing 'version': " + manifestPath));
        }
        if (StringUtils.isBlank(target)) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: manifest missing 'target': " + manifestPath));
        }
    }

    private static AppMode parseTarget(String value, Path manifestPath, BuildingIssueSink issues) {
        final var target = EnumUtils.getEnum(AppMode.class, value);
        if (target == null) {
            issues.report(builder ->
                    builder.error(true)
                            .message(
                                    "[DEPS]: invalid 'target' \"" + value + "\": " + manifestPath));
        }
        return target;
    }

    private static TestTargets parseTestTargets(
            JsonNode value, Path manifestPath, BuildingIssueSink issues) {
        if (value != null) {
            try {
                validateTargetTypes(value);
                return MAPPER.treeToValue(value, TestTargets.class);
            } catch (IOException | IllegalArgumentException failure) {
                issues.report(builder ->
                        builder.error(true)
                                .code("TEST_TARGETS_INVALID")
                                .message(
                                        "[DEPS]: invalid testTargets in "
                                                + manifestPath
                                                + ": "
                                                + failure.getMessage()));
            }
        }
        return TestTargets.empty();
    }

    private static void validateTargetTypes(JsonNode value) {
        if (!value.isObject()
                || !value.path("schemaVersion").isIntegralNumber()
                || !value.path("schemaVersion").canConvertToInt()
                || !value.path("targets").isArray())
            throw new IllegalArgumentException(
                    "testTargets requires integer schemaVersion and targets array");
        for (var target : value.path("targets")) {
            if (!target.isObject()
                    || !target.path("id").isTextual()
                    || !target.path("entrypoint").isTextual()
                    || !target.path("logTag").isIntegralNumber()
                    || !target.path("logTag").canConvertToInt())
                throw new IllegalArgumentException(
                        "Target requires id, entrypoint and integer logTag");
            for (var field : List.of("sourceRoots", "supportRoots", "exclusions", "cases")) {
                if (!target.path(field).isArray())
                    throw new IllegalArgumentException("Target requires " + field + " array");
                for (var item : target.path(field))
                    if (!item.isTextual())
                        throw new IllegalArgumentException("Target " + field + " requires strings");
            }
        }
    }

    private static Long optionalInteger(
            JsonNode value, String name, long min, long max, BuildingIssueSink issues) {
        if (value == null) return null;
        if (!value.isIntegralNumber()
                || !value.canConvertToLong()
                || value.longValue() < min
                || value.longValue() > max) {
            issues.report(b ->
                    b.error(true)
                            .message(
                                    "[DEPS]: '"
                                            + name
                                            + "' must be an integer in "
                                            + min
                                            + ".."
                                            + max));
            return null;
        }
        return value.longValue();
    }

    public static Integer memcardSlots(Path manifestPath, BuildingIssueSink issues) {
        Long slots =
                optionalInteger(read(manifestPath).memcardSlots(), "memcard_slots", 1, 64, issues);
        return slots == null ? null : slots.intValue();
    }

    private static OptionalInt parseStdlib(
            final String stdlibStr, final Path manifestPathCanon, final BuildingIssueSink issues) {
        if (StringUtils.isBlank(stdlibStr)) {
            issues.report(builder ->
                    builder.error(true)
                            .message("[DEPS]: manifest missing 'stdlib': " + manifestPathCanon));
            return OptionalInt.empty();
        }
        final int stdlib;
        try {
            stdlib = Integer.parseInt(stdlibStr);
        } catch (NumberFormatException e) {
            issues.report(builder ->
                    builder.error(true)
                            .message(
                                    "[DEPS]: invalid 'stdlib' major version \""
                                            + stdlibStr
                                            + "\": "
                                            + manifestPathCanon));
            return OptionalInt.empty();
        }
        if (stdlib <= 0 || !stdlibStr.equals(Integer.toString(stdlib))) {
            issues.report(builder ->
                    builder.error(true)
                            .message(
                                    "[DEPS]: invalid 'stdlib' major version \""
                                            + stdlibStr
                                            + "\": "
                                            + manifestPathCanon));
            return OptionalInt.empty();
        }
        return OptionalInt.of(stdlib);
    }
}
