package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class DocumentModularityTest {
    @Test
    void verifiesModuleBoundaries() {
        var modules = ApplicationModules.of("p.studio.document");
        assertTrue(modules.getModuleByName("api").isPresent());
        assertTrue(modules.getModuleByName("impl").isPresent());
        modules.verify();
    }
}
