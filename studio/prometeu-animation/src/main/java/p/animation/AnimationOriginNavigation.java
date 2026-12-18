package p.animation;

import java.nio.file.Path;
import java.util.UUID;

/** Open an authored field through the Studio editor; this port never writes files. */
@FunctionalInterface
public interface AnimationOriginNavigation {
    void open(Path projectRoot, UUID assetUuid, String jsonPointer);
}
