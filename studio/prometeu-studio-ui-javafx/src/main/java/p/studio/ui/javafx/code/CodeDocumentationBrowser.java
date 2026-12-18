package p.studio.ui.javafx.code;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import p.studio.api.localization.ModuleResources.Helper;
import p.studio.api.session.ProjectLanguageService;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.MarkdownView;

/** Documentation reader scoped to one Code workspace and language provider. */
final class CodeDocumentationBrowser extends BorderPane {
    private record Page(String destination, String title, String origin, String text) {
        @Override
        public String toString() {
            return title + " — " + origin;
        }
    }

    private record LearnItem(Page page, ProjectLanguageService.DocumentationSymbol symbol) {
        ProjectLanguageService.DefinitionTarget target() {
            return symbol == null ? null : symbol.target();
        }

        boolean matchesTitle(String query) {
            return page.title().equalsIgnoreCase(query)
                    || symbol != null
                            && (symbol.name().equalsIgnoreCase(query)
                                    || symbol.qualifiedName().equalsIgnoreCase(query));
        }

        @Override
        public String toString() {
            return page.toString();
        }
    }

    private static final class Visit {
        final String destination;
        double scroll;
        String query = "";
        int selection = -1;
        int learnTab;
        double listScroll;
        ProjectLanguageService.DefinitionTarget selected;

        Visit(String destination) {
            this.destination = destination;
        }

        @Override
        public String toString() {
            return destination;
        }
    }

    private static final String LEARN = "doc:learn";
    private static final String SEARCH = "doc:search";
    private final AppearanceContext appearance;
    private final Button back = new Button();
    private final Button forward = new Button();
    private final Button history = new Button();
    private final Button bookmarks = new Button();
    private final TextField search = new TextField();
    private final Button learn = new Button();
    private final Label catalogStatus = new Label();
    private final ScrollPane reader = new ScrollPane();
    private final List<Page> pages = new ArrayList<>();
    private final List<Page> editorialPages = new ArrayList<>();
    private final List<Page> helperPages = new ArrayList<>();
    private final Map<String, List<LearnItem>> learnGroups = new LinkedHashMap<>();
    private String selectedLearnGroup;
    private int selectedLearnTab;
    private boolean helperError;
    private boolean symbolsLoading;
    private boolean helpersLoading;
    private String pendingSymbol;
    private CodeLanguagePresentation.DocumentationRequest pendingContext;
    private final java.util.Map<String, ProjectLanguageService.DocumentationSymbol> contextual =
            new java.util.HashMap<>();
    private javafx.scene.control.ScrollBar searchBar;
    private final List<Visit> visits = new ArrayList<>();
    private final List<Visit> recent = new ArrayList<>();
    private final List<String> favorites = new ArrayList<>();
    private Executor executor;
    private Supplier<ProjectLanguageService> provider;
    private int current;
    private volatile long generation;
    private List<ProjectLanguageService.DocumentationSymbol> symbols = List.of();

    private java.util.function.Consumer<ProjectLanguageService.DefinitionTarget> definition =
            target -> {};

    private enum View {
        READING,
        HISTORY,
        FAVORITES,
        SEARCH,
        CANDIDATES
    }

    private View view = View.READING;
    private boolean reading = true;
    private boolean previewing;
    private ProjectLanguageService.DocumentationSymbol previewSymbol;
    private CodeLanguagePresentation.DocumentationRequest previewRequest;
    private Node originFocus;
    private String searchText = "";
    private boolean updatingSearch;
    private Runnable refreshSearch = () -> {};
    private String symbolStatus;
    private String catalogError;
    private int searchSelection = -1;
    private java.util.prefs.Preferences preference;
    private final javafx.animation.PauseTransition reloadDelay =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(500));

    CodeDocumentationBrowser(AppearanceContext appearance) {
        this.appearance = appearance;
        setId("code-right-top");
        setMinSize(0, 0);
        configureButton(back, "back", CodeIcon.BACK, "code.docs.back");
        configureButton(forward, "forward", CodeIcon.FORWARD, "code.docs.forward");
        configureButton(history, "recent", CodeIcon.HISTORY, "code.docs.history");
        configureButton(bookmarks, "favorites", CodeIcon.BOOKMARK, "code.docs.favorites");
        var bar = new FlowPane(back, forward, history, bookmarks);
        bar.setId("code-documentation-toolbar");
        bar.setMinWidth(0);
        bar.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> clearPending());
        bar.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> clearPending());
        learn.setId("code-documentation-learn-title");
        learn.getStyleClass().add("code-documentation-home");
        learn.setGraphic(CodeIcon.LEARN.graphic(appearance));
        learn.setTooltip(new Tooltip("Learn"));
        learn.setOnAction(e -> open(LEARN));
        search.setId("code-documentation-search");
        search.setMinWidth(0);
        search.textProperty()
                .addListener((o, old, value) -> {
                    if (updatingSearch) return;
                    clearPending();
                    searchText = value;
                    searchSelection = -1;
                    if (!visits.isEmpty() && visits.get(current).destination.equals(SEARCH)) {
                        visits.get(current).query = value;
                        visits.get(current).selection = -1;
                    }
                    if (view != View.SEARCH) showSearch(false);
                    else refreshSearch.run();
                });
        search.setOnAction(event -> {
            clearPending();
            showSearch(false);
        });
        catalogStatus.setId("code-documentation-status");
        catalogStatus.getStyleClass().add("code-documentation-status");
        catalogStatus.setWrapText(true);
        catalogStatus.managedProperty().bind(catalogStatus.visibleProperty());
        catalogStatus.setVisible(false);
        var searchIcon = CodeIcon.SEARCH.graphic(appearance);
        searchIcon.setMouseTransparent(true);
        var searchBox = new javafx.scene.layout.HBox(4, searchIcon, search);
        searchBox.getStyleClass().add("code-documentation-search");
        javafx.scene.layout.HBox.setHgrow(search, javafx.scene.layout.Priority.ALWAYS);
        var heading = new FlowPane(learn, bar);
        heading.getStyleClass().add("code-documentation-header");
        setTop(new VBox(heading, searchBox, catalogStatus));
        reader.setFitToWidth(true);
        reader.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        reader.setMinSize(0, 0);
        back.setOnAction(e -> {
            clearPending();
            endPreview();
            if (current > 0) {
                saveScroll();
                current--;
                rememberRecent(visits.get(current));
                render();
            }
        });
        forward.setOnAction(e -> {
            clearPending();
            endPreview();
            if (current + 1 < visits.size()) {
                saveScroll();
                current++;
                rememberRecent(visits.get(current));
                render();
            }
        });
        history.setOnAction(e -> {
            clearPending();
            showHistory();
        });
        bookmarks.setOnAction(e -> {
            clearPending();
            showFavorites();
        });
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE && previewing) {
                cancelPreview();
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE && !reading) {
                if (visits.get(current).destination.equals(SEARCH) && current > 0) current--;
                render();
                if (originFocus != null && originFocus.getScene() != null)
                    originFocus.requestFocus();
                else learn.requestFocus();
                e.consume();
            }
        });
        visits.add(new Visit(LEARN));
        appearance.observe(() -> {
            search.setPromptText(appearance.text("code.docs.search"));
            search.setAccessibleText(appearance.text("code.docs.search"));
            learn.setAccessibleText("Learn");
            reload();
        });
        setOnMouseExited(event -> {
            if (previewing) dismissPreview();
        });
        reloadDelay.setOnFinished(event -> reload());
        appearance.onClose(() -> {
            generation++;
            reloadDelay.stop();
        });
        render();
    }

    private void configureButton(Button button, String id, CodeIcon icon, String label) {
        button.setId("code-documentation-" + id);
        button.getStyleClass().add("code-icon-button");
        button.setGraphic(icon.graphic(appearance));
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(appearance.settingsProperty().map(s -> appearance.text(label)));
        button.setTooltip(tooltip);
        button.accessibleTextProperty().bind(tooltip.textProperty());
    }

    private void updateStatus() {
        String message = catalogError;
        if (message == null
                && (view == View.SEARCH
                        || view == View.READING
                                && visits.get(current).destination.startsWith("doc:symbol/"))) {
            message = symbolStatus;
        }
        catalogStatus.setText(message == null ? "" : message);
        catalogStatus.setVisible(message != null);
    }

    private void clearPending() {
        pendingSymbol = null;
        pendingContext = null;
    }

    void cancelPendingContext() {
        pendingContext = null;
    }

    void invalidateSymbols() {
        clearPending();
        contextual.clear();
        generation++;
        symbolsLoading = true;
        helpersLoading = true;
        symbols = List.of();
        updateLearnGroups();
        cancelPreview();
        refreshLearn();
        reloadDelay.playFromStart();
    }

    void onDefinition(
            java.util.function.Consumer<ProjectLanguageService.DefinitionTarget> navigation) {
        definition = navigation;
    }

    private static String symbolDestination(ProjectLanguageService.DocumentationSymbol symbol) {
        return "doc:symbol/" + encode(symbol.origin()) + "/" + encode(symbol.qualifiedName());
    }

    void previewIdentity(CodeLanguagePresentation.DocumentationRequest request) {
        previewRequest = request;
        var matches = matching(request);
        previewSymbol = matches.size() == 1 ? matches.getFirst() : null;
    }

    void updatePreviewIdentity(CodeLanguagePresentation.DocumentationRequest request) {
        if (previewRequest != null) previewIdentity(request);
    }

    boolean preview(String text, CodeLanguagePresentation.DocumentationRequest request) {
        if (!reading) {
            previewSymbol = null;
            previewRequest = null;
            return false;
        }
        previewIdentity(request);
        if (!previewing) saveScroll();
        previewing = true;
        var pane = new ScrollPane(MarkdownView.createInteractive(text, this::openLink).node());
        pane.setFitToWidth(true);
        pane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setCenter(pane);
        return true;
    }

    void dismissPreview() {
        if (previewing && isHover()) return;
        cancelPreview();
    }

    private void endPreview() {
        previewSymbol = null;
        previewRequest = null;
        previewing = false;
    }

    void cancelPreview() {
        boolean wasPreviewing = previewing;
        endPreview();
        if (wasPreviewing) render();
    }

    private List<ProjectLanguageService.DocumentationSymbol> matching(
            CodeLanguagePresentation.DocumentationRequest request) {
        var targets = request.targets();
        var declarations =
                symbols.stream()
                        .filter(symbol ->
                                (symbol.target().request().equals(request.source())
                                                || symbol.target().id().equals(request.sourceId())
                                                || (request.origin()
                                                                == p.studio.api.project
                                                                        .ProjectSourceReader.Origin
                                                                        .PROJECT
                                                        && symbol.origin().equals("project")
                                                        && symbol.target()
                                                                .path()
                                                                .equals(request.path())))
                                        && symbol.target().path().equals(request.path())
                                        && within(
                                                request.position(),
                                                symbol.target().start(),
                                                symbol.target().end()))
                        .toList();
        var matches =
                declarations.isEmpty()
                        ? symbols.stream()
                                .filter(symbol ->
                                        targets.stream()
                                                .anyMatch(target ->
                                                        target.request()
                                                                        .equals(
                                                                                symbol.target()
                                                                                        .request())
                                                                && target.id()
                                                                        .equals(
                                                                                symbol.target()
                                                                                        .id())
                                                                && target.path()
                                                                        .equals(
                                                                                symbol.target()
                                                                                        .path())
                                                                && target.start()
                                                                        .equals(
                                                                                symbol.target()
                                                                                        .start())))
                                .toList()
                        : declarations;
        if (!matches.isEmpty()
                || !request.targets().isEmpty()
                || !request.fallbackEligible()
                || request.qualifiedName().isBlank()) return matches;
        String name = request.qualifiedName();
        return symbols.stream()
                .filter(symbol ->
                        symbol.qualifiedName().equals(name)
                                || (!name.contains(".") && symbol.name().equals(name)))
                .toList();
    }

    boolean openTargets(CodeLanguagePresentation.DocumentationRequest request) {
        if (symbolsLoading) {
            clearPending();
            pendingContext = request;
            setCenter(new Label(appearance.text("code.docs.loading")));
            return true;
        }
        previewing = false;
        var targets = request.targets();
        var matches = matching(request);
        if (matches.size() == 1) {
            var match = matches.getFirst();
            open(symbolDestination(match), match.target());
            return true;
        } else if (matches.size() > 1) {
            choose(matches, false);
            return true;
        } else if (targets.size() == 1
                && request.origin() == p.studio.api.project.ProjectSourceReader.Origin.PROJECT
                && !(targets.getFirst().request()
                        instanceof p.studio.api.project.ProjectSourceReader.InstalledSource)) {
            var target = targets.getFirst();
            var name = targetName(target);
            var qualified =
                    target.path()
                            + ":"
                            + target.start().line()
                            + ":"
                            + target.start().character()
                            + ":"
                            + name;
            var local =
                    new ProjectLanguageService.DocumentationSymbol(
                            name, qualified, "", "project", "", target);
            contextual.put(symbolDestination(local), local);
            open(symbolDestination(local), target);
            return true;
        } else if (!targets.isEmpty()) {
            setCenter(
                    new Label(
                            appearance.text("code.docs.missing")
                                    + " "
                                    + targets.getFirst().path()));
            return true;
        }
        return false;
    }

    private static String targetName(ProjectLanguageService.DefinitionTarget target) {
        var lines = target.text().split("\n", -1);
        int line = target.start().line();
        if (line >= lines.length || target.end().line() != line) return target.path();
        var text = lines[line];
        int start = Math.min(target.start().character(), text.length());
        int end = Math.min(target.end().character(), text.length());
        return end > start ? text.substring(start, end) : target.path();
    }

    private static boolean within(
            ProjectLanguageService.Position point,
            ProjectLanguageService.Position start,
            ProjectLanguageService.Position end) {
        return compare(point, start) >= 0 && compare(point, end) < 0;
    }

    private static int compare(
            ProjectLanguageService.Position a, ProjectLanguageService.Position b) {
        int line = Integer.compare(a.line(), b.line());
        return line == 0 ? Integer.compare(a.character(), b.character()) : line;
    }

    private void choose(
            List<ProjectLanguageService.DocumentationSymbol> candidates, boolean navigate) {
        choose(candidates, navigate, "");
    }

    private void choose(
            List<ProjectLanguageService.DocumentationSymbol> candidates,
            boolean navigate,
            String suffix) {
        endPreview();
        reading = false;
        view = View.CANDIDATES;
        var list = new ListView<ProjectLanguageService.DocumentationSymbol>();
        list.getStyleClass().add("code-documentation-list");
        list.getItems().setAll(candidates);
        list.setCellFactory(ignored ->
                new javafx.scene.control.ListCell<>() {
                    @Override
                    protected void updateItem(
                            ProjectLanguageService.DocumentationSymbol item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(
                                empty || item == null
                                        ? null
                                        : item.qualifiedName()
                                                + " "
                                                + item.detail()
                                                + " — "
                                                + item.target().path());
                    }
                });
        activate(
                list,
                item -> {
                    if (navigate) definition.accept(item.target());
                    else open(symbolDestination(item) + suffix, item.target());
                });
        setCenter(list);
    }

    void configureProject(String identity) {
        try {
            byte[] digest =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(identity.getBytes(StandardCharsets.UTF_8));
            String key = java.util.HexFormat.of().formatHex(digest);
            preference =
                    p.studio.ui.javafx.preferences.PreferenceMigration.node(
                            java.util.prefs.Preferences.userRoot(),
                            "p/studio/ui/javafx/code/" + key,
                            "p/studio/ui/javafx2/code/" + key);
            favorites.clear();
            String value = preference.get("favorites", "");
            if (!value.isEmpty()) favorites.addAll(List.of(value.split("\n")));
        } catch (java.security.NoSuchAlgorithmException | SecurityException ignored) {
            preference = null;
        }
    }

    private void saveFavorites() {
        if (preference == null) return;
        try {
            preference.put("favorites", String.join("\n", favorites));
        } catch (IllegalArgumentException | SecurityException ignored) {
        }
    }

    void configure(Executor executor, Supplier<ProjectLanguageService> provider) {
        this.executor = executor;
        this.provider = provider;
        clearPending();
        contextual.clear();
        pages.clear();
        editorialPages.clear();
        helperPages.clear();
        symbols = List.of();
        selectedLearnGroup = null;
        selectedLearnTab = 0;
        updateLearnGroups();
        reload();
    }

    void learn() {
        open(LEARN);
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String destination(Helper item) {
        var id = item.resource();
        return "doc:page/"
                + encode(
                        "helper:"
                                + encode(id.module())
                                + ":"
                                + encode(id.key())
                                + ":"
                                + id.format().name());
    }

    private void reload() {
        long request = ++generation;
        var service = executor == null || provider == null ? null : provider.get();
        if (service == null) {
            symbolsLoading = false;
            helpersLoading = false;
            refreshLearn();
            return;
        }
        Locale locale = appearance.settings().language().locale();
        symbolsLoading = true;
        helpersLoading = true;
        helperError = false;
        editorialPages.clear();
        catalogError = null;
        try {
            var editorial = DocumentationEditorialCatalog.load();
            for (var entry : editorial)
                editorialPages.add(
                        new Page(
                                "doc:page/" + encode(entry.id()),
                                entry.title(),
                                entry.origin(),
                                entry.markdown()));
        } catch (java.io.IOException error) {
            catalogError = appearance.text("code.docs.catalogError") + " " + error.getMessage();
        }
        pages.clear();
        pages.addAll(editorialPages);
        pages.addAll(helperPages);
        refreshLearn();
        CompletableFuture.supplyAsync(
                        () -> service.documentationSymbols(locale, () -> request != generation),
                        executor)
                .thenCompose(stage -> stage)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (appearance.isClosed() || request != generation) return;
                            symbolsLoading = false;
                            if (failure != null
                                    || result.status()
                                            != ProjectLanguageService.SymbolStatus.READY) {
                                symbols = List.of();
                                symbolStatus = appearance.text("code.docs.symbolsUnavailable");
                            } else {
                                symbols = result.symbols();
                                if (previewRequest != null) previewIdentity(previewRequest);
                                symbolStatus =
                                        result.partial()
                                                ? appearance.text("code.docs.symbolsPartial")
                                                : null;
                            }
                            updateLearnGroups();
                            if (pendingContext != null) {
                                var pending = pendingContext;
                                pendingContext = null;
                                if (failure == null
                                        && result.status()
                                                == ProjectLanguageService.SymbolStatus.READY)
                                    openTargets(pending);
                                else
                                    setCenter(
                                            new Label(
                                                    appearance.text(
                                                            "code.docs.symbolsUnavailable")));
                            } else if (pendingSymbol != null) {
                                String pending = pendingSymbol;
                                pendingSymbol = null;
                                openLink(pending);
                            } else refreshView();
                        }));
        CompletableFuture.supplyAsync(service::authoringHelpers, executor)
                .thenCompose(stage -> stage)
                .thenCompose(items -> {
                    var futures =
                            items.stream()
                                    .map(item ->
                                            CompletableFuture.supplyAsync(
                                                            () ->
                                                                    service.authoringResource(
                                                                            item.resource(),
                                                                            locale,
                                                                            item.original()),
                                                            executor)
                                                    .thenCompose(stage -> stage)
                                                    .thenApply(text ->
                                                            new Page(
                                                                    destination(item),
                                                                    text.lines()
                                                                            .findFirst()
                                                                            .orElse("")
                                                                            .replaceFirst(
                                                                                    "^#+\\s*", ""),
                                                                    item.resource().module(),
                                                                    text))
                                                    .toCompletableFuture())
                                    .toList();
                    return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                            .thenApply(ignored ->
                                    futures.stream().map(CompletableFuture::join).toList());
                })
                .whenComplete((loaded, failure) ->
                        Platform.runLater(() -> {
                            if (appearance.isClosed() || request != generation) return;
                            helpersLoading = false;
                            helperError = failure != null;
                            if (loaded != null) {
                                helperPages.clear();
                                helperPages.addAll(loaded);
                            }
                            pages.clear();
                            pages.addAll(editorialPages);
                            pages.addAll(helperPages);
                            updateLearnGroups();
                            refreshView();
                        }));
    }

    private void open(String destination) {
        open(destination, null);
    }

    private void open(String destination, ProjectLanguageService.DefinitionTarget selected) {
        if (destination == null) return;
        clearPending();
        previewing = false;
        saveScroll();
        while (visits.size() > current + 1) visits.removeLast();
        var visit = new Visit(destination);
        visit.selected = selected;
        if (destination.equals(LEARN)) visit.learnTab = selectedLearnTab;
        visits.add(visit);
        current = visits.size() - 1;
        rememberRecent(visit);
        render();
    }

    private void rememberRecent(Visit visit) {
        if (visit.destination.equals(LEARN)
                || visit.destination.equals(SEARCH)
                || page(visit.destination, visit.selected) == null) return;
        String base = visit.destination.split("#", 2)[0];
        recent.removeIf(item ->
                item.destination.split("#", 2)[0].equals(base)
                        && sameTarget(item.selected, visit.selected));
        recent.addFirst(visit);
    }

    private static boolean sameTarget(
            ProjectLanguageService.DefinitionTarget first,
            ProjectLanguageService.DefinitionTarget second) {
        if (first == null || second == null) return first == second;
        return first.request().equals(second.request())
                && first.id().equals(second.id())
                && first.path().equals(second.path())
                && first.start().equals(second.start());
    }

    private void saveScroll() {
        if (reading && getCenter() == reader) visits.get(current).scroll = reader.getVvalue();
    }

    private Page page(String destination) {
        return page(destination, visits.get(current).selected);
    }

    private Page page(String destination, ProjectLanguageService.DefinitionTarget selected) {
        int hash = destination.indexOf('#');
        String base = hash < 0 ? destination : destination.substring(0, hash);
        var found =
                pages.stream().filter(p -> p.destination().equals(base)).findFirst().orElse(null);
        if (found != null) return found;
        var available = new ArrayList<>(symbols);
        available.addAll(contextual.values());
        var matches =
                available.stream().filter(item -> symbolDestination(item).equals(base)).toList();
        var symbol =
                selected == null
                        ? (matches.size() == 1 ? matches.getFirst() : null)
                        : matches.stream()
                                .filter(item ->
                                        item.target().request().equals(selected.request())
                                                && item.target().id().equals(selected.id())
                                                && item.target().path().equals(selected.path())
                                                && item.target().start().equals(selected.start()))
                                .findFirst()
                                .orElse(null);
        return symbol == null
                ? null
                : new Page(
                        base,
                        symbol.qualifiedName() + " " + symbol.detail(),
                        symbol.origin(),
                        symbol.markdown() == null || symbol.markdown().isBlank()
                                ? appearance.text("code.docs.noDocumentation")
                                : symbol.markdown());
    }

    private void refreshView() {
        if (previewing || pendingSymbol != null || pendingContext != null) return;
        switch (view) {
            case READING -> {
                saveScroll();
                render();
            }
            case HISTORY -> showHistory();
            case FAVORITES -> showFavorites();
            case SEARCH -> showSearch(false);
            case CANDIDATES -> {}
        }
    }

    private void refreshLearn() {
        if (!previewing
                && view == View.READING
                && pendingSymbol == null
                && pendingContext == null
                && visits.get(current).destination.equals(LEARN)) {
            showLearnGroups(false);
        }
    }

    private void updateLearnGroups() {
        var groups =
                new java.util.TreeMap<String, List<LearnItem>>(
                        Comparator.comparingInt(CodeDocumentationBrowser::groupOrder)
                                .thenComparing(String.CASE_INSENSITIVE_ORDER)
                                .thenComparing(Comparator.naturalOrder()));
        groups.put("project", new ArrayList<>());
        for (var symbol : symbols) {
            if (!symbol.publicApi() || symbol.markdown() == null || symbol.markdown().isBlank())
                continue;
            var item =
                    new Page(
                            symbolDestination(symbol),
                            symbol.qualifiedName() + " " + symbol.detail(),
                            symbol.origin(),
                            symbol.markdown());
            groups.computeIfAbsent(groupFor(symbol.origin()), ignored -> new ArrayList<>())
                    .add(new LearnItem(item, symbol));
        }
        learnGroups.clear();
        learnGroups.putAll(groups);
    }

    private static int groupOrder(String group) {
        if (group.equalsIgnoreCase("sdk")) return 0;
        if (group.equalsIgnoreCase("core")) return 1;
        return 2;
    }

    private static String groupFor(String origin) {
        String group = origin;
        if (origin.startsWith("@")) {
            int colon = origin.indexOf(':');
            if (colon > 1) group = origin.substring(1, colon);
        }
        if (group.equalsIgnoreCase("sdk")) return "sdk";
        if (group.equalsIgnoreCase("core")) return "core";
        if (group.equalsIgnoreCase("project")) return "project";
        return group;
    }

    private String groupTitle(String group) {
        if (group.equalsIgnoreCase("sdk")) return "SDK";
        if (group.equalsIgnoreCase("core")) return "Core";
        if (group.equalsIgnoreCase("project")) return appearance.text("code.docs.group.project");
        return group;
    }

    private ToggleButton learnDivider(String group, boolean selected) {
        var button = new ToggleButton(groupTitle(group));
        button.setId("code-documentation-group-" + group);
        button.getStyleClass().add("code-documentation-divider");
        String color =
                switch (group) {
                    case "sdk" -> "source";
                    case "core" -> "module";
                    case "project" -> "surface";
                    default -> Math.floorMod(group.hashCode(), 2) == 0 ? "folder" : "support";
                };
        button.getStyleClass().add("code-documentation-group-" + color);
        button.setGraphic(CodeIcon.FILES.graphic(appearance));
        button.setMaxWidth(Double.MAX_VALUE);
        button.setSelected(selected);
        button.setOnAction(event -> {
            selectedLearnGroup = group;
            showLearnGroups(true);
        });
        return button;
    }

    private void showLearnGroups(boolean focusDivider) {
        String active =
                learnGroups.containsKey(selectedLearnGroup)
                        ? selectedLearnGroup
                        : learnGroups.keySet().stream().findFirst().orElse(null);
        var list = new ListView<LearnItem>();
        list.setId("code-documentation-learn");
        list.setMinHeight(0);
        list.getStyleClass().addAll("code-documentation-list", "learn-content-list");
        if (active != null) list.getItems().setAll(learnGroups.get(active));
        list.setPlaceholder(
                new Label(symbolsLoading ? "" : appearance.text("code.docs.noPublicSymbols")));
        activate(list, item -> open(item.page().destination(), item.target()));

        var groups = new VBox();
        groups.setId("code-documentation-groups");
        var loading =
                symbolsLoading ? loadingIndicator("code-documentation-reference-loading") : null;
        if (loading != null) groups.getChildren().add(loading);
        list.fixedCellSizeProperty()
                .bind(
                        javafx.beans.binding.Bindings.createDoubleBinding(
                                () -> 30.0 * appearance.settings().scale(),
                                appearance.settingsProperty()));
        list.minHeightProperty().bind(list.fixedCellSizeProperty().add(2));
        list.prefHeightProperty()
                .bind(
                        list.fixedCellSizeProperty()
                                .multiply(Math.max(1, list.getItems().size()))
                                .add(2));
        var activeDivider = active == null ? null : learnDivider(active, true);
        if (activeDivider != null) groups.getChildren().add(activeDivider);
        groups.getChildren().add(list);
        var others = new VBox();
        for (var group : learnGroups.keySet()) {
            if (!group.equals(active)) others.getChildren().add(learnDivider(group, false));
        }
        if (!others.getChildren().isEmpty()) {
            var scroll = new ScrollPane(others);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.minHeightProperty()
                    .bind(
                            javafx.beans.binding.Bindings.createDoubleBinding(
                                    () -> {
                                        double available =
                                                groups.getHeight()
                                                        - groups.getInsets().getTop()
                                                        - groups.getInsets().getBottom()
                                                        - list.getMinHeight()
                                                        - (activeDivider == null
                                                                ? 0
                                                                : activeDivider.getHeight())
                                                        - (loading == null
                                                                ? 0
                                                                : loading.getHeight());
                                        return Math.max(
                                                0, Math.min(others.getHeight() + 2, available));
                                    },
                                    groups.heightProperty(),
                                    groups.insetsProperty(),
                                    others.heightProperty(),
                                    list.minHeightProperty(),
                                    activeDivider == null
                                            ? groups.heightProperty()
                                            : activeDivider.heightProperty(),
                                    loading == null
                                            ? groups.heightProperty()
                                            : loading.heightProperty()));
            scroll.prefHeightProperty().bind(others.heightProperty().add(2));
            groups.getChildren().add(scroll);
        }
        var helperStatus = new Label(appearance.text("code.helpers.error"));
        helperStatus.getStyleClass().add("code-documentation-status");
        helperStatus.setWrapText(true);
        helperStatus.setVisible(helperError);
        helperStatus.managedProperty().bind(helperStatus.visibleProperty());
        var trails = new ListView<Page>();
        trails.setId("code-documentation-trails");
        trails.setMinSize(0, 0);
        trails.getStyleClass().addAll("code-documentation-list", "learn-content-list");
        trails.getItems().setAll(pages);
        trails.setCellFactory(view ->
                new javafx.scene.control.ListCell<>() {
                    @Override
                    protected void updateItem(Page article, boolean empty) {
                        super.updateItem(article, empty);
                        setText(empty || article == null ? null : article.title());
                    }
                });
        trails.setPlaceholder(
                new Label(helpersLoading ? "" : appearance.text("code.docs.noArticles")));
        activate(trails, article -> open(article.destination()));
        var trailsContent = new VBox(helperStatus);
        if (helpersLoading)
            trailsContent.getChildren().add(loadingIndicator("code-documentation-trails-loading"));
        trailsContent.getChildren().add(trails);
        VBox.setVgrow(trails, javafx.scene.layout.Priority.ALWAYS);

        var referenceTab = new Tab(appearance.text("code.docs.reference"), groups);
        referenceTab.setId("code-documentation-reference-tab");
        referenceTab.setTooltip(new Tooltip(referenceTab.getText()));
        var trailsTab = new Tab(appearance.text("code.docs.trails"), trailsContent);
        trailsTab.setId("code-documentation-trails-tab");
        trailsTab.setTooltip(new Tooltip(trailsTab.getText()));
        var tabs = new TabPane(referenceTab, trailsTab);
        tabs.setId("code-documentation-tabs");
        tabs.getStyleClass().addAll("code-document-tabs", "code-documentation-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.setMinSize(0, 0);
        tabs.getSelectionModel().select(visits.get(current).learnTab);
        tabs.getSelectionModel()
                .selectedIndexProperty()
                .addListener((observable, old, selected) -> {
                    if (selected.intValue() >= 0) {
                        clearPending();
                        selectedLearnTab = selected.intValue();
                        if (visits.get(current).destination.equals(LEARN))
                            visits.get(current).learnTab = selectedLearnTab;
                    }
                });
        setCenter(tabs);
        if (focusDivider && activeDivider != null)
            Platform.runLater(() -> {
                if (getCenter() == tabs) activeDivider.requestFocus();
            });
    }

    private HBox loadingIndicator(String id) {
        var progress = new ProgressIndicator();
        progress.setId(id);
        progress.setPrefSize(16, 16);
        progress.setMaxSize(16, 16);
        progress.setAccessibleText(appearance.text("code.docs.loading"));
        var label = new Label(appearance.text("code.docs.loading"));
        var loading = new HBox(6, progress, label);
        loading.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        return loading;
    }

    private void render() {
        previewSymbol = null;
        previewRequest = null;
        reading = true;
        view = View.READING;
        updateStatus();
        var visit = visits.get(current);
        if (visit.destination.equals(SEARCH)) {
            showSearch();
            return;
        }
        if (visit.destination.equals(LEARN)) {
            selectedLearnTab = visit.learnTab;
            showLearnGroups(false);
        } else {
            var page = page(visit.destination);
            if (page == null) {
                setCenter(
                        new Label(appearance.text("code.docs.missing") + " " + visit.destination));
            } else {
                var favorite = new Button();
                boolean saved = favorites.contains(visit.destination);
                configureButton(
                        favorite,
                        "favorite-toggle",
                        saved ? CodeIcon.BOOKMARK_FILLED : CodeIcon.BOOKMARK,
                        saved ? "code.docs.unfavorite" : "code.docs.favorite");
                favorite.setOnAction(e -> {
                    if (!favorites.remove(visit.destination)) favorites.add(visit.destination);
                    saveFavorites();
                    render();
                });
                var markdown = MarkdownView.createInteractive(page.text(), this::openLink);
                int hash = visit.destination.indexOf('#');
                String anchor = hash < 0 ? null : visit.destination.substring(hash + 1);
                if (anchor != null && markdown.anchor(anchor).isEmpty()) {
                    setCenter(new Label(appearance.text("code.docs.missingAnchor") + " " + anchor));
                    buttons();
                    return;
                }
                var article = new VBox(4);
                article.getStyleClass().add("code-documentation-article");
                String first = page.text().stripLeading().lines().findFirst().orElse("");
                String heading = first.replaceFirst("^#{1,6}\\s+", "").strip();
                if (heading.equals(page.title().strip())
                        && first.startsWith("#")
                        && !markdown.node().getChildren().isEmpty()) {
                    var headingNode = markdown.node().getChildren().removeFirst();
                    article.getChildren().add(headingNode);
                } else {
                    var title = new Label(page.title());
                    title.getStyleClass().add("code-documentation-heading");
                    title.setWrapText(true);
                    article.getChildren().add(title);
                }
                article.getChildren().addAll(favorite, markdown.node());
                reader.setContent(article);
                setCenter(reader);
                Platform.runLater(() -> {
                    if (getCenter() != reader || visits.get(current) != visit) return;
                    if (anchor != null && visit.scroll == 0)
                        markdown.anchor(anchor)
                                .ifPresent(target -> {
                                    var bounds =
                                            reader.getContent()
                                                    .sceneToLocal(
                                                            target.localToScene(
                                                                    target.getBoundsInLocal()));
                                    double extent =
                                            reader.getContent().getBoundsInLocal().getHeight()
                                                    - reader.getViewportBounds().getHeight();
                                    if (extent > 0)
                                        reader.setVvalue(
                                                Math.max(
                                                        0, Math.min(1, bounds.getMinY() / extent)));
                                });
                    else reader.setVvalue(visit.scroll);
                });
            }
        }
        buttons();
    }

    private static String decode(String value) {
        try {
            return java.net.URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return value;
        }
    }

    void openLink(String destination) {
        clearPending();
        if (destination.startsWith("#")) {
            if (previewSymbol != null) {
                var symbol = previewSymbol;
                previewSymbol = null;
                open(symbolDestination(symbol) + destination, symbol.target());
            } else if (previewing) {
                setCenter(new Label(appearance.text("code.docs.missing") + " " + destination));
                previewing = false;
            } else {
                String base = visits.get(current).destination.split("#", 2)[0];
                open(base + destination, visits.get(current).selected);
            }
        } else if (destination.startsWith("doc:symbol/") || destination.startsWith("symbol:")) {
            boolean navigate = destination.startsWith("symbol:");
            if (symbolsLoading) {
                pendingSymbol = destination;
                setCenter(new Label(appearance.text("code.docs.loading")));
                return;
            }
            String rest =
                    destination.substring(navigate ? "symbol:".length() : "doc:symbol/".length());
            int hash = rest.indexOf('#');
            if (navigate && hash >= 0) {
                setCenter(new Label(appearance.text("code.docs.missing") + " " + destination));
                return;
            }
            String suffix = hash < 0 ? "" : "#" + encode(decode(rest.substring(hash + 1)));
            if (hash >= 0) rest = rest.substring(0, hash);
            int slash = rest.indexOf('/');
            if (slash < 1 || slash == rest.length() - 1 || rest.indexOf('/', slash + 1) >= 0) {
                setCenter(new Label(appearance.text("code.docs.missing") + " " + destination));
                return;
            }
            String doc =
                    "doc:symbol/"
                            + encode(decode(rest.substring(0, slash)))
                            + "/"
                            + encode(decode(rest.substring(slash + 1)));
            var available = new ArrayList<>(symbols);
            available.addAll(contextual.values());
            var matches =
                    available.stream().filter(item -> symbolDestination(item).equals(doc)).toList();
            if (matches.size() == 1) {
                var item = matches.getFirst();
                if (navigate) definition.accept(item.target());
                else open(doc + suffix, item.target());
            } else if (matches.size() > 1) choose(matches, navigate, suffix);
            else setCenter(new Label(appearance.text("code.docs.missing") + " " + destination));
        } else if (destination.startsWith("doc:page/")) {
            String rest = destination.substring("doc:page/".length());
            int hash = rest.indexOf('#');
            String id = hash < 0 ? rest : rest.substring(0, hash);
            String suffix = hash < 0 ? "" : "#" + encode(decode(rest.substring(hash + 1)));
            open("doc:page/" + encode(decode(id)) + suffix);
        } else {
            setCenter(new Label(appearance.text("code.docs.missing") + " " + destination));
        }
    }

    private <T> void activate(ListView<T> list, java.util.function.Consumer<T> action) {
        Runnable open =
                () -> {
                    var selected = list.getSelectionModel().getSelectedItem();
                    if (selected != null) action.accept(selected);
                };
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) open.run();
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                open.run();
                e.consume();
            }
        });
    }

    private String label(String destination) {
        if (destination.equals(LEARN)) return "Learn";
        if (destination.equals(SEARCH)) return appearance.text("code.docs.search");
        var page = page(destination);
        return page == null ? destination : page.toString();
    }

    private void rememberFocus() {
        if (reading && getScene() != null) originFocus = getScene().getFocusOwner();
    }

    private void showHistory() {
        rememberFocus();
        saveScroll();
        endPreview();
        reading = false;
        view = View.HISTORY;
        updateStatus();
        var list = new ListView<Visit>();
        list.setId("code-documentation-recent-list");
        list.getStyleClass().add("code-documentation-list");
        list.getItems().setAll(recent);
        list.setPlaceholder(new Label(appearance.text("code.docs.noRecent")));
        list.setCellFactory(ignored ->
                new javafx.scene.control.ListCell<>() {
                    @Override
                    protected void updateItem(Visit item, boolean empty) {
                        super.updateItem(item, empty);
                        var page = item == null ? null : page(item.destination, item.selected);
                        setText(
                                empty || item == null
                                        ? null
                                        : page == null ? item.destination : page.toString());
                    }
                });
        activate(list, item -> open(item.destination, item.selected));
        var heading = new Label(appearance.text("code.docs.history"));
        heading.getStyleClass().add("code-documentation-heading");
        var content = new VBox(heading, list);
        VBox.setVgrow(list, javafx.scene.layout.Priority.ALWAYS);
        setCenter(content);
        buttons();
    }

    private void showFavorites() {
        rememberFocus();
        saveScroll();
        endPreview();
        reading = false;
        view = View.FAVORITES;
        updateStatus();
        var list = new ListView<String>();
        list.getItems().setAll(favorites);
        list.setId("code-documentation-favorites-list");
        list.getStyleClass().add("code-documentation-list");
        list.setCellFactory(ignored ->
                new javafx.scene.control.ListCell<>() {
                    @Override
                    protected void updateItem(String item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(empty || item == null ? null : label(item));
                    }
                });
        activate(list, this::openLink);
        var remove = new Button(appearance.text("code.docs.unfavorite"));
        remove.setId("code-documentation-favorite-remove");
        remove.setOnAction(e -> {
            var selected = list.getSelectionModel().getSelectedItem();
            favorites.remove(selected);
            saveFavorites();
            list.getItems().remove(selected);
        });
        var content = new VBox(list, remove);
        VBox.setVgrow(list, javafx.scene.layout.Priority.ALWAYS);
        setCenter(content);
        buttons();
    }

    private void showSearch() {
        showSearch(true);
    }

    private void showSearch(boolean focus) {
        rememberFocus();
        saveScroll();
        endPreview();
        reading = false;
        view = View.SEARCH;
        Visit searchVisit =
                visits.get(current).destination.equals(SEARCH) ? visits.get(current) : null;
        if (searchVisit != null) {
            searchText = searchVisit.query;
            searchSelection = searchVisit.selection;
        }
        updatingSearch = true;
        search.setText(searchText);
        updatingSearch = false;
        updateStatus();
        var results = new ListView<LearnItem>();
        results.setId("code-documentation-search-results");
        results.getStyleClass().add("code-documentation-list");
        refreshSearch =
                () -> {
                    searchText = search.getText();
                    if (searchVisit != null) searchVisit.query = searchText;
                    String query = searchText.toLowerCase(Locale.ROOT);
                    var found =
                            java.util.stream.Stream.concat(
                                            pages.stream().map(page -> new LearnItem(page, null)),
                                            learnGroups.values().stream().flatMap(List::stream))
                                    .filter(item ->
                                            (item.page().title() + "\n" + item.page().text())
                                                    .toLowerCase(Locale.ROOT)
                                                    .contains(query))
                                    .sorted(
                                            Comparator.comparing(
                                                    item -> !item.matchesTitle(searchText)))
                                    .toList();
                    results.getItems().setAll(found);
                };
        results.getSelectionModel()
                .selectedIndexProperty()
                .addListener((o, a, b) -> {
                    searchSelection = b.intValue();
                    if (searchVisit != null) searchVisit.selection = searchSelection;
                });
        activate(
                results,
                item -> {
                    if (!visits.get(current).destination.equals(SEARCH)) {
                        while (visits.size() > current + 1) visits.removeLast();
                        var searchState = new Visit(SEARCH);
                        searchState.query = searchText;
                        searchState.selection = searchSelection;
                        searchState.listScroll = searchBar == null ? 0 : searchBar.getValue();
                        visits.add(searchState);
                        current = visits.size() - 1;
                    }
                    open(item.page().destination(), item.target());
                });
        int selected = searchSelection;
        refreshSearch.run();
        if (selected >= 0) {
            results.getSelectionModel().select(selected);
            results.scrollTo(selected);
        }
        var content = new VBox(results);
        VBox.setVgrow(results, javafx.scene.layout.Priority.ALWAYS);
        setCenter(content);
        Platform.runLater(() -> {
            var bar =
                    results.lookupAll(".scroll-bar").stream()
                            .filter(n ->
                                    n instanceof javafx.scene.control.ScrollBar b
                                            && b.getOrientation()
                                                    == javafx.geometry.Orientation.VERTICAL)
                            .findFirst();
            searchBar = bar.isPresent() ? (javafx.scene.control.ScrollBar) bar.get() : null;
            if (searchBar != null && searchVisit != null) {
                searchBar.setValue(searchVisit.listScroll);
                searchBar
                        .valueProperty()
                        .addListener((o, a, b) -> searchVisit.listScroll = b.doubleValue());
            }
        });
        if (focus) search.requestFocus();
        buttons();
    }

    private void buttons() {
        back.setDisable(current <= 0);
        forward.setDisable(current + 1 >= visits.size());
    }
}
