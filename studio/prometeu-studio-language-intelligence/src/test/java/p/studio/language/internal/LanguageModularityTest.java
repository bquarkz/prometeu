package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class LanguageModularityTest {
    @Test
    void verifiesModuleBoundaries() {
        var modules = ApplicationModules.of("p.studio.language");
        assertTrue(modules.getModuleByName("api").isPresent());
        assertTrue(modules.getModuleByName("internal").isPresent());
        assertTrue(modules.getModuleByName("composition").isPresent());
        modules.verify();
    }
}
