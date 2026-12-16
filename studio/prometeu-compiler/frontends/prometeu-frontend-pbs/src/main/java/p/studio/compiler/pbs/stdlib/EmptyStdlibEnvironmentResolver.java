package p.studio.compiler.pbs.stdlib;

import p.studio.AppMode;

import java.util.Optional;

public final class EmptyStdlibEnvironmentResolver implements StdlibEnvironmentResolver {
    private static final StdlibEnvironment EMPTY = (project, pathSegments) -> Optional.empty();

    @Override
    public StdlibEnvironment resolve(final int stdlibVersion, final AppMode target) {
        return EMPTY;
    }
}

