package p.studio.lsp.messages;

import java.util.List;

public record BaselineFoldingRanges(List<BaselineFoldingRange> ranges) {
    public BaselineFoldingRanges {
        ranges = ranges == null ? List.of() : List.copyOf(ranges);
    }

    public static BaselineFoldingRanges empty() {
        return new BaselineFoldingRanges(List.of());
    }
}
