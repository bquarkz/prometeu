package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.function.Function;
import javafx.scene.Node;

/** Each imported asset type supplies its catalog and the editor to display on selection. */
interface AssetWorkarea {
    record Item(AssetWorkarea type, String id, String path) {
        @Override
        public String toString() {
            return path == null ? id : path;
        }
    }

    record Catalog(List<String> ids, Function<List<String>, List<Item>> reader) {}

    Catalog openCatalog();

    Node view();

    void clear();

    /** Load on the worker. The returned action installs the result on the JavaFX thread. */
    Runnable prepare(Item item);
}
