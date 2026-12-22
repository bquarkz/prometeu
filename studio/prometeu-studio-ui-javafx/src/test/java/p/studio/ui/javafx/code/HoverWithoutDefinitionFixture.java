package p.studio.ui.javafx.code;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.event.MouseOverTextEvent;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectLanguageService;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Desktop fixture for a provider that supports hover independently of definition. */
public final class HoverWithoutDefinitionFixture {
    public final CountDownLatch displayed = new CountDownLatch(1);
    public final CompletableFuture<ProjectLanguageService.DefinitionResult> deferred =
            new CompletableFuture<>();
    private final CodeLanguagePresentation presentation;
    private final CodeArea area;
    private final Stage stage;

    public HoverWithoutDefinitionFixture(AppearanceContext appearance, int mode) {
        area = new CodeArea("symbol");
        stage = new Stage();
        stage.setScene(new Scene(new VBox(area), 500, 300));
        stage.show();
        var format =
                new ProjectSourceReader.Format(
                        false, ProjectSourceReader.LineEndings.NONE, false, "hash", 6);
        var source =
                new ProjectSourceReader.Snapshot(
                        "source",
                        "main.pbs",
                        ProjectSourceReader.Origin.PROJECT,
                        "pbs",
                        "symbol",
                        format);
        var view =
                new ProjectLanguageService.ReadOnlyView() {
                    @Override
                    public ProjectLanguageService.ViewPresentation presentation() {
                        return new ProjectLanguageService.ViewPresentation(
                                List.of(), List.of(), true);
                    }

                    @Override
                    public CompletionStage<Optional<String>> hover(
                            ProjectLanguageService.Position position) {
                        return CompletableFuture.completedFuture(Optional.of("Independent hover"));
                    }

                    @Override
                    public CompletionStage<ProjectLanguageService.DefinitionResult> definition(
                            ProjectLanguageService.Position position, BooleanSupplier cancelled) {
                        return mode == 1
                                ? deferred
                                : mode == 2
                                        ? CompletableFuture.completedFuture(
                                                new ProjectLanguageService.DefinitionResult(
                                                        ProjectLanguageService.DefinitionStatus
                                                                .UNAVAILABLE))
                                        : ProjectLanguageService.ReadOnlyView.super.definition(
                                                position, cancelled);
                    }

                    @Override
                    public void close() {}
                };
        var service =
                new ProjectLanguageService() {
                    @Override
                    public CompletionStage<Result> query(Request request) {
                        return CompletableFuture.failedFuture(new UnsupportedOperationException());
                    }

                    @Override
                    public CompletionStage<Optional<ReadOnlyView>> openView(
                            ProjectSourceReader.Request request,
                            ProjectSourceReader.Snapshot snapshot,
                            BooleanSupplier cancelled) {
                        return CompletableFuture.completedFuture(Optional.of(view));
                    }
                };
        presentation = new CodeLanguagePresentation(appearance, () -> {});
        presentation.configureDocumentation(
                (text, request) -> {
                    if (text.equals("Independent hover")) displayed.countDown();
                    return true;
                },
                request -> {},
                () -> {},
                () -> {},
                request -> {},
                link -> {},
                () -> {},
                () -> {});
        presentation.configure(Runnable::run, () -> service);
        var editor =
                new CodeLanguagePresentation.Editor(
                        area,
                        new ProjectSourceReader.FileEntry("main.pbs"),
                        source,
                        null,
                        () -> null,
                        true,
                        () -> {});
        presentation.observe(editor);
        presentation.activate(editor);
    }

    public boolean missingEditorHasNoReferences() {
        return presentation.references(null) == null;
    }

    public void hover() {
        area.fireEvent(MouseOverTextEvent.beginAt(area.localToScreen(10, 10), 1));
    }

    public void close() {
        presentation.close();
        stage.close();
    }
}
