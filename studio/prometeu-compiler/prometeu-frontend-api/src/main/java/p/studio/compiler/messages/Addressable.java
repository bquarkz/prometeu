package p.studio.compiler.messages;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record Addressable(
        String address,
        int assetId,
        String romModel,
        Map<String, Object> romValues,
        Map<String, Object> authoring,
        String bankFamily,
        boolean visibleToSource,
        Map<String, Integer> integerMembers,
        Map<String, Integer> stableMembers,
        String legacyAddress) {
    public Addressable(
            String address,
            int assetId,
            String romModel,
            Map<String, Object> romValues,
            Map<String, Object> authoring,
            String bankFamily,
            boolean visibleToSource,
            Map<String, Integer> integerMembers,
            Map<String, Integer> stableMembers) {
        this(
                address,
                assetId,
                romModel,
                romValues,
                authoring,
                bankFamily,
                visibleToSource,
                integerMembers,
                stableMembers,
                null);
    }

    public List<String> sourceAddresses() {
        return legacyAddress == null ? List.of(address) : List.of(address, legacyAddress);
    }

    public Addressable(
            String address,
            int assetId,
            String romModel,
            Map<String, Object> romValues,
            Map<String, Object> authoring,
            String bankFamily,
            boolean visibleToSource,
            Map<String, Integer> integerMembers) {
        this(
                address,
                assetId,
                romModel,
                romValues,
                authoring,
                bankFamily,
                visibleToSource,
                integerMembers,
                Map.of());
    }

    public Addressable(
            String address,
            int assetId,
            String romModel,
            Map<String, Object> romValues,
            Map<String, Object> authoring,
            String bankFamily,
            boolean visibleToSource) {
        this(
                address,
                assetId,
                romModel,
                romValues,
                authoring,
                bankFamily,
                visibleToSource,
                Map.of());
    }

    public Addressable(
            String address,
            int assetId,
            String romModel,
            Map<String, Object> romValues,
            Map<String, Object> authoring,
            String bankFamily) {
        this(address, assetId, romModel, romValues, authoring, bankFamily, true);
    }

    public Addressable(
            String address,
            int assetId,
            String romModel,
            Map<String, Object> romValues,
            Map<String, Object> authoring) {
        this(address, assetId, romModel, romValues, authoring, null);
    }

    public Addressable(
            String address, int assetId, String romModel, Map<String, Object> romValues) {
        this(address, assetId, romModel, romValues, Map.of());
    }

    public Addressable(String address, int assetId) {
        this(address, assetId, null, Map.of());
    }

    public Addressable {
        romValues = Collections.unmodifiableMap(new LinkedHashMap<>(romValues));
        authoring = Map.copyOf(authoring);
        integerMembers = Map.copyOf(integerMembers);
        stableMembers = Map.copyOf(stableMembers);
        address = normalize(address);
    }

    private static String normalize(final String address) {
        if (address == null) {
            return "";
        }
        return address.trim();
    }
}
