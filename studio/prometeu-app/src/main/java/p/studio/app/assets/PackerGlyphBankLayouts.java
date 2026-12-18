package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;
import p.animation.*;
import p.packer.PackerWorkspaceService;
import p.packer.messages.*;

/** Only application composition knows the public Packer adapter. */
public final class PackerGlyphBankLayouts implements GlyphBankLayoutSource {
    private final PackerWorkspaceService packer;
    private final ObjectMapper mapper;

    public PackerGlyphBankLayouts(PackerWorkspaceService packer, ObjectMapper mapper) {
        this.packer = packer;
        this.mapper = mapper;
    }

    private GetGlyphBankLayoutRequest request(Path root, UUID uuid) {
        try {
            return new GetGlyphBankLayoutRequest(
                    new PackerProjectContext(
                            mapper.readTree(root.resolve("prometeu.json").toFile())
                                    .path("name")
                                    .asText(),
                            root),
                    uuid);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Cannot read project identity", e);
        }
    }

    private static GlyphBankLayout map(p.packer.dtos.PackerGlyphBankLayoutDTO bank) {
        return new GlyphBankLayout(
                bank.assetUuid(),
                bank.revision(),
                bank.assetRoot(),
                bank.glyphs().stream()
                        .map(g ->
                                new GlyphBankLayout.Glyph(
                                        g.artifactId(),
                                        g.glyphId(),
                                        g.authoredIndex(),
                                        g.fingerprint(),
                                        g.imagePath(),
                                        g.width(),
                                        g.height(),
                                        g.indices()))
                        .toList(),
                bank.rgbaPalettes());
    }

    @Override
    public GlyphBankLayout resolve(Path root, UUID uuid) {
        return map(packer.getGlyphBankLayout(request(root, uuid)));
    }

    @Override
    public <T> T withLayout(Path root, UUID uuid, Function<GlyphBankLayout, T> work) {
        return packer.withGlyphBankLayout(request(root, uuid), bank -> work.apply(map(bank)));
    }
}
