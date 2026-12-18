package p.studio.compiler.pbs.stdlib;

import java.util.Optional;
import p.studio.utilities.structures.ReadOnlyList;

public interface StdlibEnvironment {
    Optional<StdlibModuleSource> resolveModule(String project, ReadOnlyList<String> pathSegments);

    default ReadOnlyList<StdlibModuleSource> modules() {
        return ReadOnlyList.empty();
    }
}
