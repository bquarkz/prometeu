package p.studio.core.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.sound.sampled.*;
import p.packer.messages.assets.WavSource;
import p.packer.messages.assets.WavePcm;
import p.studio.api.assets.WavLibrary;
import p.studio.api.automation.ProjectAccess;
import p.studio.core.project.AtomicProjectJson;

public final class FileWavLibrary implements WavLibrary {
    private static final int BINS = 768;
    private final Path project;
    private final ProjectAccess access;
    private final ObjectMapper json = new ObjectMapper();

    public FileWavLibrary(Path project, ProjectAccess access) {
        this.project = project;
        this.access = access;
    }

    @Override
    public List<String> ids() {
        try (var lease = access.enterManual(project)) {
            var directory = WavSource.contained(project, WavSource.DIRECTORY);
            if (!Files.exists(directory)) return List.of();
            try (var files = Files.list(directory)) {
                return files.map(p -> p.getFileName().toString())
                        .filter(n -> n.endsWith(".json"))
                        .map(n -> n.substring(0, n.length() - 5))
                        .sorted()
                        .toList();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public List<Entry> entries(List<String> ids) {
        try (var lease = access.enterManual(project)) {
            var page = new ArrayList<Entry>(ids.size());
            for (var id : ids) {
                var source = WavSource.read(project, id, json);
                page.add(new Entry(id, source.path()));
            }
            return List.copyOf(page);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized Entry importWav(Path file) {
        try (var lease = access.enterManual(project)) {
            var root = project.toRealPath();
            var original = file.toRealPath();
            Path sources = root.resolve("sources");
            Path target =
                    original.startsWith(sources)
                            ? original
                            : sources.resolve(original.getFileName());
            String path = root.relativize(target).toString().replace('\\', '/');
            String id = UUID.nameUUIDFromBytes(path.getBytes(StandardCharsets.UTF_8)).toString();
            var source = new WavSource(id, path);
            WavSource.contained(root, path);
            if (Files.exists(sources) && !sources.toRealPath().equals(sources))
                throw new IOException("Expected a project-local sources directory");
            byte[] bytes = Files.readAllBytes(original);
            var pcm = WavePcm.decode(bytes);
            if (pcm.pcm().length == 0) throw new IllegalArgumentException("Empty WAV: " + file);
            boolean copy = !target.equals(original);
            if (copy && Files.exists(target)) {
                if (Files.mismatch(original, source.origin(root)) != -1)
                    throw new IOException("A different WAV exists at " + path);
                copy = false;
            }
            Path metadata = WavSource.contained(root, WavSource.DIRECTORY + "/" + id + ".json");
            if (Files.exists(metadata) && !source.equals(WavSource.read(root, id, json)))
                throw new IOException("WAV identity already belongs to a different source");
            if (copy) {
                Files.createDirectories(sources);
                Path temp = Files.createTempFile(sources, ".wav-", ".tmp");
                try {
                    Files.write(temp, bytes);
                    Files.move(temp, target);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            try {
                if (!Files.exists(metadata)) AtomicProjectJson.write(metadata, json, source);
            } catch (RuntimeException failure) {
                if (copy) Files.deleteIfExists(target);
                throw failure;
            }
            return new Entry(id, path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record CachedWaveform(
            int version, String path, long size, long modified, Waveform waveform) {}

    @Override
    public Preview preview(String id) {
        return readPreview(id, false);
    }

    @Override
    public Preview reimportPreview(String id) {
        return readPreview(id, true);
    }

    private Preview readPreview(String id, boolean force) {
        try (var lease = access.enterManual(project)) {
            var source = WavSource.read(project, id, json);
            var file = source.origin(project);
            return peaks(id, source.path(), file, force);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path localWav(String relative) throws IOException {
        var path = Path.of(relative);
        if (!path.normalize().equals(path)
                || !path.startsWith("assets")
                || !relative.toLowerCase(Locale.ROOT).endsWith(".wav"))
            throw new IllegalArgumentException("Invalid bank-local WAV");
        var file = WavSource.contained(project, relative).toRealPath();
        if (!file.startsWith(project.toRealPath().resolve("assets")))
            throw new IOException("WAV escapes assets");
        return file;
    }

    @Override
    public Preview bankLocalPreview(String relative) {
        try (var lease = access.enterManual(project)) {
            var id = UUID.nameUUIDFromBytes(relative.getBytes(StandardCharsets.UTF_8)).toString();
            return peaks(id, relative, localWav(relative), false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Preview peaks(String id, String path, Path file, boolean force) throws IOException {
        var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        long modified = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
        var cache = WavSource.contained(project, ".cache/waveforms/" + id + ".json");
        if (!force && Files.isRegularFile(cache)) {
            try {
                var saved = json.readValue(cache.toFile(), CachedWaveform.class);
                if (saved != null
                        && saved.version == 1
                        && path.equals(saved.path)
                        && saved.size == attrs.size()
                        && saved.modified == modified
                        && valid(saved.waveform)) return new Preview(saved.waveform, saved.size);
            } catch (IOException ignored) {
                /* Regenerate a missing or incomplete cache. */
            }
        }
        var pcm = WavePcm.decode(Files.readAllBytes(file));
        int channels = pcm.channels(), frames = pcm.pcm().length / channels;
        if (frames == 0) throw new IllegalArgumentException("Empty WAV: " + path);
        int bins = Math.min(BINS, frames);
        short[] peaks = new short[bins * channels * 2];
        for (int frame = 0; frame < frames; frame++) {
            int bin = (int) ((long) frame * bins / frames);
            for (int channel = 0; channel < channels; channel++) {
                int i = 2 * (bin * channels + channel);
                short sample = pcm.pcm()[frame * channels + channel];
                peaks[i] = (short) Math.min(peaks[i], sample);
                peaks[i + 1] = (short) Math.max(peaks[i + 1], sample);
            }
        }
        var waveform = new Waveform(pcm.rate(), channels, frames, peaks);
        try {
            AtomicProjectJson.write(
                    cache, json, new CachedWaveform(1, path, attrs.size(), modified, waveform));
        } catch (UncheckedIOException ignored) {
            /* The original is sufficient for preview. */
        }
        return new Preview(waveform, attrs.size());
    }

    private static boolean valid(Waveform w) {
        return w != null
                && w.rate() > 0
                && w.channels() >= 1
                && w.channels() <= 2
                && w.frames() > 0
                && w.peaks() != null
                && w.peaks().length == Math.min(BINS, w.frames()) * w.channels() * 2;
    }

    @Override
    public Audition openAudition(String id) {
        try (var lease = access.enterManual(project)) {
            var source = WavSource.read(project, id, json);
            return audition(source.origin(project));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (LineUnavailableException e) {
            throw new IllegalStateException("Audio output unavailable", e);
        }
    }

    @Override
    public Audition bankLocalAudition(String relative) {
        try (var lease = access.enterManual(project)) {
            return audition(localWav(relative));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (LineUnavailableException e) {
            throw new IllegalStateException("Audio output unavailable", e);
        }
    }

    private Audition audition(Path file) throws IOException, LineUnavailableException {
        var pcm = WavePcm.decode(Files.readAllBytes(file));
        var format = new AudioFormat(pcm.rate(), 16, pcm.channels(), true, false);
        var bytes =
                ByteBuffer.allocate(Math.multiplyExact(pcm.pcm().length, 2))
                        .order(ByteOrder.LITTLE_ENDIAN);
        bytes.asShortBuffer().put(pcm.pcm());
        if (bytes.capacity() == 0) throw new IllegalArgumentException("Empty WAV: " + file);
        return new PcmAudition(format, bytes.array());
    }
}
