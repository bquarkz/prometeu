package p.studio.ui.javafx.components;

import java.util.function.*;
import javafx.beans.binding.Bindings;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.util.StringConverter;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Native selection and keyboard behavior, with locale-aware cells and explicitly themed popup. */
public final class StudioSelect<T> extends ComboBox<T> {
    private final AppearanceContext context;
    private final Function<T, String> label;

    @SafeVarargs
    public StudioSelect(
            AppearanceContext context,
            String accessibleKey,
            Function<T, String> label,
            T... items) {
        this.context = context;
        this.label = label;
        getStyleClass().add("studio-select");
        getItems().setAll(items);
        setMaxWidth(Double.MAX_VALUE);
        setConverter(
                new StringConverter<>() {
                    @Override
                    public String toString(T item) {
                        return item == null ? "" : label.apply(item);
                    }

                    @Override
                    public T fromString(String value) {
                        throw new UnsupportedOperationException("Read-only selector");
                    }
                });
        setCellFactory(view -> localizedCell());
        setButtonCell(localizedCell());
        PixelGeometry.apply(this);
        context.observe(() -> {
            setAccessibleText(context.text(accessibleKey));
            stylePopup();
        });
        setOnShowing(event -> stylePopup());
        context.onClose(() -> {
            hide();
            setOnShowing(null);
            setOnAction(null);
        });
    }

    private ListCell<T> localizedCell() {
        ListCell<T> cell = new ListCell<>();
        // JavaFX bindings use weak dependency listeners, so discarded virtual cells are not
        // retained by the context.
        cell.textProperty()
                .bind(
                        Bindings.createStringBinding(
                                () ->
                                        cell.isEmpty() || cell.getItem() == null
                                                ? ""
                                                : label.apply(cell.getItem()),
                                cell.itemProperty(),
                                cell.emptyProperty(),
                                context.settingsProperty()));
        return cell;
    }

    private void stylePopup() {
        if (getSkin() instanceof ComboBoxListViewSkin<?> skin
                && skin.getPopupContent() instanceof Parent popup) {
            // attach() installs a context listener, so attach once per actual skin popup.
            if (!Boolean.TRUE.equals(popup.getProperties().get("studio.ui.themed"))) {
                popup.getProperties().put("studio.ui.themed", true);
                context.attach(popup);
            }
            popup.applyCss();
        }
    }

    /**
     * Connect selection to a presentation value; the owning context removes its subscription on
     * close.
     */
    public void connect(Supplier<T> current, Consumer<T> update) {
        context.observe(() -> setValue(current.get()));
        setOnAction(event -> {
            T value = getValue();
            if (value != null && !value.equals(current.get())) update.accept(value);
        });
    }
}
