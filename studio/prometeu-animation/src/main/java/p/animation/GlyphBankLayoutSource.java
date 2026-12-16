package p.animation;
import java.nio.file.Path;
import java.util.UUID;
/** App-composed port; compiler callers inject a public Packer API adapter. */
@FunctionalInterface
public interface GlyphBankLayoutSource {
    GlyphBankLayout resolve(Path projectRoot, UUID assetUuid);
    default <T> T withLayout(Path projectRoot, UUID assetUuid, java.util.function.Function<GlyphBankLayout,T> work) {
        throw new UnsupportedOperationException("Project-exclusive animation access is not configured");
    }
}
