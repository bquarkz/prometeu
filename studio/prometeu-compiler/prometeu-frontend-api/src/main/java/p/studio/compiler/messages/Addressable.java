package p.studio.compiler.messages;

public record Addressable(
        String address,
        int assetId,
        String romModel,
        java.util.Map<String, Object> romValues,
        java.util.Map<String, Object> authoring,
        String bankFamily,
        boolean visibleToSource, java.util.Map<String, Integer> integerMembers, java.util.Map<String, Integer> stableMembers,
        String legacyAddress) {
    public Addressable(String address, int assetId, String romModel, java.util.Map<String, Object> romValues,
                       java.util.Map<String, Object> authoring, String bankFamily, boolean visibleToSource,
                       java.util.Map<String, Integer> integerMembers, java.util.Map<String, Integer> stableMembers) {
        this(address, assetId, romModel, romValues, authoring, bankFamily, visibleToSource, integerMembers, stableMembers, null);
    }

    public java.util.List<String> sourceAddresses() {
        return legacyAddress == null ? java.util.List.of(address) : java.util.List.of(address, legacyAddress);
    }

    public Addressable(String address, int assetId, String romModel, java.util.Map<String, Object> romValues,
                       java.util.Map<String, Object> authoring, String bankFamily, boolean visibleToSource,
                       java.util.Map<String, Integer> integerMembers) {
        this(address, assetId, romModel, romValues, authoring, bankFamily, visibleToSource, integerMembers, java.util.Map.of());
    }
    public Addressable(String address, int assetId, String romModel, java.util.Map<String, Object> romValues,
                       java.util.Map<String, Object> authoring, String bankFamily, boolean visibleToSource) {
        this(address, assetId, romModel, romValues, authoring, bankFamily, visibleToSource, java.util.Map.of());
    }
    public Addressable(String address, int assetId, String romModel, java.util.Map<String, Object> romValues,
                       java.util.Map<String, Object> authoring, String bankFamily) {
        this(address, assetId, romModel, romValues, authoring, bankFamily, true);
    }

    public Addressable(String address, int assetId, String romModel, java.util.Map<String,Object> romValues,
                       java.util.Map<String,Object> authoring) {
        this(address, assetId, romModel, romValues, authoring, null);
    }

    public Addressable(String address, int assetId, String romModel, java.util.Map<String, Object> romValues) {
        this(address, assetId, romModel, romValues, java.util.Map.of());
    }

    public Addressable(String address, int assetId) {
        this(address, assetId, null, java.util.Map.of());
    }

    public Addressable {
        romValues = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(romValues));
        authoring = java.util.Map.copyOf(authoring);
        integerMembers = java.util.Map.copyOf(integerMembers);
        stableMembers = java.util.Map.copyOf(stableMembers);
        address = normalize(address);
    }

    private static String normalize(final String address) {
        if (address == null) {
            return "";
        }
        return address.trim();
    }
}
