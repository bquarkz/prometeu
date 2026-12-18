package p.packer.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import p.packer.messages.assets.SoundSampleLayout;
import p.packer.messages.assets.WavSource;
import p.packer.messages.assets.WavePcm;

/** SBNK/MBNK v1 producer in the existing packer. No host/runtime WAV dependency. */
public final class AudioBankPacker {
    private AudioBankPacker() {}

    public record Result(byte[] payload, int decodedSize, long pcmBytes, List<Path> sources) {}

    private record Encoded(JsonNode node, WavePcm wave, int codec, byte[] data, int offset) {}

    private static final int[] STEP = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
        73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408,
        449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
        9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
        32767
    };
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};

    static Path input(Path root, String file) throws IOException {
        Path base = root.toAbsolutePath().normalize(),
                realBase = root.toRealPath(),
                relative = Path.of(file);
        if (relative.isAbsolute()) throw bad("source must be relative");
        Path path = base.resolve(relative).normalize();
        if (!path.startsWith(base)
                || !path.toRealPath().startsWith(realBase)
                || !Files.isRegularFile(path))
            throw bad("source escapes asset root or is missing: " + file);
        return path;
    }

    static IllegalArgumentException bad(String message) {
        return new IllegalArgumentException("Audio bank: " + message);
    }

    static long n(JsonNode node, String field, long fallback, long min, long max) {
        JsonNode value = node.get(field);
        if (value == null) return fallback;
        if (!value.isIntegralNumber()
                || !value.canConvertToLong()
                || value.longValue() < min
                || value.longValue() > max) throw bad("invalid " + field);
        return value.longValue();
    }

    static int i(JsonNode node, String field, int fallback, int min, int max) {
        return (int) n(node, field, fallback, min, max);
    }

    static boolean flag(JsonNode node, String field, boolean fallback) {
        JsonNode v = node.get(field);
        if (v == null) return fallback;
        if (!v.isBoolean()) throw bad("invalid " + field);
        return v.booleanValue();
    }

    static String text(JsonNode node, String field, String fallback) {
        JsonNode v = node.get(field);
        if (v == null) return fallback;
        if (!v.isTextual()) throw bad("invalid " + field);
        return v.textValue();
    }

    static List<JsonNode> array(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null) return List.of();
        if (!v.isArray()) throw bad("invalid " + field);
        List<JsonNode> out = new ArrayList<>();
        v.forEach(x -> {
            if (!x.isObject()) throw bad(field + " must contain objects");
            out.add(x);
        });
        return out;
    }

    static long micros(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null) return 0;
        if (!value.isNumber()
                || !Double.isFinite(value.doubleValue())
                || value.doubleValue() < 0
                || value.doubleValue() * 1000.0 > 0xffff_ffffL) throw bad("invalid " + field);
        return Math.round(value.doubleValue() * 1000.0);
    }

    static long u(JsonNode node, String field, long fallback) {
        return n(node, field, fallback, 0, 0xffff_ffffL);
    }

    public static Result pack(Path root, Path manifest, boolean music, ObjectMapper mapper)
            throws IOException {
        var files = capture(root, manifest, null, music, mapper);
        var snapshot = new HashMap<Path, byte[]>();
        for (var file : files) snapshot.put(file.key().toAbsolutePath().normalize(), file.bytes());
        return packSnapshot(root, manifest, music, mapper, snapshot);
    }

    /** Logical keys keep project imports in the same frozen snapshot as bank-local samples. */
    public record Input(Path key, Path origin, byte[] bytes) {}

    private static Path sampleKey(Path root, JsonNode sample) {
        if (sample.has("source_id")) {
            if (sample.has("file")) throw bad("expected either source_id or file");
            String id = WavSource.canonicalId(text(sample, "source_id", ""));
            return root.resolve(".wav-sources").resolve(id + ".wav");
        }
        Path file = Path.of(text(sample, "file", "")).normalize();
        if (file.isAbsolute() || file.startsWith("..") || file.toString().isBlank())
            throw bad("invalid bank-local sample path");
        return root.resolve(file);
    }

    private static List<JsonNode> publishableSamples(JsonNode doc, boolean music) {
        return music
                ? array(doc, "samples")
                : SoundSampleLayout.published(doc).stream().map(SoundSampleLayout::sample).toList();
    }

    /** Capture all declared WAVs for callers inspecting the authored source set. */
    public static List<Input> capture(Path root, Path manifest, Path project, ObjectMapper mapper)
            throws IOException {
        return capture(root, manifest, project, true, mapper);
    }

    public static List<Input> capture(
            Path root, Path manifest, Path project, boolean music, ObjectMapper mapper)
            throws IOException {
        var inputs = new LinkedHashMap<Path, Input>();
        byte[] manifestBytes = Files.readAllBytes(manifest);
        inputs.put(manifest, new Input(manifest, manifest, manifestBytes));
        var doc = mapper.readTree(manifestBytes);
        if (doc == null || !doc.isObject()) throw bad("manifest must be an object");
        for (var sample : publishableSamples(doc, music)) {
            Path key = sampleKey(root, sample);
            Path origin;
            if (sample.has("source_id")) {
                if (project == null) throw bad("source_id requires a project WAV library");
                origin =
                        WavSource.read(project, sample.get("source_id").textValue(), mapper)
                                .origin(project);
            } else {
                origin = input(root, text(sample, "file", ""));
            }
            var prior = inputs.get(key);
            if (prior == null) inputs.put(key, new Input(key, origin, Files.readAllBytes(origin)));
            else if (!prior.origin().equals(origin)) throw bad("ambiguous sample key " + key);
        }
        return List.copyOf(inputs.values());
    }

    public static Result packSnapshot(
            Path root,
            Path manifest,
            boolean music,
            ObjectMapper mapper,
            Map<Path, byte[]> snapshot)
            throws IOException {
        if (snapshot == null) return pack(root, manifest, music, mapper);
        JsonNode doc = mapper.readTree(read(manifest, snapshot));
        if (doc == null || !doc.isObject()) throw bad("manifest must be an object");
        String name = text(doc, "name", "");
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        List<JsonNode> samples = publishableSamples(doc, music);
        List<JsonNode> instruments = array(doc, "instruments"), events = array(doc, "events");
        if (samples.size() > 65536
                || (!music && (samples.isEmpty() || !instruments.isEmpty() || !events.isEmpty())))
            throw bad("invalid sample/instrument/event counts");
        long tempo = n(doc, "tempo_us_per_quarter", 500000, 1, 0xffff_ffffL),
                duration = u(doc, "duration_ticks", 0),
                loop = n(doc, "loop_start_tick", 0xffff_ffffL, 0, 0xffff_ffffL);
        int tracks = i(doc, "track_count", music ? 1 : 0, 0, 256);
        if (i(doc, "ppq", 960, 960, 960) != 960) throw bad("ppq");
        if (music && (duration == 0 || tracks == 0 || (loop != 0xffff_ffffL && loop >= duration)))
            throw bad("invalid music duration/tracks/loop");
        if (!music && (duration != 0 || tracks != 0 || loop != 0xffff_ffffL))
            throw bad("SoundBank cannot contain a song");
        int metadata =
                Math.addExact(
                        SoundSampleLayout.metadataBytes(nameBytes.length, samples.size()),
                        Math.addExact(
                                Math.multiplyExact(instruments.size(), 64),
                                Math.multiplyExact(events.size(), 32)));
        int offset = metadata;
        long pcmBytes = 0;
        List<Encoded> encoded = new ArrayList<>();
        List<Path> sources = new ArrayList<>();
        sources.add(manifest);
        for (JsonNode s : samples) {
            Path source = sampleKey(root, s);
            sources.add(source);
            WavePcm w = WavePcm.decode(read(source, snapshot));
            String codec = text(s, "codec", "PCM16_LE");
            int id =
                    switch (codec) {
                        case "PCM16_LE" -> 0;
                        case "IMA_ADPCM_WAV4" -> 1;
                        default -> throw bad("unsupported sample codec " + codec);
                    };
            int frames = w.pcm().length / w.channels();
            long start = u(s, "loop_start", 0), end = u(s, "loop_end", 0);
            if (s.has("loop_start") != s.has("loop_end")
                    || (s.has("loop_start") && (start >= end || end > frames)))
                throw bad("invalid decoded loop");
            ByteBuffer raw = ByteBuffer.allocate(w.pcm().length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (short v : w.pcm()) raw.putShort(v);
            byte[] payload = id == 0 ? raw.array() : ima(w.pcm(), w.channels());
            encoded.add(new Encoded(s, w, id, payload, offset));
            offset = Math.addExact(offset, payload.length);
            pcmBytes = Math.addExact(pcmBytes, w.pcm().length * 2L);
        }
        validateMusic(instruments, events, encoded, tempo, duration, loop, tracks, music);
        ByteBuffer out = ByteBuffer.allocate(offset).order(ByteOrder.LITTLE_ENDIAN);
        out.put((music ? "MBNK" : "SBNK").getBytes(StandardCharsets.US_ASCII))
                .putShort((short) 1)
                .putShort((short) 0);
        out.putInt(samples.size())
                .putInt(instruments.size())
                .putInt(events.size())
                .putInt(960)
                .putInt((int) tempo)
                .putInt((int) duration)
                .putInt((int) loop)
                .putInt(tracks)
                .putInt(nameBytes.length)
                .putInt(0)
                .put(nameBytes);
        for (Encoded s : encoded) {
            JsonNode x = s.node;
            int c = s.wave.channels();
            out.put((byte) s.codec)
                    .put((byte) c)
                    .putShort((short) (x.has("loop_start") ? 1 : 0))
                    .putInt(s.wave.rate())
                    .putInt(s.wave.pcm().length / c)
                    .putInt((int) u(x, "loop_start", 0))
                    .putInt((int) u(x, "loop_end", 0))
                    .putInt(s.offset)
                    .putInt(s.data.length)
                    .putShort((short) (s.codec == 1 ? 256 * c : 0))
                    .putShort((short) (s.codec == 1 ? 505 : 0));
            out.put((byte) i(x, "default_volume", 255, 0, 255))
                    .put((byte) i(x, "default_pan", 128, 0, 255))
                    .putShort((short) 0);
            JsonNode pitchNode = x.get("default_pitch");
            double pitch =
                    pitchNode == null
                            ? 1.0
                            : pitchNode.isNumber() ? pitchNode.doubleValue() : Double.NaN;
            if (!Double.isFinite(pitch) || pitch < 1.0 / 65536.0 || pitch > 4294967295.0 / 65536.0)
                throw bad("invalid default_pitch");
            out.putInt((int) Math.round(pitch * 65536.0));
        }
        for (JsonNode x : instruments) {
            int at = out.position();
            out.putShort((short) i(x, "id", 0, 0, 65535))
                    .putShort((short) i(x, "sample", 0, 0, 65535))
                    .put((byte) i(x, "low", 0, 0, 127))
                    .put((byte) i(x, "high", 127, 0, 127))
                    .put((byte) i(x, "root", 60, 0, 127))
                    .put((byte) (flag(x, "looping", false) ? 1 : 0))
                    .putShort((short) i(x, "tuning_cents", 0, -32768, 32767))
                    .put((byte) i(x, "pan", 128, 0, 255))
                    .put((byte) i(x, "gain", 255, 0, 255));
            out.putInt((int) micros(x, "attack_ms"))
                    .putInt((int) micros(x, "decay_ms"))
                    .putShort((short) i(x, "sustain", 65535, 0, 65535))
                    .putShort((short) 0)
                    .putInt((int) micros(x, "release_ms"))
                    .putInt(i(x, "vibrato_millihz", 0, 0, 100000))
                    .putShort((short) i(x, "vibrato_cents", 0, 0, 2400))
                    .putShort((short) i(x, "tremolo_depth", 0, 0, 65535))
                    .putInt(i(x, "tremolo_millihz", 0, 0, 100000))
                    .putShort((short) i(x, "send", 0, 0, 65535))
                    .put((byte) i(x, "curve", 1, 0, 1));
            out.position(at + 64);
        }
        for (JsonNode e : events)
            out.putInt((int) u(e, "tick", 0))
                    .put((byte) i(e, "kind", 0, 1, 10))
                    .put((byte) i(e, "track", 0, 0, tracks - 1))
                    .putShort((short) i(e, "flags", 0, 0, 1))
                    .putInt((int) u(e, "a", 0))
                    .putInt((int) u(e, "b", 0))
                    .putInt(i(e, "c", 0, Integer.MIN_VALUE, Integer.MAX_VALUE))
                    .putInt(i(e, "d", 0, Integer.MIN_VALUE, Integer.MAX_VALUE))
                    .putInt((int) u(e, "duration_frames", 0))
                    .putInt(i(e, "curve", 0, 0, 1));
        for (Encoded s : encoded) out.put(s.data);
        return new Result(
                out.array(),
                Math.toIntExact(Math.addExact(metadata, pcmBytes)),
                pcmBytes,
                List.copyOf(sources));
    }

    private static byte[] read(Path file, Map<Path, byte[]> snapshot) throws IOException {

        byte[] bytes = snapshot.get(file.toAbsolutePath().normalize());
        if (bytes == null) throw bad("source absent from packing snapshot: " + file);
        return bytes;
    }

    private static void validateMusic(
            List<JsonNode> instruments,
            List<JsonNode> events,
            List<Encoded> samples,
            long tempo,
            long duration,
            long loop,
            int tracks,
            boolean music) {
        if (!music) return;
        for (int j = 0; j < instruments.size(); j++) {
            JsonNode x = instruments.get(j);
            int id = i(x, "id", 0, 0, 65535),
                    low = i(x, "low", 0, 0, 127),
                    high = i(x, "high", 127, 0, 127),
                    sample = i(x, "sample", 0, 0, 65535);
            i(x, "root", 60, 0, 127);
            if (low > high
                    || sample >= samples.size()
                    || (flag(x, "looping", false) && !samples.get(sample).node.has("loop_start")))
                throw bad("invalid instrument sample/zone/loop");
            for (int k = 0; k < j; k++) {
                JsonNode p = instruments.get(k);
                if (i(p, "id", 0, 0, 65535) == id
                        && i(p, "low", 0, 0, 127) <= high
                        && low <= i(p, "high", 127, 0, 127))
                    throw bad("overlapping instrument zones");
            }
        }
        long tick = 0, currentTempo = tempo;
        BigInteger time = BigInteger.ZERO, loopTime = null, den = BigInteger.valueOf(960_000_000L);
        List<BigInteger> times = new ArrayList<>();
        long[] selected = new long[tracks];
        Arrays.fill(selected, 0xffff_ffffL);
        for (JsonNode e : events) {
            long next = u(e, "tick", 0);
            int kind = i(e, "kind", 0, 1, 10), track = i(e, "track", 0, 0, tracks - 1);
            if (next < tick || next > duration) throw bad("event ordering/range");
            if (loop != 0xffff_ffffL && loop >= tick && loop <= next && loopTime == null)
                loopTime = time.add(delta(loop - tick, currentTempo));
            time = time.add(delta(next - tick, currentTempo));
            tick = next;
            times.add(time);
            long a = u(e, "a", 0), b = u(e, "b", 0);
            int c = i(e, "c", 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
            i(e, "flags", 0, 0, 1);
            i(e, "curve", 0, 0, 1);
            switch (kind) {
                case 1 -> {
                    i(e, "c", 0, 0, 127);
                    i(e, "d", 0, 0, 255);
                    long id = b == 0xffff_ffffL ? selected[track] : b;
                    boolean found = false;
                    for (JsonNode x : instruments)
                        if (i(x, "id", 0, 0, 65535) == id
                                && i(x, "low", 0, 0, 127) <= c
                                && c <= i(x, "high", 127, 0, 127)) found = true;
                    if (!found) throw bad("note has no local instrument zone");
                }
                case 3 -> {
                    if (a == 0) throw bad("zero tempo");
                    currentTempo = a;
                }
                case 4, 9 -> i(e, "c", 0, 0, 65535);
                case 5 -> i(e, "c", 0, 0, 255);
                case 6 -> i(e, "c", 0, -9600, 9600);
                case 7, 8 -> {
                    if (a > 100000 || c < 0 || c > (kind == 7 ? 2400 : 65535))
                        throw bad("invalid modulation");
                }
                case 10 -> {
                    boolean found = false;
                    for (JsonNode x : instruments) if (i(x, "id", 0, 0, 65535) == a) found = true;
                    if (!found) throw bad("instrument selection");
                    selected[track] = a;
                }
                default -> {}
            }
        }
        if (loop != 0xffff_ffffL && loop >= tick && loopTime == null)
            loopTime = time.add(delta(loop - tick, currentTempo));
        BigInteger end = time.add(delta(duration - tick, currentTempo));
        if (end.compareTo(den) < 0
                || (loopTime != null && end.subtract(loopTime).compareTo(den) < 0))
            throw bad("song/loop shorter than output frame");
        density(times, den);
        BigInteger begin = loopTime == null ? BigInteger.ZERO : loopTime,
                length = end.subtract(begin);
        List<BigInteger> circular = new ArrayList<>();
        for (BigInteger t : times) if (t.compareTo(begin) >= 0) circular.add(t);
        List<BigInteger> seam =
                new ArrayList<>(
                        circular.subList(Math.max(0, circular.size() - 64), circular.size()));
        for (BigInteger t : circular.subList(0, Math.min(65, circular.size())))
            seam.add(t.add(length));
        density(seam, den);
    }

    private static BigInteger delta(long ticks, long tempo) {
        return BigInteger.valueOf(ticks)
                .multiply(BigInteger.valueOf(tempo))
                .multiply(BigInteger.valueOf(48000));
    }

    private static void density(List<BigInteger> times, BigInteger den) {
        for (int j = 64; j < times.size(); j++)
            if (times.get(j).subtract(times.get(j - 64)).compareTo(den) < 0)
                throw bad("more than 64 events per output frame");
    }

    private static int decode(int[] state, int code) {
        int step = STEP[state[1]], difference = step >> 3;
        if ((code & 1) != 0) difference += step >> 2;
        if ((code & 2) != 0) difference += step >> 1;
        if ((code & 4) != 0) difference += step;
        state[0] =
                Math.max(
                        -32768,
                        Math.min(32767, state[0] + ((code & 8) != 0 ? -difference : difference)));
        state[1] = Math.max(0, Math.min(88, state[1] + INDEX[code & 7]));
        return state[0];
    }

    private static int code(int sample, int[] state) {
        int difference = sample - state[0], value = difference < 0 ? 8 : 0;
        difference = Math.abs(difference);
        int step = STEP[state[1]];
        for (int bit = 4; bit > 0; bit >>= 1) {
            if (difference >= step) {
                value |= bit;
                difference -= step;
            }
            step >>= 1;
        }
        decode(state, value);
        return value;
    }

    static byte[] ima(short[] pcm, int channels) {
        int frames = pcm.length / channels, blocks = (frames + 504) / 505, align = 256 * channels;
        byte[] out = new byte[blocks * align];
        ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        for (int block = 0; block < blocks; block++) {
            int start = block * 505, count = Math.min(505, frames - start);
            int[][] states = new int[channels][2];
            int[][] codes = new int[channels][504];
            for (int c = 0; c < channels; c++) {
                int[] state = states[c];
                state[0] = pcm[start * channels + c];
                long total = 0;
                int ns = Math.min(count - 1, 32);
                for (int j = 0; j < ns; j++)
                    total +=
                            Math.abs(
                                    (int) pcm[(start + j + 1) * channels + c]
                                            - pcm[(start + j) * channels + c]);
                long mean = ns == 0 ? 0 : total / ns;
                while (state[1] < 88 && STEP[state[1]] < mean) state[1]++;
                b.putShort((short) state[0]).put((byte) state[1]).put((byte) 0);
                for (int j = 0; j < 504; j++) {
                    if (j + 1 < count)
                        codes[c][j] = code(pcm[(start + j + 1) * channels + c], state);
                    else {
                        codes[c][j] = 0;
                        decode(state, 0);
                    }
                }
            }
            for (int group = 0; group < 63; group++)
                for (int c = 0; c < channels; c++)
                    for (int j = 0; j < 4; j++)
                        b.put(
                                (byte)
                                        (codes[c][group * 8 + j * 2]
                                                | codes[c][group * 8 + j * 2 + 1] << 4));
        }
        return out;
    }
}
