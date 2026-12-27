package p.studio.language.api;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface ProjectSymbolsLanguage {
    /** Searches the sources admitted to the selected scope, including current overlays. */
    ProjectSymbolsResult resolve(
            List<HighlightSource> sources,
            String query,
            boolean contextComplete,
            BooleanSupplier cancelled)
            throws CancellationException;
}
