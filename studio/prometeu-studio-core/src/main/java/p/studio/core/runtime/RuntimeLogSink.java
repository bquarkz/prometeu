package p.studio.core.runtime;

import p.studio.api.execution.LogHealth;
import p.studio.api.runtime.RuntimeLogEntry;

import java.util.List;
import java.util.function.Consumer;

/** Opt-in batched admission at the execution store boundary. */
@FunctionalInterface
public interface RuntimeLogSink extends Consumer<RuntimeLogEntry> {
    default void acceptPage(List<RuntimeLogEntry> entries, LogHealth health) {
        accept(RuntimeLogEntry.batch(entries, health));
    }
}
