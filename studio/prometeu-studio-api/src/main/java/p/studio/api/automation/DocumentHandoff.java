package p.studio.api.automation;

import java.util.concurrent.CompletionStage;

/** A participant must complete only after saves/refreshes, not when they are scheduled. */
public interface DocumentHandoff extends AutoCloseable {
    CompletionStage<Boolean> hasUnsavedChanges();

    CompletionStage<Void> saveAll();

    /** Admission is suspended during this explicitly authorized save. */
    default CompletionStage<Void> saveAll(java.util.function.BooleanSupplier cancelled) {
        return saveAll();
    }

    CompletionStage<Void> refreshFromDisk();

    /** Disposes presentation work on project closure; must not write buffered content. */
    @Override
    default void close() {}
}
