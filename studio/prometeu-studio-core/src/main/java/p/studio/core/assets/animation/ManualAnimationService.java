package p.studio.core.assets.animation;

import java.util.concurrent.CancellationException;
import p.studio.api.assets.animation.AnimationService;
import p.studio.api.automation.ProjectAccess;

/** UI adapter holds the existing manual lease for the full operation. */
public final class ManualAnimationService implements AnimationService {
    private final DefaultAnimationService service;
    private final ProjectAccess access;

    public ManualAnimationService(DefaultAnimationService service, ProjectAccess access) {
        this.service = service;
        this.access = access;
    }

    @Override
    public Response getForAsset(
            p.studio.api.project.ProjectReference project,
            p.studio.api.assets.AssetReference reference) {
        try (var lease = access.enterManual(project.rootPath())) {
            Object lock = new Object();
            boolean[] cancelled = {false};
            lease.onProjectClose(() -> {
                synchronized (lock) {
                    cancelled[0] = true;
                }
            });
            Runnable check =
                    () -> {
                        synchronized (lock) {
                            if (cancelled[0]) throw new CancellationException("Project closed");
                        }
                    };
            return service.getForAsset(
                    project,
                    reference,
                    check,
                    work -> {
                        synchronized (lock) {
                            check.run();
                            work.run();
                        }
                    });
        }
    }

    @Override
    public Response execute(Request request) {
        try (var lease = access.enterManual(request.project().rootPath())) {
            Object lock = new Object();
            boolean[] cancelled = {false};
            lease.onProjectClose(() -> {
                synchronized (lock) {
                    cancelled[0] = true;
                }
            });
            Runnable check =
                    () -> {
                        synchronized (lock) {
                            if (cancelled[0]) throw new CancellationException("Project closed");
                        }
                    };
            return service.execute(
                    request,
                    check,
                    work -> {
                        synchronized (lock) {
                            check.run();
                            work.run();
                        }
                    });
        }
    }
}
