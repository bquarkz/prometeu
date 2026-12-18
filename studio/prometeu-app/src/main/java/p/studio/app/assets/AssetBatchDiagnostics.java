package p.studio.app.assets;

import java.nio.file.Path;
import java.util.*;
import p.packer.dtos.PackerDiagnosticDTO;
import p.studio.api.assets.AssetBatches;
import p.studio.api.assets.AssetFamily;

/** Projects only emitted producer facts. No text parsing or inferred missing indices. */
final class AssetBatchDiagnostics {
    static AssetBatches.Diagnostic from(PackerDiagnosticDTO source, Path staged, Path published) {
        var context = new LinkedHashMap<String, Object>(source.context());
        String root =
                context.get("assetRoot") instanceof String value
                        ? translate(value, staged, published)
                        : null;
        String path =
                source.evidencePath() == null
                        ? null
                        : translate(source.evidencePath().toString(), staged, published);
        if (root != null) context.put("assetRoot", root);
        AssetFamily family = null;
        if (context.get("family") instanceof String value)
            try {
                family = AssetFamily.valueOf(value);
            } catch (IllegalArgumentException ignored) {
            }
        return new AssetBatches.Diagnostic(
                "packer",
                Objects.requireNonNullElse(source.code(), "PACKER_DIAGNOSTIC"),
                source.severity().name(),
                source.message(),
                source.blocking(),
                root,
                path,
                family,
                indices(context.get("missingIndices")),
                indices(context.get("duplicateIndices")),
                List.of(),
                number(context.get("used")),
                number(context.get("required")),
                number(context.get("limit")),
                context);
    }

    private static List<Integer> indices(Object value) {
        return value instanceof List<?> list
                ? list.stream()
                        .filter(Number.class::isInstance)
                        .map(n -> ((Number) n).intValue())
                        .toList()
                : List.of();
    }

    private static Long number(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private static String translate(String value, Path from, Path to) {
        Path path = Path.of(value);
        return path.startsWith(from) ? to.resolve(from.relativize(path)).toString() : value;
    }
}
