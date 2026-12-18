package p.studio.api.assets;

import java.nio.file.Path;
import java.util.List;

public interface WavLibrary {
    record Entry(String id, String path) {}

    /** Peaks are interleaved by bin and channel, with a minimum and maximum for each. */
    record Waveform(int rate, int channels, int frames, short[] peaks) {}

    record Preview(Waveform waveform, long sourceBytes) {}

    List<String> ids();

    List<Entry> entries(List<String> ids);

    Entry importWav(Path file);

    Preview preview(String id);

    default Waveform waveform(String id) {
        return preview(id).waveform();
    }

    Preview reimportPreview(String id);

    default Waveform reimport(String id) {
        return reimportPreview(id).waveform();
    }

    Audition openAudition(String id);

    Preview bankLocalPreview(String projectPath);

    Audition bankLocalAudition(String projectPath);

    interface Audition extends AutoCloseable {
        void play(int frame, boolean repeat);

        void pause();

        int frame();

        boolean running();

        @Override
        void close();
    }
}
