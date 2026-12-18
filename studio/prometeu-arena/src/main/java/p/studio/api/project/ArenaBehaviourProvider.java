package p.studio.api.project;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;

/** Read-only description of authorable behaviours supplied by the project's language. */
public interface ArenaBehaviourProvider {
    String language();

    Map<String, Schema> discover(Path project, int stdlib, String target);

    default Map<String, Schema> discover(
            Path project, int stdlib, String target, List<Path> dependencies) {
        return discover(project, stdlib, target);
    }

    default Map<String, Schema> discover(
            Path project,
            int stdlib,
            String target,
            List<Path> dependencies,
            Map<Path, List<Path>> sourceRoots) {
        return discover(project, stdlib, target, dependencies);
    }

    /** Selects a schema provider at an entry point that already knows the effective language. */
    static ArenaBehaviourProvider forLanguage(String languageId) {
        for (var provider : ServiceLoader.load(ArenaBehaviourProvider.class)) {
            if (provider.language().equalsIgnoreCase(languageId)) return provider;
        }
        return new ArenaBehaviourProvider() {
            @Override
            public String language() {
                return languageId;
            }

            @Override
            public Map<String, Schema> discover(Path project, int stdlib, String target) {
                return Map.of();
            }
        };
    }

    enum Domain {
        ARENA,
        UI
    }

    record Schema(
            String model,
            Map<String, EditorScene.IntegerField> fields,
            Map<String, EditorScene.BehaviourReferenceField> references,
            String documentation,
            String module,
            Domain domain,
            Map<String, EditorScene.Vector2Field> vectors) {
        public Schema(
                String model,
                Map<String, EditorScene.IntegerField> fields,
                Map<String, EditorScene.BehaviourReferenceField> references,
                String documentation,
                String module,
                Domain domain) {
            this(model, fields, references, documentation, module, domain, Map.of());
        }

        public Schema(
                String model,
                Map<String, EditorScene.IntegerField> fields,
                Map<String, EditorScene.BehaviourReferenceField> references,
                String documentation,
                String module) {
            this(model, fields, references, documentation, module, Domain.ARENA);
        }

        public Schema(
                String model,
                Map<String, EditorScene.IntegerField> fields,
                Map<String, EditorScene.BehaviourReferenceField> references,
                String documentation) {
            this(model, fields, references, documentation, null);
        }

        public Schema(
                String model, Map<String, EditorScene.IntegerField> fields, String documentation) {
            this(model, fields, Map.of(), documentation);
        }

        public Schema(String model, Map<String, EditorScene.IntegerField> fields) {
            this(model, fields, "");
        }

        public Schema {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
            references = Collections.unmodifiableMap(new LinkedHashMap<>(references));
            vectors = Collections.unmodifiableMap(new LinkedHashMap<>(vectors));
            Objects.requireNonNull(domain);
        }
    }
}
