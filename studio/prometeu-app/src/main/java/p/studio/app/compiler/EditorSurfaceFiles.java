package p.studio.app.compiler;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import p.studio.compiler.workspaces.AssetSurfaceContextLoader;
import p.studio.language.api.DiagnosticProjectInputs;

final class EditorSurfaceFiles {
    private static final Path INDEX = Path.of("assets/.prometeu/index.json");
    private static final ObjectMapper JSON = new ObjectMapper();

    private EditorSurfaceFiles() {}

    static Set<Path> select(DiagnosticProjectInputs input) throws IOException {
        var selected = new LinkedHashSet<Path>();
        for (var file : input.files()) {
            if (nonAsset(file)) selected.add(file);
        }
        for (var link : input.symbolicLinks()) {
            if (nonAsset(link) || INDEX.startsWith(link))
                throw new IOException("Unobserved surface path: " + link);
        }
        if (!input.files().contains(INDEX)) return selected;
        selected.add(INDEX);
        var registry = JSON.readTree(input.read(INDEX));
        for (var asset : registry.path("assets")) {
            if (asset.isNull()) continue;
            if (asset.path("included_in_build").isBoolean()
                    && !asset.path("included_in_build").asBoolean()) continue;
            var rawRoot = asset.path("root").textValue();
            var name = AssetSurfaceContextLoader.normalizeAssetRoot(rawRoot);
            if (name.isBlank()) throw new IOException("Invalid asset root");
            var bank = Path.of("assets").resolve(name);
            var manifest = bank.resolve("asset.json");
            requireSafe(input, manifest);
            selected.add(manifest);
            var document = JSON.readTree(input.read(manifest));
            if (document.path("type").asText().equals("sound_bank")) {
                var artifacts = document.path("artifacts");
                if (artifacts.isArray() && !artifacts.isEmpty()) {
                    var nameNode = artifacts.get(0).path("file");
                    if (!nameNode.isTextual()) throw new IOException("Invalid sound artifact");
                    var namePath = Path.of(nameNode.asText());
                    var artifact = bank.resolve(namePath).normalize();
                    if (namePath.isAbsolute() || !artifact.startsWith(bank))
                        throw new IOException("Invalid sound artifact path");
                    requireSafe(input, artifact);
                    selected.add(artifact);
                }
            }
            var request = bank.resolve("scene-bank.pack-request.json");
            if (input.files().contains(request)) selected.add(request);
            for (var link : input.symbolicLinks())
                if (request.startsWith(link)) throw new IOException("Unobserved scene bank");
        }
        return selected;
    }

    private static void requireSafe(DiagnosticProjectInputs input, Path file) throws IOException {
        if (!input.files().contains(file)) throw new IOException("Missing surface file: " + file);
        for (var link : input.symbolicLinks())
            if (file.startsWith(link)) throw new IOException("Unobserved surface path: " + link);
    }

    private static boolean nonAsset(Path path) {
        return path.startsWith("scenes")
                || path.startsWith("prefabs")
                || path.startsWith("behaviours")
                || path.startsWith("i18n")
                || path.equals(Path.of("prometeu.json"));
    }
}
