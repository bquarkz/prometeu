package p.packer.dtos;

import java.nio.file.Path;
import java.util.*;

/** Immutable effective composition and pixels from the same packing helpers. */
public record PackerGlyphBankLayoutDTO(
        UUID assetUuid, String revision, Path assetRoot, List<Glyph> glyphs, byte[] rgbaPalettes) {
    public PackerGlyphBankLayoutDTO {
        glyphs = List.copyOf(glyphs);
        rgbaPalettes = rgbaPalettes.clone();
    }

    @Override
    public byte[] rgbaPalettes() {
        return rgbaPalettes.clone();
    }

    public record Glyph(
            String artifactId,
            int glyphId,
            int authoredIndex,
            String fingerprint,
            Path imagePath,
            int width,
            int height,
            byte[] indices) {
        public Glyph {
            indices = indices.clone();
        }

        @Override
        public byte[] indices() {
            return indices.clone();
        }
    }
}
