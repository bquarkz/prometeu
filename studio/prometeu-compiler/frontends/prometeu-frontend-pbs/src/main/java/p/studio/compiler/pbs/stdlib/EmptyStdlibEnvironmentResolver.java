package p.studio.compiler.pbs.stdlib;

import java.util.Optional;
import p.studio.AppMode;

public final class EmptyStdlibEnvironmentResolver implements StdlibEnvironmentResolver {
    private static final StdlibEnvironment EMPTY = (project, pathSegments) -> Optional.empty();

    @Override
    public StdlibEnvironment resolve(final int stdlibVersion, final AppMode target) {
        return EMPTY;
    }
}
