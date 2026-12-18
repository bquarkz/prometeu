package p.studio.core.project.preferences;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.Objects;
import p.studio.api.ai.AcpSettings;
import p.studio.api.preferences.AgentSettingsStore;
import p.studio.core.project.AtomicProjectJson;

/** Global launch settings only; no credentials, session IDs or project state. */
public final class JsonAgentSettingsStore implements AgentSettingsStore {
    private final Path file;
    private final ObjectMapper mapper;

    public JsonAgentSettingsStore(Path file, ObjectMapper mapper) {
        this.file = file.toAbsolutePath().normalize();
        this.mapper = mapper.copy();
    }

    @Override
    public synchronized AcpSettings load() {
        if (!Files.exists(file)) return AcpSettings.defaults();
        try {
            return Objects.requireNonNull(
                    mapper.readValue(file.toFile(), AcpSettings.class), "Empty Studio AI settings");
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to read Studio AI settings: " + file, failure);
        }
    }

    @Override
    public synchronized void save(AcpSettings settings) {
        AtomicProjectJson.write(file, mapper, Objects.requireNonNull(settings));
    }
}
