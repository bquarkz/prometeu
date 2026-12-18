package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.studio.api.assets.AssetBatches.*;

/** Revision/staging over the actual project inputs, excluding derived packer caches. */
final class AssetWorkspaceFiles {
    static final String OWNERSHIP = ".studio/asset-ownership.json";
    static final List<String> REQUIRED =
            List.of("prometeu.json", "assets/.prometeu/index.json", OWNERSHIP);

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static Path path(Path root, String relative) throws Exception {
        Path normalized = root.toAbsolutePath().normalize(),
                result = normalized.resolve(relative).normalize();
        if (!result.startsWith(normalized) || result.equals(normalized))
            throw new IllegalArgumentException("Asset path escapes project");
        Path part = normalized;
        for (Path element : normalized.relativize(result)) {
            part = part.resolve(element);
            if (Files.isSymbolicLink(part))
                throw new IllegalArgumentException(
                        "Asset path contains a symbolic link: " + relative);
        }
        return result;
    }

    static PublishWorkspaceFilesRequest.Edit sourceEdit(Path root, SourcePatch patch)
            throws Exception {
        Path file = path(root, patch.path());
        if (!file.startsWith(root.resolve("src")))
            throw new IllegalArgumentException("Expected a project source file");
        byte[] raw = Files.readAllBytes(file);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        boolean bom = text.startsWith("\uFEFF");
        String normalized =
                (bom ? text.substring(1) : text).replace("\r\n", "\n").replace('\r', '\n');
        if (!normalized.equals(patch.before()))
            throw new IllegalArgumentException("Source changed: " + patch.path());
        String newline = text.contains("\r\n") ? "\r\n" : text.contains("\r") ? "\r" : "\n";
        String updated = (bom ? "\uFEFF" : "") + patch.after().replace("\n", newline);
        return new PublishWorkspaceFilesRequest.Edit(
                patch.path(), hash(raw), updated.getBytes(StandardCharsets.UTF_8));
    }

    static SortedMap<String, String> inputs(Path root) throws Exception {
        var inputs = new TreeMap<String, String>();
        Path assets = path(root, "assets");
        if (Files.exists(assets))
            try (var files = Files.walk(assets)) {
                for (Path file : files.toList()) {
                    if (Files.isSymbolicLink(file))
                        throw new IllegalArgumentException(
                                "Asset symlink is not a transactional input: " + file);
                    String relative = root.relativize(file).toString();
                    if (Files.isRegularFile(file)
                            && !relative.equals("assets/.prometeu/cache.json")
                            && !file.getFileName().toString().startsWith(".asset-publish-"))
                        inputs.put(relative, hash(Files.readAllBytes(file)));
                }
            }
        Path sourceRoot = path(root, "src");
        if (Files.exists(sourceRoot))
            try (var sources = Files.walk(sourceRoot)) {
                for (var file : sources.toList()) {
                    if (Files.isSymbolicLink(file))
                        throw new IllegalArgumentException(
                                "Source symlink is not a transactional input");
                    if (Files.isRegularFile(file))
                        inputs.put(
                                root.relativize(file).toString(), hash(Files.readAllBytes(file)));
                }
            }
        for (String relative : REQUIRED) {
            Path file = path(root, relative);
            if (Files.isRegularFile(file)) inputs.put(relative, hash(Files.readAllBytes(file)));
        }
        return inputs;
    }

    static Revision revision(Path root) throws Exception {
        var inputs = inputs(root);
        var absent = new TreeSet<String>(REQUIRED);
        absent.removeAll(inputs.keySet());
        StringBuilder canonical = new StringBuilder("asset-revision:1\n");
        inputs.forEach((p, h) -> canonical.append(p).append('\0').append(h).append('\n'));
        absent.forEach(p -> canonical.append(p).append("\0absent\n"));
        return new Revision(
                1, hash(canonical.toString().getBytes(StandardCharsets.UTF_8)), inputs, absent);
    }

    static void copy(Path from, Path to, Map<String, String> inputs) throws Exception {
        Files.createDirectories(to);
        for (String relative : new TreeSet<>(inputs.keySet())) {
            Path target = path(to, relative);
            Files.createDirectories(target.getParent());
            Files.copy(path(from, relative), target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static List<FileChange> changes(
            Path before, Path after, ObjectMapper json, Map<String, String> original)
            throws Exception {
        var a = original;
        var b = inputs(after);
        var paths = new TreeSet<>(a.keySet());
        paths.addAll(b.keySet());
        var result = new ArrayList<FileChange>();
        for (String relative : paths) {
            String old = a.get(relative), next = b.get(relative);
            if (Objects.equals(old, next)) continue;
            if (old != null && next != null && relative.endsWith(".json")) {
                var left = json.readTree(path(before, relative).toFile());
                var right = json.readTree(path(after, relative).toFile());
                if (Objects.equals(left, right)) {
                    Files.copy(
                            path(before, relative),
                            path(after, relative),
                            StandardCopyOption.REPLACE_EXISTING);
                    continue;
                }
            }
            result.add(
                    new FileChange(
                            relative,
                            old == null
                                    ? FileAction.create
                                    : next == null ? FileAction.delete : FileAction.replace,
                            old,
                            next));
        }
        return result;
    }

    static List<Conflict> conflicts(Revision expected, Revision actual) {
        var paths = new TreeSet<>(expected.inputSha256().keySet());
        paths.addAll(actual.inputSha256().keySet());
        var conflicts = new ArrayList<Conflict>();
        for (String p : paths)
            if (!Objects.equals(expected.inputSha256().get(p), actual.inputSha256().get(p)))
                conflicts.add(
                        new Conflict(
                                p,
                                expected.inputSha256().get(p),
                                actual.inputSha256().get(p),
                                "Project input changed since preview"));
        if (conflicts.isEmpty() && !expected.equals(actual))
            conflicts.add(
                    new Conflict(
                            "prometeu.json",
                            expected.inputSha256().get("prometeu.json"),
                            actual.inputSha256().get("prometeu.json"),
                            "Revision identity mismatch; obtain a fresh canonical project revision"));
        return conflicts;
    }

    static void write(ObjectMapper json, Path path, Object value) throws Exception {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), ".record-", ".tmp");
        try {
            Files.write(temporary, json.writeValueAsBytes(value));
            Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
