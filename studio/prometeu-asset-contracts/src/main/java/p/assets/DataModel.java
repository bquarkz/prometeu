package p.assets;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Scalar fields exposed by a language for standalone ROM authoring. */
public record DataModel(String name, List<Field> fields) {
    public DataModel {
        fields = List.copyOf(fields);
    }

    public enum Kind {
        INTEGER,
        STRING
    }

    public record Field(String name, Kind kind, Integer defaultInteger) {
        public Object initial() {
            return kind == Kind.STRING ? "" : defaultInteger == null ? 0 : defaultInteger;
        }
    }

    public Map<String, Object> initialValues() {
        var result = new LinkedHashMap<String, Object>();
        for (var field : fields) result.put(field.name(), field.initial());
        return result;
    }

    public void validate(Map<String, Object> values) {
        if (values.size() != fields.size())
            throw new IllegalArgumentException("Fields differ from " + name);
        for (var field : fields) {
            var value = values.get(field.name());
            if (field.kind() == Kind.STRING
                    ? !(value instanceof String)
                    : !(value instanceof Integer))
                throw new IllegalArgumentException(
                        "Invalid value for " + name + "." + field.name());
        }
    }
}
