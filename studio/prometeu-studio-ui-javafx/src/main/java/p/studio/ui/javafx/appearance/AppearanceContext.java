package p.studio.ui.javafx.appearance;

import java.util.*;
import java.util.function.Consumer;
import javafx.beans.binding.Bindings;
import javafx.beans.property.*;
import javafx.beans.value.ChangeListener;
import javafx.scene.Parent;
import javafx.scene.control.Labeled;
import p.studio.ui.javafx.i18n.Messages;

/** One window's presentation state. Must be accessed on the FX thread after construction. */
public final class AppearanceContext implements AutoCloseable {
    private final ObjectProperty<PresentationSettings> settings;
    private final Messages messages;
    private final FontResources fonts;
    private final Consumer<PresentationSettings> persistence;
    private final List<Runnable> cleanup = new ArrayList<>();
    private boolean closed;

    public AppearanceContext(
            PresentationSettings initial,
            Messages messages,
            FontResources fonts,
            Consumer<PresentationSettings> persistence) {
        this.settings = new SimpleObjectProperty<>(initial);
        this.messages = messages;
        this.fonts = fonts;
        this.persistence = persistence;
    }

    public PresentationSettings settings() {
        return settings.get();
    }

    public ReadOnlyObjectProperty<PresentationSettings> settingsProperty() {
        return settings;
    }

    public void update(PresentationSettings value) {
        if (closed) throw new IllegalStateException("Presentation context is closed");
        if (!settings.get().equals(value)) {
            settings.set(value);
            persistence.accept(value);
        }
    }

    public String text(String key, Object... arguments) {
        return messages.text(settings().language(), key, arguments);
    }

    public Optional<String> rawText(String key) {
        return messages.raw(settings().language(), key);
    }

    public String family(Typeface typeface) {
        return fonts.family(typeface);
    }

    public String editorFamily() {
        return fonts.family(settings().editorTypeface());
    }

    /** The same typography used by the window, for detached JavaFX popups and menu items. */
    public String interfaceFontStyle() {
        return "-fx-font-family: '"
                + family(settings().typeface())
                + "'; -fx-font-size: "
                + (16.5 * settings().scale())
                + "px;";
    }

    /** A dialog follows its owner's settings and releases its listener when closed. */
    public AppearanceContext child() {
        var child = new AppearanceContext(settings(), messages, fonts, this::update);
        ChangeListener<PresentationSettings> listener =
                (observable, before, after) -> child.update(after);
        settingsProperty().addListener(listener);
        child.onClose(() -> settingsProperty().removeListener(listener));
        return child;
    }

    public void bindText(Labeled control, String key, Object... arguments) {
        var binding = Bindings.createStringBinding(() -> text(key, arguments), settings);
        control.textProperty().bind(binding);
        onClose(() -> {
            control.textProperty().unbind();
            binding.dispose();
        });
    }

    public void onClose(Runnable action) {
        if (closed) throw new IllegalStateException("Context closed");
        cleanup.add(action);
    }

    public void observe(Runnable action) {
        ChangeListener<PresentationSettings> listener = (observable, before, after) -> action.run();
        settings.addListener(listener);
        onClose(() -> settings.removeListener(listener));
        action.run();
    }

    public void attach(Parent root) {
        if (!root.getStyleClass().contains("studio-root")) root.getStyleClass().add("studio-root");
        String common = resource("/p/studio/ui/javafx/styles/components.css");
        observe(() -> {
            var theme = settings().theme();
            root.getStylesheets().setAll(common, resource(theme.baseStylesheet()));
            if (theme.isInstalled() && !theme.stylesheet().equals(theme.baseStylesheet()))
                root.getStylesheets().add(theme.stylesheet());
            root.setStyle(interfaceFontStyle());
        });
    }

    private static String resource(String path) {
        return Objects.requireNonNull(AppearanceContext.class.getResource(path), path)
                .toExternalForm();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (int i = cleanup.size() - 1; i >= 0; i--) cleanup.get(i).run();
        cleanup.clear();
    }

    public boolean isClosed() {
        return closed;
    }
}
