package p.studio.api.assets.animation;

import java.util.*;
import p.animation.*;
import p.studio.api.assets.AssetReference;
import p.studio.api.automation.CanonicalCapture;
import p.studio.api.project.ProjectReference;

public interface AnimationService {
    enum Operation {
        LIST,
        GET,
        VALIDATE,
        PREVIEW,
        SAVE,
        DELETE,
        PREPARE_REBIND,
        APPLY_REBIND
    }

    record Request(
            Operation operation,
            ProjectReference project,
            UUID assetUuid,
            String animatorId,
            String clipName,
            Long elapsedTicks,
            Integer paletteId,
            String expectedRevision,
            AnimationDocument document,
            String proposalHash,
            String expectedBankRevision) {
        public Request {
            Objects.requireNonNull(operation);
            Objects.requireNonNull(project);
        }

        public static Request get(ProjectReference project, UUID bank) {
            return new Request(
                    Operation.GET, project, bank, null, null, null, null, null, null, null, null);
        }

        public static Request save(
                ProjectReference project, UUID bank, String revision, AnimationDocument document) {
            return new Request(
                    Operation.SAVE,
                    project,
                    bank,
                    null,
                    null,
                    null,
                    null,
                    revision,
                    document,
                    null,
                    null);
        }
    }

    record View(
            UUID assetUuid,
            String revision,
            String json,
            AnimationDocument document,
            List<AnimationDocument.Binding> availableBindings,
            String bankRevision,
            List<AnimationDiagnostic> diagnostics) {
        public View {
            availableBindings = List.copyOf(availableBindings);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    record Preview(
            UUID assetUuid,
            String documentRevision,
            AnimationTimeline.Observation observation,
            long elapsedTicks,
            int paletteId,
            CanonicalCapture image) {}

    record Response(
            View view,
            List<View> definitions,
            Preview preview,
            AnimationRebind.Proposal proposal,
            List<AnimationDiagnostic> diagnostics) {
        public Response {
            definitions = List.copyOf(definitions);
            diagnostics = List.copyOf(diagnostics);
        }

        public static Response of(View view) {
            return new Response(view, List.of(), null, null, view.diagnostics());
        }
    }

    Response execute(Request request);

    default Response getForAsset(ProjectReference project, AssetReference reference) {
        if (!reference.isAssetUuidReference())
            throw new IllegalArgumentException("Animation bank requires a registered asset UUID");
        return execute(Request.get(project, UUID.fromString(reference.rawValue())));
    }
}
