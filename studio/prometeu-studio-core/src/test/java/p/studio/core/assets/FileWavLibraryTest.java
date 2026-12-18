package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import javax.sound.sampled.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileWavLibraryTest {
    @TempDir Path temp;

    private static void writeWave(Path file, byte... pcm) throws IOException {
        var format = new AudioFormat(8000, 8, 2, false, false);
        try (var stream =
                new AudioInputStream(new ByteArrayInputStream(pcm), format, pcm.length / 2)) {
            AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file.toFile());
        }
    }

    @Test
    void copiesOnceAndReopensStereoPeaksFromDiscardableCache() throws Exception {
        Path game = Files.createDirectory(temp.resolve("game"));
        Path original = temp.resolve("stereo.wav");
        writeWave(original, (byte) 0, (byte) 255, (byte) 128, (byte) 128);
        var library = new FileWavLibrary(game, ignored -> () -> {});
        var entry = library.importWav(original);
        Path source = game.resolve(entry.path());
        assertEquals("sources/stereo.wav", entry.path());
        assertEquals(-1, Files.mismatch(original, source));
        assertEquals(entry, library.importWav(source));
        assertEquals(entry, library.entries(library.ids()).getFirst());
        var imported = library.preview(entry.id());
        assertEquals(Files.size(source), imported.sourceBytes());
        var first = imported.waveform();
        assertEquals(2, first.channels());
        assertEquals(2, first.frames());
        assertEquals(8000, first.rate());
        assertArrayEquals(new short[] {-32768, 0, 0, 32512, 0, 0, 0, 0}, first.peaks());

        Path cache = game.resolve(".cache/waveforms/" + entry.id() + ".json");
        var sentinel = FileTime.fromMillis(4000);
        Files.setLastModifiedTime(cache, sentinel);
        var reopened = new FileWavLibrary(game, ignored -> () -> {});
        var cached = reopened.preview(entry.id());
        assertEquals(Files.size(source), cached.sourceBytes());
        assertArrayEquals(first.peaks(), cached.waveform().peaks());
        assertEquals(sentinel, Files.getLastModifiedTime(cache));
        Files.writeString(cache, "incomplete");
        assertArrayEquals(first.peaks(), reopened.waveform(entry.id()).peaks());
        var originalTimestamp = Files.getLastModifiedTime(source);
        writeWave(source, (byte) 128, (byte) 128, (byte) 128, (byte) 128);
        Files.setLastModifiedTime(source, originalTimestamp);
        assertArrayEquals(new short[8], reopened.reimport(entry.id()).peaks());
        assertArrayEquals(new short[8], reopened.waveform(entry.id()).peaks());
        writeWave(source, (byte) 128, (byte) 128);
        var resized = reopened.reimportPreview(entry.id());
        assertEquals(Files.size(source), resized.sourceBytes());
        assertEquals(1, resized.waveform().frames());
        assertThrows(UncheckedIOException.class, () -> reopened.importWav(original));
        assertEquals(1, reopened.ids().size());
    }

    @Test
    void rejectsInvalidInputBeforeCreatingSourceOrMetadata() throws Exception {
        var game = Files.createDirectory(temp.resolve("game"));
        var library = new FileWavLibrary(game, ignored -> () -> {});
        assertThrows(
                IllegalArgumentException.class,
                () -> library.importWav(Files.writeString(temp.resolve("bad.wav"), "invalid")));
        assertFalse(Files.exists(game.resolve("sources")));
        assertTrue(library.ids().isEmpty());
    }
}
