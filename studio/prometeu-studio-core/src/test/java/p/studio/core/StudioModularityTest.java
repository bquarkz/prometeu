package p.studio.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

class StudioModularityTest {
    private final ApplicationModules modules =
            ApplicationModules.of(StudioCore.class.getPackageName());

    @Test
    void verifiesStudioCoreApplicationModules() {
        modules.verify();
        assertEquals(
                Set.of(
                        "project",
                        "session",
                        "assets",
                        "shipper",
                        "runtime",
                        "execution",
                        "language",
                        "appearance"),
                modules.stream()
                        .map(module -> module.getIdentifier().toString())
                        .collect(Collectors.toSet()));
    }

    @Test
    void documentsStudioCoreApplicationModules() {
        new Documenter(modules).writeDocumentation();
    }
}
