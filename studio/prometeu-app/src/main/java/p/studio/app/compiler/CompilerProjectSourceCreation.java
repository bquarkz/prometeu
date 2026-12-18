package p.studio.app.compiler;

import java.util.List;
import java.util.Optional;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendSourceTemplate;

public final class CompilerProjectSourceCreation implements ProjectSourceCreation {
    private final List<FrontendSourceTemplate> templates;
    private final List<Kind> kinds;

    private CompilerProjectSourceCreation(List<FrontendSourceTemplate> templates) {
        this.templates = List.copyOf(templates);
        if (this.templates.stream().map(FrontendSourceTemplate::id).distinct().count()
                != this.templates.size()) {
            throw new IllegalArgumentException("Duplicate frontend source template identifier");
        }
        kinds =
                this.templates.stream()
                        .map(template ->
                                new Kind(
                                        template.id(),
                                        template.label(),
                                        template.suggestedBasename(),
                                        template.extension(),
                                        template.fixedBasename()))
                        .toList();
    }

    public static Optional<ProjectSourceCreation> forProject(ProjectReference project) {
        return FrontendRegistryService.getFrontendSpec(project.languageId())
                .map(spec -> spec.getSourceTemplates())
                .filter(templates -> !templates.isEmpty())
                .map(CompilerProjectSourceCreation::new);
    }

    @Override
    public List<Kind> kinds() {
        return kinds;
    }

    @Override
    public String render(String kindId, String basename) {
        return templates.stream()
                .filter(template -> template.id().equals(kindId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown source template"))
                .render(basename);
    }
}
