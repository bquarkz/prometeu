package p.assets;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public enum AssetNamespace {
    ROM("rom", "data"),
    GLYPH_BANK("glyph_bank", "glyph"),
    // Matches Studio's editorial family; the runtime output is TILEMAP/TMAP.
    SCENE_BANK("scene_bank"),
    SOUND_BANK("sound_bank", "sfx"),
    MUSIC_BANK("music_bank"),
    UNKNOWN("unknown");

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_]++(?:-[A-Za-z0-9_]++)*+");
    private final String manifestType;

    private final String namespace;

    AssetNamespace(String manifestType) {
        this(manifestType, "");
    }

    AssetNamespace(String manifestType, String namespace) {
        this.namespace = namespace;
        this.manifestType = manifestType;
    }

    public String addressPrefix() {
        return namespace.isEmpty() ? "assets." : "assets." + namespace + ".";
    }

    private String relativeName(String dotted) {
        if (!namespace.isEmpty() && dotted.startsWith(namespace + "."))
            return dotted.substring(namespace.length() + 1);
        if (this == GLYPH_BANK && dotted.startsWith("glyphs."))
            return dotted.substring("glyphs.".length());
        return dotted;
    }

    public String address(String relativeRoot) {
        String dotted = relativeRoot.replace('\\', '.').replace('/', '.');
        return addressPrefix() + relativeName(dotted);
    }

    /** Unqualified spelling from projects authored before family namespaces were introduced. */
    public String legacyAddress(String relativeRoot) {
        String dotted = relativeRoot.replace('\\', '.').replace('/', '.');
        String legacy = "assets." + dotted;
        return reservedFamily(dotted) || address(relativeRoot).equals(legacy) ? null : legacy;
    }

    /** Bank folders that can project the same public name in existing projects. */
    public List<String> candidateRoots(String relativeRoot) {
        String name =
                relativeName(relativeRoot.replace('\\', '.').replace('/', '.')).replace('.', '/');
        return this == GLYPH_BANK
                ? List.of(name, "glyph/" + name, "glyphs/" + name)
                : List.of(name, namespace + "/" + name);
    }

    /** A published address cannot also be a namespace for another terminal. */
    public static boolean overlaps(String first, String second) {
        return first.equals(second)
                || first.startsWith(second + ".")
                || second.startsWith(first + ".");
    }

    private static boolean reservedFamily(String dotted) {
        for (var family : values()) {
            if (!family.namespace.isEmpty()
                    && (dotted.equals(family.namespace)
                            || dotted.startsWith(family.namespace + "."))) return true;
        }
        return false;
    }

    /**
     * Physical destination for a new authored asset. Accepts a developer path or its qualified
     * address.
     */
    public String authoringFolder(String input) {
        String name = input.strip();
        if (name.startsWith("assets.")) {
            String qualified = name.substring("assets.".length());
            if (reservedFamily(qualified) && !name.startsWith(addressPrefix()))
                throw new IllegalArgumentException("Expected " + addressPrefix() + "<name>");
            name = qualified;
        }
        name = relativeName(name);
        for (String segment : name.split("\\.", -1)) {
            if (!SEGMENT.matcher(segment).matches())
                throw new IllegalArgumentException("Invalid asset name: " + input);
        }
        String folder = this == GLYPH_BANK ? "glyphs" : namespace;
        return folder + "/" + name.replace('.', '/');
    }

    public static AssetNamespace fromManifestType(String manifestType) {
        if (manifestType == null) {
            return UNKNOWN;
        }
        final String normalized = manifestType.trim().toLowerCase(Locale.ROOT);
        for (AssetNamespace candidate : values()) {
            if (candidate == UNKNOWN) {
                continue;
            }
            if (candidate.manifestType.equals(normalized)) {
                return candidate;
            }
        }
        return UNKNOWN;
    }
}
