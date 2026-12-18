package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.scene.control.ProgressIndicator;

/** Keys establish the full scroll range. Virtual cells request metadata by absolute row. */
final class ScrollPagination<K, T> {
    private static final int PAGE_SIZE = 32;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final ProgressIndicator spinner = new ProgressIndicator();
    private final Set<Integer> requested = new HashSet<>();
    private List<K> keys = List.of();
    private Function<List<K>, List<T>> read;
    private Consumer<List<T>> display;
    private volatile long generation;
    private int pending;

    ScrollPagination(String spinnerId, Executor worker, Consumer<Throwable> report) {
        this.worker = worker;
        this.report = report;
        spinner.setId(spinnerId);
        spinner.setMaxSize(20, 20);
        spinner.setVisible(false);
        spinner.managedProperty().bind(spinner.visibleProperty());
    }

    ProgressIndicator indicator() {
        return spinner;
    }

    void reset(List<K> keys, Function<List<K>, List<T>> read, Consumer<List<T>> display) {
        generation++;
        this.keys = List.copyOf(keys);
        this.read = read;
        this.display = display;
        requested.clear();
        pending = 0;
        spinner.setVisible(false);
    }

    void request(int index) {
        if (index < 0 || index >= keys.size()) return;
        int start = index - index % PAGE_SIZE;
        if (!requested.add(start)) return;
        long ticket = generation;
        var page = keys.subList(start, Math.min(start + PAGE_SIZE, keys.size()));
        var reader = read;
        pending++;
        spinner.setVisible(true);
        try {
            CompletableFuture.supplyAsync(
                            () -> generation == ticket ? reader.apply(page) : List.<T>of(), worker)
                    .whenComplete((rows, failure) ->
                            Platform.runLater(() -> {
                                if (ticket != generation) return;
                                spinner.setVisible(--pending > 0);
                                if (failure == null) display.accept(rows);
                                else {
                                    requested.remove(start);
                                    report.accept(failure);
                                }
                            }));
        } catch (RejectedExecutionException failure) {
            requested.remove(start);
            spinner.setVisible(--pending > 0);
            report.accept(failure);
        }
    }
}
