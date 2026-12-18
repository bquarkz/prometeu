package p.studio.core.assets;

import java.util.Map;
import java.util.Objects;
import p.studio.api.assets.AssetCapacityLevel;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.AssetCapacityState;
import p.studio.api.assets.AssetFamily;

public final class DefaultAssetCapacityPolicy implements AssetCapacityPolicy {
    private static final long SOUND_BANK_MAX_BYTES =
            p.studio.api.assets.SoundBanks.MAX_DECODED_BYTES;

    @Override
    public AssetCapacityState evaluate(
            AssetFamily family,
            int artifactCount,
            Map<String, String> metadata,
            Map<String, Object> pipeline,
            long usedBytes) {
        final AssetFamily safeFamily = Objects.requireNonNullElse(family, AssetFamily.UNKNOWN);
        final Map<String, String> safeMetadata =
                Map.copyOf(Objects.requireNonNull(metadata, "metadata"));
        final Map<String, Object> safePipeline =
                Map.copyOf(Objects.requireNonNull(pipeline, "pipeline"));
        return switch (safeFamily) {
            case GLYPH_BANK -> evaluateGlyphBank(artifactCount, safeMetadata);
            case SCENE_BANK ->
                    new AssetCapacityState(
                            0,
                            AssetCapacityLevel.SAFE,
                            false,
                            artifactCount + " support files",
                            "");
            case SOUND_BANK ->
                    evaluateSoundBank(resolveSoundBankUsedBytes(safePipeline, usedBytes));
            case ROM, UNKNOWN ->
                    new AssetCapacityState(
                            0, AssetCapacityLevel.SAFE, false, artifactCount + " selected", "");
        };
    }

    @Override
    public int maxArtifactsForGlyphBank(Map<String, String> metadata) {
        Objects.requireNonNull(metadata, "metadata");
        return 4096; // Maximum number of non-empty, 8-by-8 glyphs within the pixel budget.
    }

    private AssetCapacityState evaluateGlyphBank(int count, Map<String, String> metadata) {
        String pixels = metadata.get("used_pixels");
        long used;
        try {
            if (pixels == null) throw new NumberFormatException();
            used = Long.parseLong(pixels);
            if (used < 0) throw new NumberFormatException();
        } catch (NumberFormatException unavailable) {
            return new AssetCapacityState(
                    -1,
                    AssetCapacityLevel.SAFE,
                    false,
                    "Pixel capacity unavailable",
                    "Pixel budget is checked on publication.");
        }
        double progress = (double) used / 262144;
        boolean blocked = used >= 262144;
        return new AssetCapacityState(
                progress,
                levelFor(progress),
                blocked,
                used + " / 262144 pixels",
                blocked ? "Glyph bank pixel capacity reached." : "");
    }

    private AssetCapacityState evaluateSoundBank(long usedBytes) {
        final long used = Math.max(0, usedBytes);
        final double progress = (double) used / SOUND_BANK_MAX_BYTES;
        final boolean blocked = used >= SOUND_BANK_MAX_BYTES;
        return new AssetCapacityState(
                progress,
                levelFor(progress),
                blocked,
                used + " / " + SOUND_BANK_MAX_BYTES + " bytes",
                blocked ? "Sound bank byte capacity reached." : "");
    }

    private long resolveSoundBankUsedBytes(Map<String, Object> pipeline, long fallback) {
        final Object samplesNode = pipeline.get("samples");
        if (!(samplesNode instanceof Map<?, ?> samples)) {
            return Math.max(0, fallback);
        }
        long maximum = 0;
        for (Object value : samples.values()) {
            if (value instanceof Map<?, ?> sample) {
                maximum =
                        Math.max(
                                maximum,
                                Math.max(0, longValue(sample.get("offset")))
                                        + Math.max(
                                                0,
                                                Math.max(
                                                        longValue(sample.get("len")),
                                                        longValue(sample.get("length")))));
            }
        }
        return Math.max(maximum, Math.max(0, fallback));
    }

    private long longValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private AssetCapacityLevel levelFor(double progress) {
        if (progress >= 0.95) return AssetCapacityLevel.EXHAUSTED;
        if (progress >= 0.65) return AssetCapacityLevel.WARNING;
        return AssetCapacityLevel.SAFE;
    }
}
