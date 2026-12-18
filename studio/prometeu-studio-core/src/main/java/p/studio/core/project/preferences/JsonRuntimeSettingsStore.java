package p.studio.core.project.preferences;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.core.project.AtomicProjectJson;

public final class JsonRuntimeSettingsStore implements RuntimeSettingsStore {
    private final Path file;
    private final ObjectMapper mapper;

    public JsonRuntimeSettingsStore(Path file, ObjectMapper mapper) {
        this.file = file.toAbsolutePath().normalize();
        this.mapper = mapper.copy();
    }

    private record Settings(String runtimePath) {}

    @Override
    public synchronized String load() {
        if (!Files.exists(file)) return null;
        try {
            var value = mapper.readValue(file.toFile(), Settings.class);
            return normalize(value.runtimePath());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public synchronized void save(String installation) {
        String value = normalize(installation);
        if (value != null) validate(value);
        AtomicProjectJson.write(file, mapper, new Settings(value));
    }

    @Override
    public void validate(String installation) {
        String value = normalize(installation);
        if (value == null) throw new IllegalArgumentException("Runtime installation is missing");
        String name =
                System.getProperty("os.name").startsWith("Windows")
                        ? "prometeu-runtime.exe"
                        : "prometeu-runtime";
        Path executable = Path.of(value).resolve(name);
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
            throw new IllegalArgumentException("Interactive runtime not found: " + executable);
    }

    private static String normalize(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }
}
