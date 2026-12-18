package p.studio.api.assets;

import java.util.List;

/** An editable sequence of ordered image layers in whole-image coordinates. */
public record ImageComposition(
        int width, int height, List<String> palette, int transparentIndex, List<Frame> frames) {
    public ImageComposition {
        palette = List.copyOf(palette);
        frames = List.copyOf(frames);
    }

    /** A source identity and revision can be used to detect changes before confirmation. */
    public record Layer(
            String sourceId, String sourceRevision, int x, int y, ImageLibrary.Bitmap bitmap) {}

    public record Frame(int durationMs, List<Layer> layers) {
        public Frame {
            layers = List.copyOf(layers);
        }
    }
}
