package p.studio.api.project;

import java.util.List;

public interface ProjectLanguageCatalog {
    List<ProjectLanguageTemplate> listLanguageTemplates();

    default ProjectLanguageTemplate defaultTemplate() {
        return listLanguageTemplates().stream()
                .findFirst()
                .orElseThrow(
                        () -> new IllegalStateException("no frontend languages are registered"));
    }
}
