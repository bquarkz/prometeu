package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import p.studio.api.assets.GlyphBanks;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class AtlasReplacementDialog {
    static Map<String, String> choose(
            AppearanceContext context,
            Node owner,
            List<GlyphBanks.Entry> remaining,
            Map<String, ?> positions,
            List<GlyphBanks.Usage> uses) {
        if (Platform.isFxApplicationThread())
            return show(context, owner, remaining, positions, uses);
        var answer = new CompletableFuture<Map<String, String>>();
        Platform.runLater(() -> {
            try {
                answer.complete(show(context, owner, remaining, positions, uses));
            } catch (RuntimeException error) {
                answer.completeExceptionally(error);
            }
        });
        return answer.join();
    }

    private static Map<String, String> show(
            AppearanceContext context,
            Node owner,
            List<GlyphBanks.Entry> remaining,
            Map<String, ?> positions,
            List<GlyphBanks.Usage> uses) {
        if (owner.getScene() == null) return Map.of();
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(owner.getScene().getWindow());
        dialog.setTitle(context.text("banks.replaceTiles"));
        var pane = dialog.getDialogPane();
        pane.setId("atlas-replacement-dialog");
        var child = context.child();
        child.attach(pane);
        try {
            var confirm =
                    new ButtonType(context.text("banks.saveAtlas"), ButtonBar.ButtonData.OK_DONE);
            pane.getButtonTypes().addAll(confirm, ButtonType.CANCEL);
            var fields = new LinkedHashMap<String, ComboBox<GlyphBanks.Entry>>();
            var body = new VBox(8);
            var groups =
                    uses.stream()
                            .collect(
                                    Collectors.groupingBy(
                                            GlyphBanks.Usage::entryId,
                                            LinkedHashMap::new,
                                            Collectors.toList()));
            groups.forEach((id, locations) -> {
                var picker = new ComboBox<GlyphBanks.Entry>();
                picker.getItems().setAll(remaining);
                picker.setMaxWidth(Double.MAX_VALUE);
                picker.setPromptText(context.text("banks.chooseReplacement"));
                picker.setConverter(
                        new StringConverter<>() {
                            public String toString(GlyphBanks.Entry entry) {
                                return entry == null
                                        ? ""
                                        : positions.get(entry.id()) + " · " + entry.path();
                            }

                            public GlyphBanks.Entry fromString(String value) {
                                throw new UnsupportedOperationException();
                            }
                        });
                fields.put(id, picker);
                for (var use : locations) body.getChildren().add(new Label(use.location()));
                body.getChildren().add(picker);
            });
            var scroll = new ScrollPane(body);
            scroll.setFitToWidth(true);
            pane.setContent(scroll);
            pane.lookupButton(confirm)
                    .disableProperty()
                    .bind(
                            Bindings.createBooleanBinding(
                                    () ->
                                            fields.values().stream()
                                                    .anyMatch(field -> field.getValue() == null),
                                    fields.values().stream()
                                            .map(ComboBox::valueProperty)
                                            .toArray(Observable[]::new)));
            if (dialog.showAndWait().filter(confirm::equals).isEmpty()) return Map.of();
            var selected = new LinkedHashMap<String, String>();
            fields.forEach((id, field) -> selected.put(id, field.getValue().id()));
            return selected;
        } finally {
            child.close();
        }
    }
}
