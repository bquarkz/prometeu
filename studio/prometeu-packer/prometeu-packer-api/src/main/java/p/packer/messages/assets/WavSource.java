package p.packer.messages.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

/** Portable authorship record. Banks bind to its ID independently of source filenames. */
public record WavSource(String id, String path) {
    public static final String DIRECTORY = "assets/.library/wav";

    public WavSource {
        canonicalId(id);
        var relative = Path.of(path);
        if (!relative.startsWith("sources")
                || relative.isAbsolute()
                || !relative.normalize().equals(relative)
                || path.contains("\\")
                || !path.toLowerCase(Locale.ROOT).endsWith(".wav"))
            throw new IllegalArgumentException("Expected a WAV path under sources/");
    }

    public static String canonicalId(String id) {
        if (!UUID.fromString(id).toString().equals(id))
            throw new IllegalArgumentException("Invalid WAV source ID");
        return id;
    }

    /** Reject symlinks to paths outside the project, including for not-yet-created files. */
    public static Path contained(Path project, String relative) throws IOException {
        Path root = project.toRealPath();
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) throw new IOException("Path outside project: " + relative);
        for (Path parent = target; parent != null; parent = parent.getParent()) {
            if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
                if (!parent.toRealPath().startsWith(root))
                    throw new IOException("Path outside project: " + relative);
                break;
            }
        }
        return target;
    }

    public Path origin(Path project) throws IOException {
        var file = contained(project, path);
        if (!file.toRealPath().startsWith(project.toRealPath().resolve("sources")))
            throw new IOException("WAV source outside sources/: " + path);
        return file;
    }

    public static WavSource read(Path project, String id, ObjectMapper mapper) throws IOException {
        var file = contained(project, DIRECTORY + "/" + canonicalId(id) + ".json");
        var source = mapper.readValue(file.toFile(), WavSource.class);
        if (!id.equals(source.id())) throw new IOException("WAV source ID differs from filename");
        return source;
    }
}
