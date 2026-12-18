package p.studio.api.appearance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Neutral port for independently installed appearance packages. */
public interface AppearanceLibrary {
    enum Kind {
        THEME,
        FONT,
        ICONS
    }

    record Resource(
            Kind kind,
            String id,
            String name,
            String version,
            Path directory,
            String tone,
            String fontUri,
            byte[] fontBytes,
            String themeUri,
            Map<String, String> iconPaths) {
        public Resource {
            fontBytes = fontBytes == null ? null : fontBytes.clone();
            iconPaths = Map.copyOf(iconPaths);
        }

        @Override
        public byte[] fontBytes() {
            return fontBytes == null ? null : fontBytes.clone();
        }
    }

    List<Resource> installed(Kind kind) throws IOException;

    Resource importArchive(Path archive, Kind expectedKind) throws IOException;

    default Resource importArchive(Path archive) throws IOException {
        return importArchive(archive, null);
    }

    static AppearanceLibrary empty() {
        return new AppearanceLibrary() {
            public List<Resource> installed(Kind kind) {
                return List.of();
            }

            public Resource importArchive(Path archive, Kind expectedKind) throws IOException {
                throw new IOException("Appearance installation is unavailable");
            }
        };
    }
}
