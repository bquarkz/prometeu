package p.infra.preferences;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

/** File-backed preferences for a development launch's isolated home. */
public final class DevPreferencesFactory implements PreferencesFactory {
    private final Path root =
            Path.of(System.getProperty("prometeu.dev.preferences"), ".java-preferences");
    private final Preferences user = new Node(null, "", root.resolve("user"));
    private final Preferences system = new Node(null, "", root.resolve("system"));

    @Override
    public Preferences userRoot() {
        return user;
    }

    @Override
    public Preferences systemRoot() {
        return system;
    }

    private static final class Node extends AbstractPreferences {
        private final Path directory;
        private final Properties values = new Properties();

        Node(Node parent, String name, Path directory) {
            super(parent, name);
            this.directory = directory;
            try {
                read();
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot read development preferences", failure);
            }
        }

        private void read() throws IOException {
            Path file = directory.resolve("values.properties");
            if (Files.exists(file))
                try (var input = Files.newInputStream(file)) {
                    values.load(input);
                }
        }

        @Override
        protected void putSpi(String key, String value) {
            values.setProperty(key, value);
            persist();
        }

        @Override
        protected String getSpi(String key) {
            return values.getProperty(key);
        }

        @Override
        protected void removeSpi(String key) {
            values.remove(key);
            persist();
        }

        private void persist() {
            try {
                flushSpi();
            } catch (BackingStoreException failure) {
                throw new IllegalStateException("Cannot write development preferences", failure);
            }
        }

        @Override
        protected String[] keysSpi() {
            return values.stringPropertyNames().toArray(String[]::new);
        }

        @Override
        protected String[] childrenNamesSpi() throws BackingStoreException {
            if (!Files.isDirectory(directory)) return new String[0];
            try (var children = Files.list(directory)) {
                return children.filter(Files::isDirectory)
                        .map(p ->
                                new String(
                                        Base64.getUrlDecoder().decode(p.getFileName().toString()),
                                        StandardCharsets.UTF_8))
                        .toArray(String[]::new);
            } catch (IOException | IllegalArgumentException failure) {
                throw new BackingStoreException(failure);
            }
        }

        @Override
        protected AbstractPreferences childSpi(String name) {
            String encoded =
                    Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(name.getBytes(StandardCharsets.UTF_8));
            return new Node(this, name, directory.resolve(encoded));
        }

        @Override
        protected void removeNodeSpi() throws BackingStoreException {
            try {
                Files.deleteIfExists(directory.resolve("values.properties"));
                Files.deleteIfExists(directory);
            } catch (IOException failure) {
                throw new BackingStoreException(failure);
            }
        }

        @Override
        protected void syncSpi() throws BackingStoreException {
            try {
                values.clear();
                read();
            } catch (IOException failure) {
                throw new BackingStoreException(failure);
            }
        }

        @Override
        protected void flushSpi() throws BackingStoreException {
            try {
                Files.createDirectories(directory);
                try (var output = Files.newOutputStream(directory.resolve("values.properties"))) {
                    values.store(output, null);
                }
            } catch (IOException failure) {
                throw new BackingStoreException(failure);
            }
        }
    }
}
