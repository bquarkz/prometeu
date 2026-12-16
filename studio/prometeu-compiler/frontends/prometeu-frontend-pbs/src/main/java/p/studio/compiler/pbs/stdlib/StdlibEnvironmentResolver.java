package p.studio.compiler.pbs.stdlib;

import p.studio.AppMode;

public interface StdlibEnvironmentResolver {
    StdlibEnvironment resolve(int stdlibVersion, AppMode target);
}

