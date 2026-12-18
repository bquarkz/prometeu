package p.packer.messages;

import java.util.Map;

/** Consumer-qualified capacity facts, never inferred from a version family. */
public record PackCapacityContract(
        String profileId, String executableSha256, Map<String, Integer> limits) {
    public PackCapacityContract {
        if (profileId == null
                || profileId.isBlank()
                || executableSha256 == null
                || !executableSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Qualified profile identity required");
        limits = Map.copyOf(limits);
        if (limits.isEmpty() || limits.values().stream().anyMatch(n -> n < 1))
            throw new IllegalArgumentException("Positive qualified capacities required");
    }
}
