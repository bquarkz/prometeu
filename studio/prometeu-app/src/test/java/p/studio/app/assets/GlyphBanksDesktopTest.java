package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class GlyphBanksDesktopTest {
    @Test
    void desktopSuiteDoesNotDependOnJavaFxSwing() {
        assertThrows(
                ClassNotFoundException.class,
                () -> Class.forName("javafx.embed.swing.SwingFXUtils"));
    }
}
