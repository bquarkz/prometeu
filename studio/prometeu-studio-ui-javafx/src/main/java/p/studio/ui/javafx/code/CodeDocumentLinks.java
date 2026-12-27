package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DocumentLinksLanguage;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeDocumentLinks implements AutoCloseable {
    record Entry(
            int start,
            int end,
            String label,
            DefinitionTarget target,
            ProjectHighlightSource source) {
        @Override
        public String toString() {
            return label + " → " + CodeSourceLabel.location(source);
        }
    }

    record Result(
            HighlightSnapshot snapshot,
            ProjectHighlightView view,
            List<Entry> entries,
            DeclarationStatus status) {}

    private final Supplier<CodeConsultationInput> source;
    private final CodeNavigation navigation;
    private final AppearanceContext appearance;
    private final PauseTransition debounce = new PauseTransition(Duration.millis(120));
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private Executor executor;
    private CodeHighlightContext context;
    private CodeConsultationInput active;
    private AtomicBoolean cancelled = new AtomicBoolean(true);
    private Result published;
    private final CodeSourceObservation sourceObservation =
            new CodeSourceObservation(Platform::runLater);
    private Dialog<Entry> dialog;
    private ListView<Entry> choices;
    private Label status;
    private String lookupStatus = "unavailable";
    private boolean closed;

    CodeDocumentLinks(
            Supplier<CodeConsultationInput> source,
            CodeNavigation navigation,
            AppearanceContext appearance) {
        this.source = source;
        this.navigation = navigation;
        this.appearance = appearance;
        debounce.setOnFinished(event -> start());
    }

    void configure(Executor next) {
        executor = next;
        invalidate();
    }

    void catalog(LanguageCatalog next) {
        catalog = next;
        invalidate();
    }

    void context(ProjectHighlightContext next) {
        closeContext();
        if (next != null) {
            var bridge =
                    CodeHighlightContext.consultation(
                            next, () -> Platform.runLater(this::invalidate));
            context = bridge;
        }
        invalidate();
    }

    void invalidate() {
        clear();
        refresh();
    }

    void refresh() {
        CodeConsultationInput next = closed ? null : source.get();
        if (Objects.equals(active, next)) return;
        clear();
        active = next;
        if (next == null || context == null || executor == null || language(next) == null)
            updateDialog("unavailable", List.of());
        else {
            updateDialog("pending", List.of());
            debounce.playFromStart();
        }
    }

    private DocumentLinksLanguage language(CodeConsultationInput input) {
        return catalog.find(input.language()).flatMap(LanguageProvider::documentLinks).orElse(null);
    }

    private void clear() {
        sourceObservation.close();
        debounce.stop();
        cancelled.set(true);
        var previous = active;
        active = null;
        if (published != null && previous != null)
            CodeVisualSpans.applyDocumentLinks(previous.area(), List.of());
        published = null;
        updateDialog("unavailable", List.of());
    }

    private void start() {
        var input = active;
        var bridge = context;
        if (input == null || !input.equals(source.get()) || bridge == null) return;
        var language = language(input);
        if (language == null) return;
        var token = new AtomicBoolean();
        cancelled = token;
        try {
            CompletableFuture.supplyAsync(() -> resolve(input, bridge, language, token), executor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (token.get()
                                        || cancelled != token
                                        || !input.equals(active)
                                        || !input.equals(source.get())
                                        || bridge != context) return;
                                if (failure != null) updateDialog("failed", List.of());
                                else if (result == null || !bridge.isCurrent(result.snapshot()))
                                    updateDialog("unavailable", List.of());
                                else {
                                    published = result;
                                    observePublished();
                                    CodeVisualSpans.applyDocumentLinks(
                                            input.area(), styles(result.entries()));
                                    updateDialog(statusKey(result), result.entries());
                                }
                            }));
        } catch (RejectedExecutionException stopped) {
            updateDialog("unavailable", List.of());
        }
    }

    private void observePublished() {
        var bridge = context;
        var result = published;
        if (bridge == null || result == null || (dialog == null && result.entries().isEmpty())) {
            sourceObservation.close();
            return;
        }
        sourceObservation.watch(
                changed -> bridge.observeDependencySources(result.snapshot(), changed),
                this::invalidate);
    }

    static Result resolve(
            CodeConsultationInput input,
            CodeHighlightContext bridge,
            DocumentLinksLanguage language,
            AtomicBoolean token) {
        var captured = input.capture(bridge, token::get);
        if (captured.isEmpty() || token.get()) return null;
        var snapshot = captured.orElseThrow();
        var view = bridge.view(snapshot).orElse(null);
        String raw = snapshot.document().text();
        if (view == null || !input.text().equals(CodeConsultationInput.normalize(raw))) return null;
        var result = language.resolve(snapshot, token::get);
        var state = result.status();
        var entries = new ArrayList<Entry>();
        var positions = new CodeNavigationTargets();
        if (state == DeclarationStatus.FOUND
                || state == DeclarationStatus.PARTIAL
                || state == DeclarationStatus.NO_RESULT) {
            for (var link : result.links()) {
                if (token.get()) return null;
                int start = CodeLanguagePresentation.navigationOffset(raw, link.startUtf16());
                int end = CodeLanguagePresentation.navigationOffset(raw, link.endUtf16());
                var target = link.target();
                var matches =
                        view.sources().stream()
                                .filter(item -> item.path().equals(target.sourceKey()))
                                .toList();
                var definition =
                        matches.size() == 1
                                        && (matches.getFirst().role()
                                                        != p.studio.api.session
                                                                .ProjectHighlightSourceRole
                                                                .MODULE_SURFACE
                                                || view.moduleSurfaceConfirmed(matches.getFirst()))
                                ? positions.target(
                                        matches.getFirst(),
                                        target.startUtf16(),
                                        target.endUtf16(),
                                        target.label())
                                : null;
                if (start < 0 || end <= start || definition == null)
                    state = DeclarationStatus.PARTIAL;
                else
                    entries.add(
                            new Entry(
                                    start,
                                    end,
                                    input.text().substring(start, end),
                                    definition,
                                    matches.getFirst()));
            }
            if (!bridge.isComplete(snapshot)) state = DeclarationStatus.PARTIAL;
        }
        if (token.get() || !bridge.isCurrentOnDisk(snapshot, token::get)) return null;
        return new Result(snapshot, view, List.copyOf(entries), state);
    }

    private static List<CodeMarkup.Span> styles(List<Entry> entries) {
        var sorted = entries.stream().sorted(Comparator.comparingInt(Entry::start)).toList();
        var spans = new ArrayList<CodeMarkup.Span>();
        int start = -1;
        int end = -1;
        for (var entry : sorted) {
            if (start < 0 || entry.start() > end) {
                if (start >= 0) spans.add(new CodeMarkup.Span(start, end, "code-document-link"));
                start = entry.start();
            }
            end = Math.max(end, entry.end());
        }
        if (start >= 0) spans.add(new CodeMarkup.Span(start, end, "code-document-link"));
        return spans;
    }

    boolean activateAt(CodeArea area, int offset) {
        if (active == null || active.area() != area || !current()) return false;
        var matching =
                published.entries().stream()
                        .filter(item -> offset >= item.start() && offset < item.end())
                        .toList();
        if (matching.isEmpty()) return false;
        var entry = matching.getFirst();
        if (matching.stream().allMatch(item -> item.target().equals(entry.target()))) visit(entry);
        else open(area.getScene().getWindow(), matching);
        return true;
    }

    private boolean current() {
        return active != null
                && active.equals(source.get())
                && published != null
                && context != null
                && context.isCurrent(published.snapshot());
    }

    void open(Window owner) {
        open(owner, null);
    }

    private void open(Window owner, List<Entry> subset) {
        if (dialog != null || owner == null || source.get() == null) return;
        refresh();
        var popup = new Dialog<Entry>();
        var child = appearance.child();
        popup.initOwner(owner);
        popup.setTitle(child.text("code.structure.documentLinks"));
        var pane = popup.getDialogPane();
        child.attach(pane);
        pane.setId("code-document-links-dialog");
        choices = new ListView<>();
        choices.setId("code-document-links");
        choices.setAccessibleText(popup.getTitle());
        choices.setPrefSize(480, 260);
        status = new Label();
        pane.setContent(new VBox(8, status, choices));
        pane.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        var button = (Button) pane.lookupButton(ButtonType.OK);
        button.disableProperty().bind(choices.getSelectionModel().selectedItemProperty().isNull());
        choices.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2 && !button.isDisabled()) button.fire();
        });
        popup.setResultConverter(choice ->
                choice == ButtonType.OK ? choices.getSelectionModel().getSelectedItem() : null);
        popup.setOnHidden(event -> {
            var entry = popup.getResult();
            button.disableProperty().unbind();
            child.close();
            dialog = null;
            choices = null;
            status = null;
            if (published != null && published.entries().isEmpty()) sourceObservation.close();
            if (entry != null) visit(entry);
        });
        dialog = popup;
        if (current()) {
            if (published.entries().isEmpty()) {
                // A result without visible links was only checked when it was produced.
                invalidate();
            } else {
                updateDialog(statusKey(published), subset == null ? published.entries() : subset);
            }
        } else updateDialog(lookupStatus, List.of());
        popup.show();
        choices.requestFocus();
    }

    private void updateDialog(String key, List<Entry> entries) {
        lookupStatus = key;
        if (dialog == null) return;
        status.setText(key.isEmpty() ? "" : appearance.text("code.documentLinks." + key));
        status.setManaged(!key.isEmpty());
        status.setVisible(!key.isEmpty());
        choices.getItems().setAll(entries);
        choices.getSelectionModel().selectFirst();
    }

    private static String statusKey(Result result) {
        return switch (result.status()) {
            case FAILED -> "failed";
            case PARTIAL -> "partial";
            case NO_RESULT, FOUND -> result.entries().isEmpty() ? "empty" : "";
            default -> "unavailable";
        };
    }

    private void visit(Entry entry) {
        if (!current() || !published.entries().contains(entry)) return;
        var input = active;
        var result = published;
        var bridge = context;
        navigation.visitCapturedTarget(
                entry.target(),
                entry.source(),
                bridge,
                result.snapshot(),
                result.view(),
                () -> bridge == context && input.equals(source.get()));
    }

    private void closeContext() {
        if (context == null) return;
        try {
            context.close();
        } catch (Exception ignored) {
            // Closing the bridge also invalidates its captures.
        }
        context = null;
    }

    @Override
    public void close() {
        closed = true;
        clear();
        if (dialog != null) dialog.close();
        closeContext();
    }
}
