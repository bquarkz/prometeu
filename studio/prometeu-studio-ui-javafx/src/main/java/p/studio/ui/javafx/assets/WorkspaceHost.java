package p.studio.ui.javafx.assets;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;

/** Type-independent host; an editor is attached only after its data is ready. */
final class WorkspaceHost extends BorderPane {
    private final ProgressIndicator progress = new ProgressIndicator();
    private final StackPane loadingPane = new StackPane(progress);

    WorkspaceHost(String prefix) {
        setId(prefix + "-workspace-proxy");
        setMinWidth(0);
        setPadding(new Insets(0, 0, 0, 12));
        loadingPane.setAlignment(Pos.CENTER);
        progress.setId(prefix + "-workspace-loading");
        progress.setMaxSize(36, 36);
    }

    void clear() {
        setTop(null);
        setCenter(null);
    }

    void loading() {
        setTop(null);
        setCenter(loadingPane);
    }

    void show(Node sheet, Node editor) {
        setTop(sheet);
        setCenter(editor);
    }
}
