package p.studio.api.assets;

import java.util.List;

public record AssetConfigurationField(
        String key,
        String label,
        String fieldType,
        String value,
        boolean required,
        List<String> options) {
    public AssetConfigurationField {
        options = List.copyOf(options);
    }
}
