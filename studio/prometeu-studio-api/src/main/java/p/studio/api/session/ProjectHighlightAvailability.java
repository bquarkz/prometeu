package p.studio.api.session;

import java.util.List;
import java.util.Map;

/** Completeness of the sources used to build a project analysis view. */
public record ProjectHighlightAvailability(
        boolean projectComplete,
        Map<String, Boolean> familyComplete,
        List<String> missingSources,
        boolean sourceInventoryComplete) {
    public ProjectHighlightAvailability(
            boolean projectComplete,
            Map<String, Boolean> familyComplete,
            List<String> missingSources) {
        this(
                projectComplete,
                familyComplete,
                missingSources,
                projectComplete
                        && familyComplete.values().stream().allMatch(Boolean::booleanValue)
                        && missingSources.isEmpty());
    }

    public ProjectHighlightAvailability {
        familyComplete = Map.copyOf(familyComplete);
        missingSources = List.copyOf(missingSources);
    }

    public boolean complete() {
        return projectComplete
                && familyComplete.values().stream().allMatch(Boolean::booleanValue)
                && missingSources.isEmpty();
    }
}
