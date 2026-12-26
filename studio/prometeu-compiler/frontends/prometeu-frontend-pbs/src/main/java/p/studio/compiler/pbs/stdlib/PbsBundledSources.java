package p.studio.compiler.pbs.stdlib;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import p.studio.AppMode;
import p.studio.compiler.models.FrontendBundledSources;

/** Publishes the installed PBS interface files from the same resolver used by the compiler. */
public final class PbsBundledSources implements FrontendBundledSources {
    private final ResourceStdlibEnvironmentResolver environments;

    public PbsBundledSources() {
        this(new ResourceStdlibEnvironmentResolver());
    }

    PbsBundledSources(ResourceStdlibEnvironmentResolver environments) {
        this.environments = environments;
    }

    @Override
    public List<Module> modules(int stdlibVersion, AppMode target, Runnable checkCancelled)
            throws IOException {
        final var modules = new ArrayList<Module>();
        for (final var location :
                environments.moduleLocations(stdlibVersion, target, checkCancelled)) {
            checkCancelled.run();
            final var family =
                    switch (location.project()) {
                        case "sdk" -> Family.SDK;
                        case "core" -> Family.CORE;
                        default -> null;
                    };
            if (family != null) {
                final var sources = new ArrayList<Source>();
                for (final var name : location.sourceNames()) {
                    sources.add(
                            new Source(
                                    name,
                                    Role.SOURCE,
                                    Optional.of(() -> location.openSource(name))));
                }
                sources.add(
                        new Source(
                                location.barrelName(),
                                Role.MODULE_SURFACE,
                                Optional.of(location::openBarrel)));
                final var resources = new ArrayList<Source>();
                for (final var name : location.documentationNames(checkCancelled)) {
                    resources.add(
                            new Source(
                                    name,
                                    Role.SOURCE,
                                    Optional.of(() -> location.openDocumentation(name))));
                }
                modules.add(new Module(family, location.pathSegments(), sources, resources));
            }
        }
        checkCancelled.run();
        return List.copyOf(modules);
    }
}
