package p.studio.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ConfigurationClassPostProcessor;
import p.studio.core.session.LspLifecyclePort;

/** Checks the real application bean definitions without starting transports or JavaFX. */
class StudioLanguageCompositionTest {
    @Test
    void projectLanguageLifecycleHasOneAutowireCandidate() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(StudioApplicationConfiguration.class);
            var beans = context.getDefaultListableBeanFactory();
            new ConfigurationClassPostProcessor().postProcessBeanDefinitionRegistry(beans);
            assertEquals(
                    1,
                    beans.getBeanNamesForType(LspLifecyclePort.class, false, false).length,
                    "Project session lifecycle must resolve without name-based injection or qualifiers");
        }
    }
}
