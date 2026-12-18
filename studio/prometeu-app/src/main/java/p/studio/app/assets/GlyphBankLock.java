package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.Map;

final class GlyphBankLock {
    static final String FILE = "bank-lock.studio.json";

    static boolean read(ObjectMapper json, Path bank) throws Exception {
        var path = bank.resolve(FILE);
        if (Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Linked bank lock is not supported");
        if (!Files.exists(path)) return false;
        var data = json.readTree(path.toFile());
        if (data.path("version").asInt() != 1 || !data.path("locked").isBoolean())
            throw new IllegalStateException("Invalid bank lock");
        return data.path("locked").asBoolean();
    }

    static void requireUnlocked(ObjectMapper json, Path bank) throws Exception {
        if (read(json, bank)) throw new IllegalStateException("Bank is locked");
    }

    static void write(ObjectMapper json, Path project, Path bank, boolean locked) throws Exception {
        var target =
                AssetWorkspaceFiles.path(
                        project, project.relativize(bank).resolve(FILE).toString());
        AssetWorkspaceFiles.write(json, target, Map.of("version", 1, "locked", locked));
    }
}
