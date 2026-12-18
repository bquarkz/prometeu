package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import p.assets.AssetNamespace;

final class BankAddressAvailability {
    private static final ObjectMapper JSON = new ObjectMapper();

    private BankAddressAvailability() {}

    static void check(Path project, AssetNamespace family, String folder, Path current) {
        var assets = project.resolve("assets");
        var address = family.address(folder);
        for (String candidate : family.candidateRoots(folder)) {
            var root = assets.resolve(candidate);
            var manifest = root.resolve("asset.json");
            if (root.equals(current) || !Files.isRegularFile(manifest)) continue;
            try {
                if (!manifest.toRealPath().startsWith(assets.toRealPath()))
                    throw new IllegalArgumentException(
                            "Asset manifest escapes project: " + manifest);
                var other =
                        AssetNamespace.fromManifestType(
                                JSON.readTree(manifest.toFile()).path("type").asText());
                if (other == family && other.address(candidate).equals(address))
                    throw new IllegalArgumentException("Bank address already exists: " + address);
            } catch (IOException failure) {
                throw new UncheckedIOException("Reading asset manifest " + manifest, failure);
            }
        }
    }
}
