package p.studio.ui.javafx.code;

import java.util.function.Consumer;
import java.util.function.Function;

/** An observation owned by one presented source analysis result. */
final class CodeSourceObservation implements AutoCloseable {
    private final Consumer<Runnable> schedule;
    private AutoCloseable lease;
    private long generation;

    CodeSourceObservation(Consumer<Runnable> schedule) {
        this.schedule = schedule;
    }

    void watch(Function<Runnable, AutoCloseable> observe, Runnable invalidated) {
        close();
        long observedGeneration = generation;
        lease =
                observe.apply(() ->
                        schedule.accept(() -> {
                            if (generation != observedGeneration) return;
                            close();
                            invalidated.run();
                        }));
    }

    @Override
    public void close() {
        generation++;
        var previous = lease;
        lease = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception ignored) {
                // A notification already scheduled for this lease will be ignored.
            }
        }
    }
}
