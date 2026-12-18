package p.studio.compiler.models;

import p.studio.AppMode;
import p.studio.compiler.workspaces.DependencyReference;
import p.studio.utilities.structures.ReadOnlyList;

public record PrometeuManifest(
        String name,
        String version,
        String language,
        int stdlib,
        AppMode target,
        ReadOnlyList<DependencyReference> dependencies,
        String appId,
        String identitySha256,
        Integer memcardSlots,
        TestTargets testTargets,
        String manifestSha256) {
    public PrometeuManifest(
            String name,
            String version,
            String language,
            int stdlib,
            AppMode target,
            ReadOnlyList<DependencyReference> dependencies,
            String appId,
            Integer memcardSlots,
            TestTargets testTargets) {
        this(
                name,
                version,
                language,
                stdlib,
                target,
                dependencies,
                appId,
                null,
                memcardSlots,
                testTargets,
                null);
    }

    public PrometeuManifest {
        testTargets = testTargets == null ? TestTargets.empty() : testTargets;
    }

    public PrometeuManifest(
            String name,
            String version,
            String language,
            int stdlib,
            AppMode target,
            ReadOnlyList<DependencyReference> dependencies,
            String appId,
            Integer memcardSlots) {
        this(
                name,
                version,
                language,
                stdlib,
                target,
                dependencies,
                appId,
                memcardSlots,
                TestTargets.empty());
    }

    public PrometeuManifest(
            String name,
            String version,
            String language,
            int stdlib,
            AppMode target,
            ReadOnlyList<DependencyReference> dependencies) {
        this(
                name,
                version,
                language,
                stdlib,
                target,
                dependencies,
                null,
                null,
                TestTargets.empty());
    }
}
