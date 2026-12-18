package p.studio.ui.javafx.shell;

import java.util.HashMap;
import java.util.Map;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableStringValue;
import javafx.beans.value.ObservableValue;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;

/** Displays the active tab's information without retaining a previous tab's content. */
public final class TabStatusFooter extends Label implements AutoCloseable {
    public record Content(String text, String detail, Node graphic) {}

    private final TabPane tabs;
    private final Tooltip detailHint = new Tooltip();
    private final Map<Tab, ObservableValue<Content>> information = new HashMap<>();
    private ObservableValue<Content> active;
    private final ChangeListener<Content> contentChanged =
            (observable, before, after) -> show(after);
    private final ChangeListener<Tab> selected = (observable, before, after) -> refresh();
    private final ListChangeListener<Tab> removed =
            change -> {
                while (change.next()) {
                    change.getRemoved().forEach(information::remove);
                }
                refresh();
            };

    public TabStatusFooter(TabPane tabs) {
        this.tabs = tabs;
        setId("studio-footer");
        getStyleClass().add("studio-footer-information");
        setMaxWidth(Double.MAX_VALUE);
        setWrapText(false);
        detailHint.setWrapText(true);
        detailHint.setMaxWidth(480);
        setTooltip(detailHint);
        tabs.getSelectionModel().selectedItemProperty().addListener(selected);
        tabs.getTabs().addListener(removed);
    }

    public void information(Tab tab, ObservableStringValue value) {
        content(tab, value.map(text -> new Content(text, text, null)));
    }

    public void content(Tab tab, ObservableValue<Content> value) {
        information.put(tab, value);
        refresh();
    }

    private void refresh() {
        final var value = information.get(tabs.getSelectionModel().getSelectedItem());
        if (active == value) {
            return;
        }
        detach();
        detailHint.hide();
        active = value;
        if (active != null) {
            active.addListener(contentChanged);
        }
        show(active == null ? null : active.getValue());
    }

    private void show(Content content) {
        final var detail = content == null ? "" : content.detail();
        setText(content == null ? "" : content.text());
        setGraphic(content == null ? null : content.graphic());
        detailHint.setText(detail);
        setAccessibleText(detail);
    }

    private void detach() {
        if (active != null) {
            active.removeListener(contentChanged);
            active = null;
        }
    }

    @Override
    public void close() {
        detach();
        tabs.getSelectionModel().selectedItemProperty().removeListener(selected);
        tabs.getTabs().removeListener(removed);
        detailHint.hide();
        information.clear();
        show(null);
    }
}
