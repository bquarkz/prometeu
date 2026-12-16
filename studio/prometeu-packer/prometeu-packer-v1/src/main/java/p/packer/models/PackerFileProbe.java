package p.packer.models;

import java.nio.file.Path;

public record PackerFileProbe(
        Path path,
        String mimeType,
        long size,
        long lastModified,
        byte[] content) {
}
