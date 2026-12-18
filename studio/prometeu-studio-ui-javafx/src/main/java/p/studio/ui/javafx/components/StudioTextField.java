package p.studio.ui.javafx.components;

import javafx.css.PseudoClass;
import javafx.scene.control.TextField;

public final class StudioTextField extends TextField {
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");

    public StudioTextField() {
        getStyleClass().add("studio-field");
        PixelGeometry.apply(this);
    }

    public void setError(boolean error) {
        pseudoClassStateChanged(ERROR, error);
    }
}
