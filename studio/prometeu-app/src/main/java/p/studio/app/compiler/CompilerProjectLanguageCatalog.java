package p.studio.app.compiler;

import java.util.Comparator;
import java.util.List;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.project.ProjectLanguageTemplate;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendSpec;

public final class CompilerProjectLanguageCatalog implements ProjectLanguageCatalog {
    @Override
    public List<ProjectLanguageTemplate> listLanguageTemplates() {
        return FrontendRegistryService.listProviders().stream()
                .map(provider -> toTemplate(provider.specification()))
                .sorted(
                        Comparator.comparing(
                                ProjectLanguageTemplate::languageId, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private ProjectLanguageTemplate toTemplate(FrontendSpec spec) {
        final List<String> roots =
                spec.getSourceRoots().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        final List<ProjectLanguageTemplate.StdlibOption> options =
                spec.getStdlibVersions().stream()
                        .map(value ->
                                new ProjectLanguageTemplate.StdlibOption(
                                        value.version(),
                                        ProjectLanguageTemplate.Stability.valueOf(
                                                value.type().name())))
                        .sorted(
                                Comparator.comparingInt(
                                        ProjectLanguageTemplate.StdlibOption::version))
                        .toList();
        final ProjectLanguageTemplate.StdlibOption defaultOption =
                options.stream()
                        .filter(value ->
                                value.stability() == ProjectLanguageTemplate.Stability.DEFAULT)
                        .findFirst()
                        .orElseGet(() ->
                                options.isEmpty()
                                        ? new ProjectLanguageTemplate.StdlibOption(
                                                1, ProjectLanguageTemplate.Stability.DEFAULT)
                                        : options.getFirst());
        return new ProjectLanguageTemplate(
                spec.getLanguageId(),
                options,
                defaultOption,
                roots,
                roots.isEmpty() ? "src" : roots.getFirst());
    }
}
