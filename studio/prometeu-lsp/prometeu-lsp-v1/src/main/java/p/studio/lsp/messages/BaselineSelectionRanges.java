package p.studio.lsp.messages;

import java.util.List;

public record BaselineSelectionRanges(List<BaselineSelectionRange> ranges) {
    public BaselineSelectionRanges {
        ranges = ranges == null ? List.of() : List.copyOf(ranges);
    }

    public static BaselineSelectionRanges empty() {
        return new BaselineSelectionRanges(List.of());
    }
}
