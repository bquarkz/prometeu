package p.studio.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.project.EditorScene;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.core.project.ScenePlayCompositionFiles;

class ArenaContractBoundaryTest {
    @Test
    void playContractAndEditorImplementationHaveDistinctModuleOrigins() {
        assertOrigin(ScenePlayComposition.class, "prometeu-arena-contracts");
        assertOrigin(ScenePlayComposition.Row.class, "prometeu-arena-contracts");
        assertOrigin(FESurfaceContext.class, "prometeu-frontend-api");
        assertOrigin(EditorScene.class, "prometeu-arena");
        assertOrigin(ScenePlayCompositionFiles.class, "prometeu-arena");
    }

    @ParameterizedTest
    @ValueSource(strings = {"frontendApiCompileConsumer", "frontendApiRuntimeConsumer"})
    void frontendApiExportsOnlyTheNeutralArenaModule(String configuration) {
        var components = System.getProperty(configuration + ".components").lines().toList();
        assertTrue(components.contains("project :prometeu-arena-contracts"), components::toString);
        assertFalse(components.contains("project :prometeu-arena"), components::toString);
    }

    @Test
    void arenaContractsHaveNoRuntimeDependencies() {
        var components = System.getProperty("arenaContractsConsumer.components").lines().toList();
        assertTrue(components.contains("project :prometeu-arena-contracts"), components::toString);
        assertTrue(components.size() == 2, components::toString);
    }

    private static void assertOrigin(Class<?> type, String module) {
        var location = type.getProtectionDomain().getCodeSource().getLocation().toString();
        assertTrue(
                location.contains("/" + module + "/") || location.endsWith("/" + module + ".jar"),
                () -> type.getName() + " loaded from " + location);
    }
}
