package p.studio.compiler.pbs.stdlib;

import p.studio.utilities.structures.ReadOnlyList;

import java.util.Optional;

public interface StdlibEnvironment {
    Optional<StdlibModuleSource> resolveModule(String project, ReadOnlyList<String> pathSegments);

    default ReadOnlyList<StdlibModuleSource> modules() {
        return ReadOnlyList.empty();
    }
}

