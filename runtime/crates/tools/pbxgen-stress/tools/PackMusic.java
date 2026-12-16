import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import p.packer.services.AudioBankPacker;

/** Fixture adapter only: the existing packer owns validation, codecs and serialization. */
class PackMusic {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        ObjectMapper mapper = new ObjectMapper();
        var packed = AudioBankPacker.pack(root, root.resolve("song.json"), true, mapper);
        var repeated = AudioBankPacker.pack(root, root.resolve("song.json"), true, mapper);
        if (!Arrays.equals(packed.payload(), repeated.payload()) || packed.decodedSize() != repeated.decodedSize()) {
            throw new IllegalStateException("Audio packer output changed for identical input");
        }
        Files.write(root.resolve("storm-eagle.mbnk"), packed.payload());
        Files.write(root.resolve("bank-metrics.json"), mapper.writerWithDefaultPrettyPrinter()
            .writeValueAsBytes(Map.of("cartridge_bytes", packed.payload().length,
                                     "decoded_size", packed.decodedSize(),
                                     "pcm_bytes", packed.pcmBytes(),
                                     "version", 1)));
        System.out.println("MusicBank: " + packed.payload().length + " cartridge bytes, "
            + packed.pcmBytes() + " PCM bytes, " + packed.decodedSize() + " decoded bytes");
    }
}
