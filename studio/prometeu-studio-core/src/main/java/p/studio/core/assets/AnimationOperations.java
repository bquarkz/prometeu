package p.studio.core.assets;

import p.studio.api.assets.animation.AnimationService;
import java.util.function.Consumer;

/** Exported assets-module seam; the session module supplies existing authority and publication gates. */
@FunctionalInterface
public interface AnimationOperations {
    AnimationService.Response execute(AnimationService.Request request, Runnable authority, Consumer<Runnable> publication);
}
