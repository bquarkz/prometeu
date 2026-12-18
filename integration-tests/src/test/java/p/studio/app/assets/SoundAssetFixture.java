package p.studio.app.assets;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

public final class SoundAssetFixture {
    private SoundAssetFixture() {}

    static void writeMonoPcm16(Path file, int decodedBytes) throws IOException {
        var wav = ByteBuffer.allocate(44 + decodedBytes).order(ByteOrder.LITTLE_ENDIAN);
        wav.putInt(0x46464952).putInt(36 + decodedBytes).putInt(0x45564157);
        wav.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1);
        wav.putInt(22050).putInt(44100).putShort((short) 2).putShort((short) 16);
        wav.putInt(0x61746164).putInt(decodedBytes);
        Files.write(file, wav.array());
    }

    public static void copyTo(Path project) throws IOException, URISyntaxException {
        PongAssetFixture.copyTo(project);
        PongAssetFixture.copyResource("fixtures/sound-bank", project);
        PongAssetFixture.copyResource("fixtures/sound-input", project);
        Files.writeString(project.resolve("src/mod.barrel"), "");
        Files.writeString(project.resolve("src/main.pbs"), "");
    }
}
