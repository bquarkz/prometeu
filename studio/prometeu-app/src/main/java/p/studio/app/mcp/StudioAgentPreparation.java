package p.studio.app.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import org.tomlj.Toml;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.app.install.ManagedStudioInstallation;

/**
 * Only the managed entry is edited; unrelated client configuration remains byte-for-byte intact.
 */
public final class StudioAgentPreparation implements AgentIntegrationPreparation {
    private final Path installation;
    private final ObjectMapper mapper;
    private final Map<Path, Result> preparationFailures =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final String BEGIN = "# Studio managed MCP entry ";
    private static final String END = "# End Studio managed MCP entry\n";
    private static final java.util.regex.Pattern TOOL_TABLE =
            java.util.regex.Pattern.compile(
                    "(?m)^(?:\\h*\n)*\\h*\\[mcp_servers\\.prometeu_studio\\.tools(?:\\.|\\])");

    public StudioAgentPreparation(Path installation, ObjectMapper mapper) {
        this.installation = installation;
        this.mapper = mapper;
    }

    @Override
    public synchronized Result prepare(Path projectRoot) {
        var result = prepareLocal(projectRoot);
        Path key = preparationKey(projectRoot);
        if (result.ready()) preparationFailures.remove(key);
        else preparationFailures.put(key, result);
        return result;
    }

    private Result prepareLocal(Path projectRoot) {
        try {
            Path root = projectRoot.toRealPath();
            if (!Files.isRegularFile(root.resolve("prometeu.json")))
                return new Result(false, "Project manifest not found.");
            if (ProjectConnectionFiles.tracked(root, ".codex/config.toml"))
                return new Result(
                        false,
                        "Client configuration is tracked. Keep machine-specific registration local before preparing this project.");
            Path directory = root.resolve(".codex"), config = directory.resolve("config.toml");
            if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(config))
                return new Result(false, "Client configuration path is unsafe.");
            String old = Files.exists(config) ? Files.readString(config) : "";
            String next = merge(old, entry(root));
            ManagedStudioInstallation.ensureAvailable(installation);
            Files.createDirectories(directory);
            ProjectConnectionFiles.ignore(root, ".codex/config.toml");
            ProjectConnectionFiles.ignore(root, ".studio/mcp/");
            if (!old.equals(next)) {
                int previous = old.indexOf(BEGIN);
                if (previous >= 0) {
                    ProjectConnectionFiles.ignore(root, ".codex/.studio-mcp.previous.toml");
                    String owned =
                            old.substring(previous, old.indexOf(END, previous) + END.length());
                    ProjectConnectionFiles.atomicPrivateWrite(
                            directory.resolve(".studio-mcp.previous.toml"),
                            owned.getBytes(StandardCharsets.UTF_8));
                }
                Path temporary =
                        Files.createTempFile(
                                directory,
                                ".studio-config-",
                                ".tmp",
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------")));
                try {
                    Files.writeString(temporary, next);
                    Files.move(
                            temporary,
                            config,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
            Path studio = root.resolve(".studio");
            if (Files.isSymbolicLink(studio))
                throw new IllegalStateException("Unsafe setup directory");
            Files.createDirectories(studio);
            Path setup = studio.resolve("setup.json");
            if (Files.isSymbolicLink(setup)) throw new IllegalStateException("Unsafe setup file");
            var value =
                    Files.exists(setup)
                            ? mapper.readTree(Files.readAllBytes(setup))
                            : mapper.createObjectNode();
            if (!(value instanceof com.fasterxml.jackson.databind.node.ObjectNode object))
                throw new IllegalStateException("Invalid setup");
            object.putObject("agentIntegration")
                    .put("schemaVersion", 1)
                    .put("enabled", true)
                    .put("clientProfile", "codex");
            String setupText = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(object);
            if (!Files.exists(setup) || !Files.readString(setup).equals(setupText)) {
                Path temporary = Files.createTempFile(studio, ".setup-", ".tmp");
                try {
                    Files.writeString(temporary, setupText);
                    Files.move(
                            temporary,
                            setup,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
            return new Result(
                    true,
                    "Assistant prepared. Trust this project in your client and reload MCP once if requested. Studio reserves editing before each integrated prompt; no token copying or restart reconfiguration is needed.");
        } catch (ManagedStudioInstallation.MissingInstallation missing) {
            return new Result(false, missing.getMessage());
        } catch (Conflict conflict) {
            return new Result(false, conflict.getMessage());
        } catch (Exception failure) {
            return new Result(
                    false,
                    "Preparation incomplete. Check the Studio installation and project/configuration permissions; existing client settings were not deliberately replaced.");
        }
    }

    @Override
    public Result status(Path projectRoot) {
        var failure = preparationFailures.get(preparationKey(projectRoot));
        if (failure != null) return failure;
        try {
            Path root = projectRoot.toRealPath(), config = root.resolve(".codex/config.toml");
            if (Files.isSymbolicLink(config.getParent()) || Files.isSymbolicLink(config))
                return new Result(
                        false,
                        "Unsafe client configuration path. Prepare the assistant after resolving it.");
            if (!Files.isRegularFile(config))
                return new Result(
                        false,
                        "Assistant setup is incomplete. Prepare the assistant for this project.");
            String old = Files.readString(config);
            if (!old.equals(merge(old, entry(root)))
                    || !Files.isExecutable(installation.resolve("current/runtime/bin/java")))
                return new Result(
                        false,
                        "Assistant setup is incomplete. Prepare the assistant from an installed Studio.");
            return new Result(
                    true,
                    "Assistant prepared. Trust this project in your client and reload MCP once if requested.");
        } catch (Conflict conflict) {
            return new Result(false, conflict.getMessage());
        } catch (Exception unavailable) {
            return new Result(
                    false, "Assistant setup could not be verified. Prepare the assistant again.");
        }
    }

    private static Path preparationKey(Path root) {
        try {
            return root.toRealPath();
        } catch (java.io.IOException missing) {
            return root.toAbsolutePath().normalize();
        }
    }

    public String entry(Path root) throws Exception {
        Path current = installation.resolve("current").toAbsolutePath();
        return "[mcp_servers.prometeu_studio]\ncommand = "
                + quote(current.resolve("runtime/bin/java").toString())
                + "\nargs = "
                + mapper.writeValueAsString(
                        List.of(
                                "-cp",
                                current.resolve("lib/*").toString(),
                                "p.studio.app.StudioLauncher",
                                "mcp",
                                "--project",
                                root.toString()))
                + "\ncwd = "
                + quote(root.toString())
                + "\nstartup_timeout_sec = 20\ntool_timeout_sec = 90\n";
    }

    private String quote(String text) throws Exception {
        return mapper.writeValueAsString(text);
    }

    static String merge(String old, String entry) throws Exception {
        if (Toml.parse(old).hasErrors())
            throw new Conflict("Existing client TOML is invalid; repair it before preparation.");
        String block = BEGIN + hash(entry) + "\n" + entry;
        int start = old.indexOf(BEGIN), end = old.indexOf(END);
        String next;
        if (start >= 0) {
            int body = old.indexOf('\n', start) + 1;
            if (start > 0 && old.charAt(start - 1) != '\n'
                    || body == 0
                    || end < body
                    || old.indexOf(BEGIN, body) >= 0)
                throw new Conflict(
                        "The Studio MCP entry was edited. Resolve the managed-entry conflict explicitly.");
            String recordedHash = old.substring(start + BEGIN.length(), body - 1);
            String contents = old.substring(body, end);
            String preferences = "";
            if (!recordedHash.equals(hash(contents))) {
                // Codex can insert per-tool approvals immediately after the launcher settings.
                var table = TOOL_TABLE.matcher(contents);
                if (!table.find())
                    throw new Conflict(
                            "The Studio MCP entry was edited. Resolve the managed-entry conflict explicitly.");
                String launcher = contents.substring(0, table.start());
                if (!recordedHash.equals(hash(launcher)))
                    throw new Conflict(
                            "The Studio MCP entry was edited. Resolve the managed-entry conflict explicitly.");
                preferences = contents.substring(launcher.length());
            }
            next = old.substring(0, start) + block + preferences + old.substring(end);
        } else {
            if (end >= 0 || Toml.parse(old).contains("mcp_servers.prometeu_studio"))
                throw new Conflict(
                        "A user-owned Studio MCP entry already exists; resolve it explicitly.");
            next = old + (old.isEmpty() || old.endsWith("\n") ? "" : "\n") + block + END;
        }
        if (Toml.parse(next).hasErrors())
            throw new Conflict(
                    "Client configuration conflicts with the Studio entry; nothing was overwritten.");
        var actual = Toml.parse(next).getTable("mcp_servers.prometeu_studio");
        var expected = Toml.parse(entry).getTable("mcp_servers.prometeu_studio");
        var launcherKeys = new HashSet<>(actual == null ? Set.<String>of() : actual.keySet());
        if (actual != null && actual.isTable("tools")) launcherKeys.remove("tools");
        if (actual == null
                || expected == null
                || !launcherKeys.equals(expected.keySet())
                || !Objects.equals(actual.getString("command"), expected.getString("command"))
                || !Objects.equals(actual.getString("cwd"), expected.getString("cwd"))
                || !Objects.equals(
                        actual.getLong("startup_timeout_sec"),
                        expected.getLong("startup_timeout_sec"))
                || !Objects.equals(
                        actual.getLong("tool_timeout_sec"), expected.getLong("tool_timeout_sec"))
                || actual.getArray("args") == null
                || !actual.getArray("args").toList().equals(expected.getArray("args").toList()))
            throw new Conflict(
                    "The managed Studio table conflicts with other client settings; resolve it explicitly.");
        return next;
    }

    private static String hash(String text) throws Exception {
        return HexFormat.of()
                .formatHex(
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static final class Conflict extends Exception {
        Conflict(String text) {
            super(text);
        }
    }
}
