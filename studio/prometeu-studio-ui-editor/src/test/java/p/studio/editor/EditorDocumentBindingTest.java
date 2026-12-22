package p.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import org.junit.jupiter.api.Test;

class EditorDocumentBindingTest {
    @Test
    void editorConnectsDocumentInBothDirectionsAndCanDisconnect() throws Exception {
        var ready = new CompletableFuture<Void>();
        Thread.ofPlatform().daemon().start(() -> Platform.startup(() -> ready.complete(null)));
        ready.get(15, TimeUnit.SECONDS);
        var done = new CompletableFuture<Void>();
        Platform.runLater(() -> {
            try {
                var document = new MemoryEditorDocument();
                var area = new StudioEditorArea(4);
                var binding = new EditorDocumentBinding(area, document);
                binding.connect();
                assertEquals("hello", area.getText());
                area.appendText(" world");
                assertEquals("hello world", document.snapshot().text());
                document.replace(1, 5, 11, "!");
                Platform.runLater(() -> {
                    try {
                        assertEquals("hello!", area.getText());
                        binding.close();
                        document.replace(2, 5, 6, "?");
                        Platform.runLater(() -> {
                            try {
                                assertEquals("hello!", area.getText());
                                var racing = new MemoryEditorDocument();
                                racing.changeBeforeObservation = true;
                                var racingArea = new StudioEditorArea(4);
                                var racingBinding = new EditorDocumentBinding(racingArea, racing);
                                racingBinding.connect();
                                Platform.runLater(() -> {
                                    try {
                                        assertEquals("hello!", racingArea.getText());
                                        racing.rejectNext = true;
                                        racingArea.appendText("bad");
                                        Platform.runLater(() -> {
                                            try {
                                                assertEquals("hello!", racingArea.getText());
                                                assertEquals("hello!", racing.snapshot().text());
                                                racing.rejectWithSnapshot = true;
                                                racingArea.appendText("bad");
                                                Platform.runLater(() -> {
                                                    try {
                                                        assertEquals(
                                                                "hello!", racingArea.getText());
                                                        assertEquals(
                                                                "hello!", racing.snapshot().text());
                                                        racingBinding.close();
                                                        done.complete(null);
                                                    } catch (Throwable failure) {
                                                        done.completeExceptionally(failure);
                                                    }
                                                });
                                            } catch (Throwable failure) {
                                                done.completeExceptionally(failure);
                                            }
                                        });
                                    } catch (Throwable failure) {
                                        done.completeExceptionally(failure);
                                    }
                                });
                            } catch (Throwable failure) {
                                done.completeExceptionally(failure);
                            }
                        });
                    } catch (Throwable failure) {
                        done.completeExceptionally(failure);
                    }
                });
            } catch (Throwable failure) {
                done.completeExceptionally(failure);
            }
        });
        try {
            done.get(15, TimeUnit.SECONDS);
        } finally {
            Platform.exit();
        }
    }
}
