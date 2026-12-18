package p.studio.core.assets;

import java.util.function.Consumer;
import p.studio.api.assets.animation.AnimationService;

/**
 * Exported assets-module seam; the session module supplies existing authority and publication
 * gates.
 */
@FunctionalInterface
public interface AnimationOperations {
    AnimationService.Response execute(
            AnimationService.Request request, Runnable authority, Consumer<Runnable> publication);
}
