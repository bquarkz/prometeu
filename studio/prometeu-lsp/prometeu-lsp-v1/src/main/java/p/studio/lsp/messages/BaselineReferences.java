package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineReferences(
        List<BaselineDefinitionLocation> locations) {

    public BaselineReferences {
        locations = List.copyOf(Objects.requireNonNull(locations, "locations"));
    }

    public static BaselineReferences empty() {
        return new BaselineReferences(List.of());
    }
}
