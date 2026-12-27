package p.studio.api.execution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;

/** Bounded immutable input of one compilation, consumed by interactive execution. */
public record ExecutionSources(
        String buildId,
        String programSha256,
        Map<Integer, Source> sources,
        List<FunctionVariables> variables,
        Map<Integer, String> globals,
        Map<Integer, String> globalTypes) {
    public static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_FILES = 1024;
    public static final int MAX_CAPTURE_BYTES = 16 * 1024 * 1024;
    public static final ExecutionSources EMPTY = new ExecutionSources("", "", Map.of());

    public ExecutionSources(String buildId, String programSha256, Map<Integer, Source> sources) {
        this(buildId, programSha256, sources, List.of(), Map.of(), Map.of());
    }

    public ExecutionSources(
            String buildId,
            String programSha256,
            Map<Integer, Source> sources,
            List<FunctionVariables> variables,
            Map<Integer, String> globals) {
        this(buildId, programSha256, sources, variables, globals, Map.of());
    }

    public record Variable(String name, int slot, int width, long start, long end, String type) {
        public Variable(String name, int slot, int width, long start, long end) {
            this(name, slot, width, start, end, "");
        }

        public Variable {
            Objects.requireNonNull(name);
            Objects.requireNonNull(type);
            if (name.isBlank() || slot < 0 || width < 1 || start < 0 || end < start)
                throw new IllegalArgumentException("Invalid variable identity");
        }
    }

    public record FunctionVariables(int fileId, long start, long end, List<Variable> values) {
        public FunctionVariables {
            if (fileId < 0 || start < 0 || end < start)
                throw new IllegalArgumentException("Invalid function scope");
            values = List.copyOf(values);
        }
    }

    public record Source(
            int fileId,
            int projectId,
            String path,
            String logicalPath,
            String kind,
            String sha256,
            String text,
            CodeDocumentRef reference,
            String languageId) {
        public Source(
                int fileId,
                int projectId,
                String path,
                String logicalPath,
                String kind,
                String sha256,
                String text,
                CodeDocumentRef reference) {
            this(fileId, projectId, path, logicalPath, kind, sha256, text, reference, "text");
        }

        public Source(
                int fileId,
                int projectId,
                String path,
                String logicalPath,
                String kind,
                String sha256,
                String text) {
            this(fileId, projectId, path, logicalPath, kind, sha256, text, null);
        }

        public Source {
            if (fileId < 0 || projectId < 0)
                throw new IllegalArgumentException("Invalid source identity");
            Objects.requireNonNull(path);
            Objects.requireNonNull(logicalPath);
            Objects.requireNonNull(kind);
            if (Objects.requireNonNull(languageId).isBlank() || languageId.length() > 256)
                throw new IllegalArgumentException("Invalid execution source language");
            Objects.requireNonNull(sha256);
            Objects.requireNonNull(text);
            if (!Set.of("source", "dependency", "sdk", "generated").contains(kind))
                throw new IllegalArgumentException("Invalid execution source kind");
            if (reference != null) {
                var required =
                        switch (kind) {
                            case "sdk" -> CodeDocumentRef.Kind.INSTALLED;
                            case "generated" -> CodeDocumentRef.Kind.GENERATED;
                            default -> CodeDocumentRef.Kind.SOLUTION;
                        };
                if (reference.kind() != required)
                    throw new IllegalArgumentException(
                            "Reference does not identify this source kind");
            }
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_FILE_BYTES || !digest(bytes).equals(sha256))
                throw new IllegalArgumentException("Invalid execution source size/revision");
        }
    }

    public ExecutionSources {
        Objects.requireNonNull(buildId);
        Objects.requireNonNull(programSha256);
        Objects.requireNonNull(sources);
        variables = List.copyOf(Objects.requireNonNull(variables));
        globals = Map.copyOf(Objects.requireNonNull(globals));
        globalTypes = Map.copyOf(Objects.requireNonNull(globalTypes));
        if (variables.size() > 100_000 || globals.size() > 100_000)
            throw new IllegalArgumentException("Debug symbol limit");
        if (!programSha256.isEmpty() && !programSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid program identity");
        if (sources.size() > MAX_FILES)
            throw new IllegalArgumentException("Execution source count limit");
        long bytes = buildId.getBytes(StandardCharsets.UTF_8).length + programSha256.length() + 16L;
        int variableCount = 0;
        for (var function : variables) {
            if (!sources.containsKey(function.fileId()))
                throw new IllegalArgumentException("Unknown variable source");
            bytes += 32;
            for (var variable : function.values()) {
                if (++variableCount > 100_000
                        || variable.start() < function.start()
                        || variable.end() > function.end())
                    throw new IllegalArgumentException("Invalid variable scope");
                bytes +=
                        variable.name().getBytes(StandardCharsets.UTF_8).length
                                + variable.type().getBytes(StandardCharsets.UTF_8).length
                                + 40L;
            }
        }
        for (var entry : globals.entrySet()) {
            if (entry.getKey() < 0 || entry.getValue().isBlank())
                throw new IllegalArgumentException("Invalid global symbol");
            bytes += entry.getValue().getBytes(StandardCharsets.UTF_8).length + 16L;
        }
        for (var entry : globalTypes.entrySet()) {
            if (!globals.containsKey(entry.getKey()))
                throw new IllegalArgumentException("Unknown global symbol");
            bytes += entry.getValue().getBytes(StandardCharsets.UTF_8).length + 16L;
        }
        if (bytes > MAX_CAPTURE_BYTES)
            throw new IllegalArgumentException("Execution source capture metadata limit");
        for (var e : sources.entrySet()) {
            var s = Objects.requireNonNull(e.getValue());
            if (e.getKey() != s.fileId())
                throw new IllegalArgumentException("Mismatched source ID");
            bytes +=
                    s.text().getBytes(StandardCharsets.UTF_8).length
                            + s.path().getBytes(StandardCharsets.UTF_8).length
                            + s.logicalPath().getBytes(StandardCharsets.UTF_8).length
                            // Optional references have a separate bound: MAX_FILES entries
                            // of at most 4096 UTF-16 units (CodeDocumentRef).
                            + 128L;
            if (bytes > MAX_CAPTURE_BYTES)
                throw new IllegalArgumentException("Execution source capture byte limit");
        }
        sources = Map.copyOf(sources);
    }

    public static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
