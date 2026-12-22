package p.studio.api.session;

import java.util.Optional;
import p.studio.api.execution.ExecutionSession;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectPrefabLibrary;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ScenePlayComposition;

public interface ProjectSession extends AutoCloseable {
    ProjectReference projectReference();

    ProjectLocalStudioState projectLocalStudioState();

    ProjectLocalStudioSetup projectLocalStudioSetup();

    ExecutionSession executionSession();

    default java.util.List<p.studio.api.project.EditorScene> listScenes() {
        return java.util.List.of();
    }

    default p.studio.api.project.EditorScene createScene(String name) {
        throw new UnsupportedOperationException();
    }

    /** Returns the saved Play composition, if the project explicitly configured one. */
    Optional<ScenePlayComposition> configuredScenePlay();

    void saveScenePlay(ScenePlayComposition composition);

    ProjectPrefabLibrary prefabs();

    p.studio.api.automation.AutomationSession automation();

    /** Operations that inspect and update asset references in source files. */
    default p.studio.api.assets.AssetSourceOperations assetSources() {
        return p.studio.api.assets.AssetSourceOperations.unavailable();
    }

    /** Optional coherent source context for structural highlighting. */
    default Optional<ProjectHighlightContext> highlightContext() {
        return Optional.empty();
    }

    default Optional<ProjectDocuments> documents() {
        return Optional.empty();
    }

    default Optional<ProjectFiles> files() {
        return Optional.empty();
    }

    default Optional<ProjectSolution> solution() {
        return Optional.empty();
    }

    default Optional<ProjectSourceReader> sourceReader() {
        return Optional.empty();
    }

    default Optional<ProjectSourceCreation> sourceCreation() {
        return Optional.empty();
    }

    default Optional<ProjectBundledSources> bundledSources() {
        return Optional.empty();
    }

    default java.util.Optional<p.studio.api.automation.EvidenceTools> evidenceTools() {
        return java.util.Optional.empty();
    }

    default java.util.Optional<p.studio.api.automation.GuestTestTools> guestTestTools() {
        return java.util.Optional.empty();
    }

    default java.util.Optional<p.studio.api.assets.AssetAuthoringService> assetAuthoring() {
        return java.util.Optional.empty();
    }

    default p.studio.api.diagnostic.DiagnosticSources diagnosticSources() {
        return p.studio.api.diagnostic.DiagnosticSources.unavailable();
    }

    default Optional<p.studio.api.assets.WavLibrary> waves() {
        return Optional.empty();
    }

    default Optional<p.studio.api.assets.ImageLibrary> images() {
        return Optional.empty();
    }

    default Optional<p.studio.api.assets.ImageDrafts> imageDrafts() {
        return Optional.empty();
    }

    default Optional<p.studio.api.assets.SoundBanks> soundBanks() {
        return Optional.empty();
    }

    default Optional<p.studio.api.assets.ProjectData> data() {
        return Optional.empty();
    }

    default Optional<p.studio.api.assets.GlyphBanks> glyphBanks() {
        return Optional.empty();
    }

    void replaceProjectLocalStudioState(ProjectLocalStudioState state);

    void saveProjectLocalStudioState();

    @Override
    void close();
}
