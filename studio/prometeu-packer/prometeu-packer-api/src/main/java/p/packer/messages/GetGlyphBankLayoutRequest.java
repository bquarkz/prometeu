package p.packer.messages;
import java.util.UUID;
import java.util.Objects;
public record GetGlyphBankLayoutRequest(PackerProjectContext project, UUID assetUuid) {
    public GetGlyphBankLayoutRequest { Objects.requireNonNull(project); Objects.requireNonNull(assetUuid); }
}
