package p.animation;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Effective Packer composition. Paths locate current images; identity never derives from them. */
public record GlyphBankLayout(
        UUID assetUuid, String revision, Path assetRoot, List<Glyph> glyphs, byte[] rgbaPalettes) {
    public GlyphBankLayout {
        Objects.requireNonNull(assetUuid);
        Objects.requireNonNull(revision);
        glyphs = List.copyOf(glyphs);
        rgbaPalettes = rgbaPalettes.clone();
    }

    public GlyphBankLayout(UUID uuid, String revision, Path root, List<Glyph> glyphs) {
        this(uuid, revision, root, glyphs, new byte[0]);
    }

    @Override
    public byte[] rgbaPalettes() {
        return rgbaPalettes.clone();
    }

    /** Translate validated authoring bindings for a preview or a language frontend. */
    public AnimationDocument published(AnimationDocument document) {
        var indices = new HashMap<String, Integer>();
        for (var glyph : glyphs) indices.put(glyph.artifactId(), glyph.glyphId());
        var bindings =
                document.bindings().stream()
                        .map(binding -> {
                            Integer index = indices.get(binding.artifactId());
                            if (index == null)
                                throw new IllegalArgumentException(
                                        "Unpublished animation glyph " + binding.artifactId());
                            return new AnimationDocument.Binding(
                                    binding.artifactId(), index, binding.fingerprint());
                        })
                        .toList();
        return new AnimationDocument(
                document.schemaVersion(), document.bankAssetUuid(), bindings, document.animators());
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
            Objects.requireNonNull(artifactId);
            Objects.requireNonNull(fingerprint);
            indices = indices.clone();
        }

        public Glyph(
                String id,
                int glyph,
                String hash,
                Path path,
                int width,
                int height,
                byte[] indices) {
            this(id, glyph, glyph, hash, path, width, height, indices);
        }

        public Glyph(String id, int glyph, String hash, Path path) {
            this(id, glyph, hash, path, 0, 0, new byte[0]);
        }

        @Override
        public byte[] indices() {
            return indices.clone();
        }
    }
}
