package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.FESurfaceContext;

class PbsScenePlayBootstrapTest {
    @Test
    void nativeSelectionIsExplicitAndTransient() {
        var legacy = FESurfaceContext.empty();
        var experimental = legacy.withExperimentalNativeScene();
        assertFalse(legacy.experimentalNativeScene());
        assertTrue(experimental.experimentalNativeScene());
        assertEquals(PbsScenePlayBootstrap.generate(), PbsScenePlayBootstrap.generate(false));
        assertFalse(PbsScenePlayBootstrap.generate(false).contains("@core:scene/native"));
        assertTrue(
                PbsScenePlayBootstrap.generate(true)
                        .startsWith("import { NativeScene } from @core:scene/native;\n"));
    }
}
