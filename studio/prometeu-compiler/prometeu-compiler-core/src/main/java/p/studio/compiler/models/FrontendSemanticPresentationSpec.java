package p.studio.compiler.models;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record FrontendSemanticPresentationSpec(
        List<FrontendVisualThemeSpec> themes,
        String defaultThemeId,
        List<FrontendHostProjectionSpec> hostProjections) {

    public FrontendSemanticPresentationSpec {
        themes = List.copyOf(Objects.requireNonNull(themes, "themes"));
        defaultThemeId = Objects.requireNonNull(defaultThemeId, "defaultThemeId").trim();
        hostProjections = List.copyOf(Objects.requireNonNull(hostProjections, "hostProjections"));
        if (themes.isEmpty()) {
            if (!defaultThemeId.isEmpty()) {
                throw new IllegalArgumentException(
                        "defaultThemeId must be blank when no themes are declared");
            }
            if (!hostProjections.isEmpty()) {
                throw new IllegalArgumentException(
                        "hostProjections must be empty when no themes are declared");
            }
        } else {
            defaultThemeId = requireText(defaultThemeId, "defaultThemeId");
            final String resolvedDefaultThemeId = defaultThemeId;
            if (themes.stream()
                    .map(FrontendVisualThemeSpec::themeId)
                    .noneMatch(resolvedDefaultThemeId::equals)) {
                throw new IllegalArgumentException(
                        "defaultThemeId must reference one of the declared themes");
            }

            final List<String> derivedSemanticKeys =
                    themes.stream()
                            .filter(theme -> theme.themeId().equals(resolvedDefaultThemeId))
                            .findFirst()
                            .orElseThrow(() ->
                                    new IllegalStateException(
                                            "defaultThemeId must resolve to a declared theme"))
                            .tokenStyles()
                            .stream()
                            .map(FrontendTokenStyleSpec::semanticKey)
                            .toList();

            for (final FrontendVisualThemeSpec theme : themes) {
                final List<String> themeSemanticKeys =
                        theme.tokenStyles().stream()
                                .map(FrontendTokenStyleSpec::semanticKey)
                                .toList();
                if (!themeSemanticKeys.equals(derivedSemanticKeys)) {
                    throw new IllegalArgumentException(
                            "theme '"
                                    + theme.themeId()
                                    + "' must publish the same semantic keys as the default theme");
                }
            }

            final var hostIds = new LinkedHashSet<String>();
            for (final FrontendHostProjectionSpec hostProjection : hostProjections) {
                if (!hostIds.add(hostProjection.hostId())) {
                    throw new IllegalArgumentException(
                            "duplicate host projection for hostId: " + hostProjection.hostId());
                }
                final List<String> projectedSemanticKeys =
                        hostProjection.tokenProjections().stream()
                                .map(FrontendHostProjectionEntrySpec::semanticKey)
                                .toList();
                if (!projectedSemanticKeys.equals(derivedSemanticKeys)) {
                    throw new IllegalArgumentException(
                            "host projection for hostId '"
                                    + hostProjection.hostId()
                                    + "' must publish the same semantic keys as the default theme");
                }
                for (final FrontendHostProjectionEntrySpec tokenProjection :
                        hostProjection.tokenProjections()) {
                    if (!derivedSemanticKeys.contains(tokenProjection.semanticKey())) {
                        throw new IllegalArgumentException(
                                "host projection for hostId '"
                                        + hostProjection.hostId()
                                        + "' references unknown semantic key: "
                                        + tokenProjection.semanticKey());
                    }
                }
            }
        }
    }

    public static FrontendSemanticPresentationSpec empty() {
        return new FrontendSemanticPresentationSpec(List.of(), "", List.of());
    }

    public FrontendVisualThemeSpec defaultTheme() {
        if (themes.isEmpty()) {
            throw new IllegalStateException("empty semantic presentation has no default theme");
        }
        return themes.stream()
                .filter(theme -> theme.themeId().equals(defaultThemeId))
                .findFirst()
                .orElseThrow(() ->
                        new IllegalStateException(
                                "defaultThemeId must resolve to a declared theme"));
    }

    public boolean isEmpty() {
        return themes.isEmpty() && defaultThemeId.isEmpty() && hostProjections.isEmpty();
    }

    public List<String> semanticKeys() {
        if (themes.isEmpty()) {
            return List.of();
        }
        return defaultTheme().tokenStyles().stream()
                .map(FrontendTokenStyleSpec::semanticKey)
                .toList();
    }

    public Optional<FrontendHostProjectionSpec> hostProjection(final String hostId) {
        return hostProjections.stream()
                .filter(hostProjection ->
                        hostProjection.hostId().equals(requireText(hostId, "hostId")))
                .findFirst();
    }

    public FrontendHostProjectionSpec requireHostProjection(final String hostId) {
        return hostProjection(hostId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "missing host projection for hostId: " + hostId));
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
