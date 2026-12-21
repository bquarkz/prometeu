package p.studio.compiler.pbs;

import java.util.Set;

public final class PbsPrimitiveTypes {
    private static final Set<String> NAMES = Set.of("int", "long", "float", "bool", "str");

    private PbsPrimitiveTypes() {}

    public static boolean contains(String name) {
        return NAMES.contains(name);
    }
}
