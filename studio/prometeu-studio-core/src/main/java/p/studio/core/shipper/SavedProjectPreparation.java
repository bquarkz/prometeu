package p.studio.core.shipper;

import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.api.shipper.ShipperLogEntry;
import java.util.function.Consumer;

/** Internal work port: the caller owns admission and worker lifecycle. */
@FunctionalInterface
public interface SavedProjectPreparation {
    ShipperPrepareResult prepareNow(ProjectReference project, Consumer<ShipperLogEntry> sink);
    default ShipperPrepareResult prepareNow(ProjectReference project, p.studio.api.automation.BuildSelection selection, Consumer<ShipperLogEntry> sink) {
        if (!selection.production()) throw new UnsupportedOperationException("Test target preparation is not composed");
        return prepareNow(project, sink);
    }
}
