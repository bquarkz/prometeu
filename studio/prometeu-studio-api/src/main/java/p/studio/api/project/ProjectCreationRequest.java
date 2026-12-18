package p.studio.api.project;

import java.nio.file.Path;

public record ProjectCreationRequest(
        String projectName,
        Path parentLocation,
        String languageId,
        int stdlib,
        ProjectTarget target,
        String sourceRoot,
        int indentationWidth,
        String runtimePath,
        String identityPhrase) {
    public ProjectCreationRequest(
            String projectName,
            Path parentLocation,
            String languageId,
            int stdlib,
            ProjectTarget target,
            String sourceRoot,
            int indentationWidth,
            String runtimePath) {
        this(
                projectName,
                parentLocation,
                languageId,
                stdlib,
                target,
                sourceRoot,
                indentationWidth,
                runtimePath,
                null);
    }
}
