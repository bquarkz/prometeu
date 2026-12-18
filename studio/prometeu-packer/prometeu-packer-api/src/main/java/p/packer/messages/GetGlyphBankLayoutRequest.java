package p.packer.messages;

import java.util.Objects;
import java.util.UUID;

public record GetGlyphBankLayoutRequest(PackerProjectContext project, UUID assetUuid) {
    public GetGlyphBankLayoutRequest {
        Objects.requireNonNull(project);
        Objects.requireNonNull(assetUuid);
    }
}
