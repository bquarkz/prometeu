package p.packer.messages.assets;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

/** The PCM normalization shared by WAV audition and audio bank publication. */
public record WavePcm(int rate, int channels, short[] pcm) {
    private record Layout(int format, int channels, int rate, int bits, ByteBuffer data) {
        long decodedBytes() {
            return 2L * (data.remaining() / (bits / 8));
        }
    }

    /** Inspect RIFF chunks without allocating PCM or reading the sample payload. */
    public static long decodedBytes(Path file) throws IOException {
        try (var channel = FileChannel.open(file);
                var arena = Arena.ofConfined()) {
            long length = channel.size();
            if (length < 12 || length > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid WAV length");
            return layout(
                            channel.map(FileChannel.MapMode.READ_ONLY, 0, length, arena)
                                    .asByteBuffer())
                    .decodedBytes();
        }
    }

    private static Layout layout(ByteBuffer b) {
        int length = b.remaining();
        if (length < 12) throw new IllegalArgumentException("truncated WAV");
        b.order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt(0) != 0x46464952
                || b.getInt(8) != 0x45564157
                || Integer.toUnsignedLong(b.getInt(4)) + 8 != length)
            throw new IllegalArgumentException("invalid RIFF/WAVE size");
        int format = 0, channels = 0, rate = 0, bits = 0, align = 0;
        ByteBuffer data = null;
        for (int p = 12; p < length; ) {
            if (length - p < 8) throw new IllegalArgumentException("WAV chunk header");
            long size = Integer.toUnsignedLong(b.getInt(p + 4));
            if (size > length - p - 8) throw new IllegalArgumentException("WAV chunk size");
            int n = (int) size;
            if (b.getInt(p) == 0x20746d66) {
                if (n < 16 || format != 0) throw new IllegalArgumentException("WAV fmt");
                format = Short.toUnsignedInt(b.getShort(p + 8));
                channels = Short.toUnsignedInt(b.getShort(p + 10));
                rate = b.getInt(p + 12);
                align = Short.toUnsignedInt(b.getShort(p + 20));
                bits = Short.toUnsignedInt(b.getShort(p + 22));
            }
            if (b.getInt(p) == 0x61746164) {
                if (data != null) throw new IllegalArgumentException("multiple WAV data chunks");
                data = b.slice(p + 8, n).order(ByteOrder.LITTLE_ENDIAN);
            }
            p = Math.addExact(p + 8, n + (n & 1));
            if (p > length) throw new IllegalArgumentException("WAV missing chunk padding");
        }
        if (channels < 1
                || channels > 2
                || rate <= 0
                || data == null
                || !(format == 1 && (bits == 8 || bits == 16 || bits == 24 || bits == 32)
                        || format == 3 && bits == 32)
                || align != channels * (bits / 8)
                || data.remaining() % align != 0)
            throw new IllegalArgumentException(
                    "unsupported WAV layout (PCM8/16/24/32 or float32 mono/stereo)");
        return new Layout(format, channels, rate, bits, data);
    }

    public static WavePcm decode(byte[] bytes) {
        var layout = layout(ByteBuffer.wrap(bytes));
        var data = layout.data();
        int format = layout.format(), bits = layout.bits();
        short[] pcm = new short[data.remaining() / (bits / 8)];
        for (int j = 0; j < pcm.length; j++) {
            int v;
            if (format == 3) {
                float f = data.getFloat();
                if (!Float.isFinite(f)) throw new IllegalArgumentException("nonfinite WAV float");
                v = Math.round(Math.max(-1f, Math.min(1f, f)) * 32768f);
            } else
                v =
                        switch (bits) {
                            case 8 -> (Byte.toUnsignedInt(data.get()) - 128) << 8;
                            case 16 -> data.getShort();
                            case 24 -> {
                                int x =
                                        Byte.toUnsignedInt(data.get())
                                                | Byte.toUnsignedInt(data.get()) << 8
                                                | data.get() << 16;
                                yield x >> 8;
                            }
                            case 32 -> data.getInt() >> 16;
                            default -> throw new IllegalArgumentException("WAV bits");
                        };
            pcm[j] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return new WavePcm(layout.rate(), layout.channels(), pcm);
    }
}
