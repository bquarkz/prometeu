package p.studio.core.shipper;

import java.util.function.Consumer;
import p.studio.api.automation.BuildSelection;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.ShipperLogEntry;
import p.studio.api.shipper.ShipperPrepareResult;

/** Internal work port: the caller owns admission and worker lifecycle. */
@FunctionalInterface
public interface SavedProjectPreparation {
    ShipperPrepareResult prepareNow(ProjectReference project, Consumer<ShipperLogEntry> sink);

    default ShipperPrepareResult prepareNow(
            ProjectReference project, BuildSelection selection, Consumer<ShipperLogEntry> sink) {
        if (!selection.production())
            throw new UnsupportedOperationException("Test target preparation is not composed");
        return prepareNow(project, sink);
    }
}
