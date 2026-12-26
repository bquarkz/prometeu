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
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectDocuments;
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
    record Input(
            CodeArea area,
            ProjectDocuments.Document revision,
            ProjectSourceReader.Request request,
            String language,
            String text,
            boolean manual) {}

    record Entry(
            int start,
            int end,
            String label,
            DefinitionTarget target,
            ProjectHighlightSource source) {
        @Override
        public String toString() {
            return label + " → " + target.path();
        }
    }

    record Result(
            HighlightSnapshot snapshot,
            ProjectHighlightView view,
            List<Entry> entries,
            DeclarationStatus status) {}

    private final Supplier<Input> source;
    private final CodeNavigation navigation;
    private final AppearanceContext appearance;
    private final PauseTransition debounce = new PauseTransition(Duration.millis(120));
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private Executor executor;
    private CodeHighlightContext context;
    private Input active;
    private AtomicBoolean cancelled = new AtomicBoolean(true);
    private Result published;
    private Dialog<Entry> dialog;
    private ListView<Entry> choices;
    private Label status;
    private String lookupStatus = "unavailable";
    private boolean closed;

    CodeDocumentLinks(
            Supplier<Input> source, CodeNavigation navigation, AppearanceContext appearance) {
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
            var bridge = new CodeHighlightContext(next, () -> Platform.runLater(this::invalidate));
            context = bridge;
        }
        invalidate();
    }

    void invalidate() {
        clear();
        refresh();
    }

    void refresh() {
        Input next = closed ? null : source.get();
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

    private DocumentLinksLanguage language(Input input) {
        return catalog.find(input.language()).flatMap(LanguageProvider::documentLinks).orElse(null);
    }

    private void clear() {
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
                                    CodeVisualSpans.applyDocumentLinks(
                                            input.area(), styles(result.entries()));
                                    updateDialog(statusKey(result), result.entries());
                                }
                            }));
        } catch (RejectedExecutionException stopped) {
            updateDialog("unavailable", List.of());
        }
    }

    static Result resolve(
            Input input,
            CodeHighlightContext bridge,
            DocumentLinksLanguage language,
            AtomicBoolean token) {
        var captured =
                input.revision() == null
                        ? bridge.captureInstalled(input.request(), token::get)
                        : bridge.capture(input.revision(), token::get);
        if (captured.isEmpty() || token.get()) return null;
        var snapshot = captured.orElseThrow();
        var view = bridge.view(snapshot).orElse(null);
        String raw = snapshot.document().text();
        if (view == null || !input.text().equals(normalize(raw))) return null;
        var result = language.resolve(snapshot, token::get);
        var state = result.status();
        var entries = new ArrayList<Entry>();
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
                                ? CodeLanguagePresentation.referenceTarget(
                                        bridge,
                                        snapshot,
                                        target.sourceKey(),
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

    private static String normalize(String text) {
        return (text.startsWith("\ufeff") ? text.substring(1) : text)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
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
            if (entry != null) visit(entry);
        });
        dialog = popup;
        if (current())
            updateDialog(statusKey(published), subset == null ? published.entries() : subset);
        else updateDialog(lookupStatus, List.of());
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
        navigation.visitDocumentLink(
                entry.target(),
                new CodeNavigation.DefinitionQuery() {
                    @Override
                    public boolean current() {
                        return bridge == context
                                && input.equals(source.get())
                                && bridge.isCurrent(result.snapshot());
                    }

                    @Override
                    public boolean currentAfterOpening(
                            String sourceId, ProjectDocuments.Document opened) {
                        return bridge == context
                                && input.equals(source.get())
                                && entry.target().id().equals(sourceId)
                                && bridge.currentAfterOpening(
                                        result.view(), entry.source(), opened);
                    }

                    @Override
                    public boolean accepts(String sourceId, ProjectSourceReader.Snapshot opened) {
                        if (!entry.target().id().equals(sourceId)) return false;
                        var revision = entry.source().revision();
                        return revision.isPresent()
                                ? revision.equals(opened.revision())
                                : entry.source().fileVersion().isPresent();
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<DefinitionResult> resolve(
                            Position position, java.util.function.BooleanSupplier token) {
                        return CompletableFuture.completedFuture(
                                verifyVisit(bridge, result.snapshot(), entry.target(), token));
                    }
                });
    }

    static DefinitionResult verifyVisit(
            CodeHighlightContext bridge,
            HighlightSnapshot snapshot,
            DefinitionTarget target,
            java.util.function.BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()
                || !bridge.isCurrentOnDisk(snapshot, cancelled)
                || cancelled.getAsBoolean()) return new DefinitionResult(DefinitionStatus.STALE);
        return new DefinitionResult(DefinitionStatus.FOUND, List.of(target));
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
