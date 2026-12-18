package p.studio.core.shipper;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import p.packer.messages.PackCapacityContract;
import p.studio.api.assets.AssetBudgets;

/** Capacity provenance records the actual packed bytes; managed launch verifies it again. */
final class AssetBuildQualification {
    static PackCapacityContract contract(AssetBudgets.Snapshot snapshot) {
        return null; // Runtime packer enforces its own product contract.
    }

    static Path write(ObjectMapper json, Path output, AssetBudgets.Snapshot snapshot)
            throws IOException {
        return write(json, output, snapshot, Optional.empty());
    }

    static Path write(
            ObjectMapper json,
            Path output,
            AssetBudgets.Snapshot snapshot,
            Optional<CompilerBuildGateway.NativeSceneTarget> nativeScene)
            throws IOException {
        var files = new TreeMap<String, String>();
        for (String name :
                List.of(
                        "manifest.json",
                        "program.pbx",
                        "assets.pa",
                        "asset_table.json",
                        "preload.json",
                        "asset_table_metadata.json")) {
            Path file = output.resolve(name);
            if (Files.isRegularFile(file)) files.put(name, digest(Files.readAllBytes(file)));
        }
        var record = new LinkedHashMap<String, Object>();
        record.put("contractVersion", 1);
        record.put("snapshot", snapshot);
        nativeScene.ifPresent(target -> record.put("nativeSceneTarget", target));
        record.put(
                "qualification",
                snapshot == null ? "unknown" : snapshot.qualification().state().name());
        record.put("files", files);
        Path file = output.resolve("asset-capacity.json");
        json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), record);
        return file;
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
