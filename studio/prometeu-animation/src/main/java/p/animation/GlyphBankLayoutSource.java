package p.animation;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;

/** App-composed port; compiler callers inject a public Packer API adapter. */
@FunctionalInterface
public interface GlyphBankLayoutSource {
    GlyphBankLayout resolve(Path projectRoot, UUID assetUuid);

    default <T> T withLayout(Path projectRoot, UUID assetUuid, Function<GlyphBankLayout, T> work) {
        throw new UnsupportedOperationException(
                "Project-exclusive animation access is not configured");
    }
}
