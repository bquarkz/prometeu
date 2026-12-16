package p.studio.core.assets;

import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetFamily;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PackerAssetCreationCatalogTest {
    private final PackerAssetCreationCatalog catalog = new PackerAssetCreationCatalog();

    @Test
    void exposesProviderCreationChoicesWithoutLeakingProviderTypes() {
        assertTrue(catalog.supportedFamilies().contains(AssetFamily.GLYPH_BANK));
        assertFalse(catalog.supportedFamilies().contains(AssetFamily.UNKNOWN));
        assertTrue(catalog.supportedFormats(AssetFamily.GLYPH_BANK).contains("GLYPH_INDEXED_V1"));
    }

    @Test
    void validatesFormatAndCodecCombinations() {
        final String format = catalog.supportedFormats(AssetFamily.GLYPH_BANK).getFirst();
        final String codec = catalog.availableCodecs(format).getFirst();

        assertTrue(catalog.supports(format, codec));
        assertFalse(catalog.supports(format, "NOT_A_CODEC"));
        assertFalse(catalog.supports("NOT_A_FORMAT", codec));
    }
}
