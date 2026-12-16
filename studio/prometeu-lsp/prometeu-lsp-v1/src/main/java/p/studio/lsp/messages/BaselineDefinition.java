package p.studio.lsp.messages;

import java.util.List;

public record BaselineDefinition(
        List<BaselineDefinitionLocation> locations) {

    public BaselineDefinition {
        locations = locations == null ? List.of() : List.copyOf(locations);
    }

    public static BaselineDefinition empty() {
        return new BaselineDefinition(List.of());
    }
}
