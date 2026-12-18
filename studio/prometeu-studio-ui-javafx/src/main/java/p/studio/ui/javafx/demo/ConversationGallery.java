package p.studio.ui.javafx.demo;

import javafx.animation.*;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.*;

/** A deterministic, backend-free specimen of the same component used by the AI tab. */
final class ConversationGallery extends VBox {
    private final StudioConversation conversation;
    private final AppearanceContext context;
    private final Timeline timer;
    private Conversation model;
    private int frame, position;
    private String introduction, continuation;

    ConversationGallery(AppearanceContext context) {
        super(12);
        this.context = context;
        conversation = new StudioConversation(context);
        conversation.setId("gallery-conversation");
        conversation.setPrefHeight(520);
        conversation.setMinHeight(320);
        timer = new Timeline(new KeyFrame(Duration.millis(70), event -> tick()));
        timer.setCycleCount(Animation.INDEFINITE);
        var replay = new StudioButton(context, "conversation.demo", false);
        replay.setId("gallery-conversation-replay");
        replay.setOnAction(event -> begin(true));
        getChildren()
                .addAll(
                        new StudioText(context, "conversation.gallery").title(),
                        replay,
                        conversation);
        context.onClose(timer::stop);
        begin(false);
    }

    private void begin(boolean streaming) {
        timer.stop();
        model = new Conversation();
        frame = 0;
        position = 0;
        introduction = context.text("conversation.sample.intro");
        continuation = context.text("conversation.sample.after");
        model.begin(context.text("conversation.sample.user"));
        model.delivered();
        conversation.show(model);
        if (streaming) timer.playFromStart();
        else {
            model.text(introduction);
            tool("failed", context.text("conversation.sample.failure"));
            model.text(continuation);
            model.finish("done", "");
            conversation.show(model);
        }
    }

    private void tool(String state, String output) {
        model.tool(
                "checks",
                context.text("conversation.sample.tool"),
                "execute",
                state,
                "./gradlew test",
                output,
                null);
    }

    private void tick() {
        if (frame == 0) {
            int end = Math.min(introduction.length(), position + 8);
            model.text(introduction.substring(position, end));
            position = end;
            if (position == introduction.length()) {
                tool("pending", null);
                frame = 1;
            }
        } else if (frame < 12) {
            if (frame == 2) tool("in_progress", null);
            frame++;
        } else if (frame == 12) {
            tool("failed", context.text("conversation.sample.failure"));
            position = 0;
            frame++;
        } else {
            int end = Math.min(continuation.length(), position + 8);
            model.text(continuation.substring(position, end));
            position = end;
            if (position == continuation.length()) {
                model.finish("done", "");
                timer.stop();
            }
        }
        conversation.show(model);
    }
}
