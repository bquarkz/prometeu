package p.packer.services;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AudioBankPackerTest {
    @TempDir Path temporary;
    private final ObjectMapper mapper = new ObjectMapper();

    private Path fixtures() throws Exception {
        return Path.of(
                        Objects.requireNonNull(
                                        getClass().getResource("/fixtures/audio/pcm-only.json"))
                                .toURI())
                .getParent();
    }

    @Test
    void matchesIndependentBinaryFixturesForBothBankTypesAndMixedCodecs() throws Exception {
        Path root = fixtures();
        for (String name : List.of("pcm-only", "ima-only", "mixed-sound", "mixed-music")) {
            boolean music = name.equals("mixed-music");
            Path manifest = root.resolve(name + ".json");
            var result = AudioBankPacker.pack(root, manifest, music, mapper);
            assertArrayEquals(
                    Files.readAllBytes(root.resolve(name + (music ? ".mbnk" : ".sbnk"))),
                    result.payload(),
                    name);
            assertTrue(result.decodedSize() > result.pcmBytes());
            assertEquals(name.startsWith("mixed") ? 6000 : 2000, result.pcmBytes());
            Map<Path, byte[]> snapshot = new HashMap<>();
            for (Path path : result.sources())
                snapshot.put(path.toAbsolutePath().normalize(), Files.readAllBytes(path));
            assertArrayEquals(
                    result.payload(),
                    AudioBankPacker.packSnapshot(root, manifest, music, mapper, snapshot)
                            .payload());
        }
    }

    @Test
    void importedSourceIsFrozenWithTheBankAndMustStayUnderSources() throws Exception {
        Path bank = Files.createDirectories(temporary.resolve("assets/sfx"));
        Path catalog = Files.createDirectories(temporary.resolve("assets/.library/wav"));
        Path source = Files.createDirectories(temporary.resolve("sources")).resolve("snare.wav");
        Files.copy(fixtures().resolve("mono.wav"), source);
        String id = "11b581aa-329d-461b-b193-1883769afe6b";
        var record = mapper.createObjectNode().put("id", id).put("path", "sources/snare.wav");
        var entry = catalog.resolve(id + ".json");
        mapper.writeValue(entry.toFile(), record);
        var doc = mapper.createObjectNode();
        doc.putArray("samples").addObject().put("source_id", id);
        Path manifest = bank.resolve("bank.json");
        mapper.writeValue(manifest.toFile(), doc);
        Map<Path, byte[]> snapshot = new HashMap<>();
        for (var input : AudioBankPacker.capture(bank, manifest, temporary, false, mapper))
            snapshot.put(input.key(), input.bytes());
        Files.delete(source);
        var packed = AudioBankPacker.packSnapshot(bank, manifest, false, mapper, snapshot);
        assertEquals(2000, packed.pcmBytes());
        assertThrows(
                IOException.class,
                () -> AudioBankPacker.capture(bank, manifest, temporary, false, mapper));
        Files.createSymbolicLink(source, fixtures().resolve("mono.wav"));
        assertThrows(
                IOException.class,
                () -> AudioBankPacker.capture(bank, manifest, temporary, false, mapper));
    }

    @Test
    void rejectsMissingSamplesExternalDependenciesAndMalformedLoops() throws Exception {
        Path root = fixtures();
        String original = Files.readString(root.resolve("mixed-music.json"));
        for (String json :
                List.of(
                        original.replace("\"loop_end\": 1000", "\"loop_end\": 1001"),
                        original.replace("\"sample\": 1", "\"sample\": 2"),
                        original.replace("mono.wav", "../mono.wav"),
                        original.replace("mono.wav", "absent.wav"),
                        original.replace("PCM16_LE", "ADPCM"),
                        original.replace("\"ppq\": 960", "\"ppq\": 24"))) {
            Path file = temporary.resolve("invalid.json");
            Files.writeString(file, json);
            assertThrows(Exception.class, () -> AudioBankPacker.pack(root, file, true, mapper));
        }
    }

    @Test
    void rejectsNonNumericPlaybackDefaults() throws Exception {
        Path root = fixtures();
        Path manifest = temporary.resolve("bad-pitch.json");
        Files.writeString(
                manifest,
                Files.readString(root.resolve("pcm-only.json"))
                        .replace(
                                "\"codec\": \"PCM16_LE\"",
                                "\"codec\": \"PCM16_LE\", \"default_pitch\": \"invalid\""));
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBankPacker.pack(root, manifest, false, mapper));
    }

    @Test
    void rejectsMalformedWavAndSupportsProductionPcmConversion() throws Exception {
        byte[] source = Files.readAllBytes(fixtures().resolve("mono.wav"));
        source[20] = 99;
        Files.write(temporary.resolve("bad.wav"), source);
        Path manifest = temporary.resolve("bank.json");
        Files.writeString(manifest, "{\"samples\":[{\"file\":\"bad.wav\"}]}");
        assertThrows(
                IllegalArgumentException.class,
                () -> AudioBankPacker.pack(temporary, manifest, false, mapper));
    }
}
