package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CodeSourceObservationTest {
    @Test
    void closingPopupIgnoresQueuedInvalidationAndKeepsF1Observation() {
        var callbacks = new ArrayDeque<Runnable>();
        var popupInvalidation = new AtomicReference<Runnable>();
        var popupReleased = new AtomicBoolean();
        var pageInvalidation = new AtomicReference<Runnable>();
        var pageReleased = new AtomicBoolean();
        var pageExpired = new AtomicBoolean();
        try (var popup = new CodeSourceObservation(callbacks::add);
                var page = new CodeSourceObservation(callbacks::add)) {
            popup.watch(
                    changed -> {
                        popupInvalidation.set(changed);
                        return () -> popupReleased.set(true);
                    },
                    () -> fail("An invalidation from a dismissed popup reached its replacement"));
            page.watch(
                    changed -> {
                        pageInvalidation.set(changed);
                        return () -> pageReleased.set(true);
                    },
                    () -> pageExpired.set(true));

            popupInvalidation.get().run();
            popup.close();
            assertTrue(popupReleased.get());
            assertFalse(pageReleased.get());

            var replacementInvalidation = new AtomicReference<Runnable>();
            var replacementReleased = new AtomicBoolean();
            var replacementHidden = new AtomicBoolean();
            popup.watch(
                    changed -> {
                        replacementInvalidation.set(changed);
                        return () -> replacementReleased.set(true);
                    },
                    () -> replacementHidden.set(true));
            callbacks.remove().run();
            assertFalse(replacementHidden.get());

            replacementInvalidation.get().run();
            callbacks.remove().run();
            assertTrue(replacementHidden.get());
            assertTrue(replacementReleased.get());
            assertFalse(pageExpired.get());
            assertFalse(pageReleased.get());

            pageInvalidation.get().run();
            callbacks.remove().run();
            assertTrue(pageExpired.get());
            assertTrue(pageReleased.get());
        }
    }
}
