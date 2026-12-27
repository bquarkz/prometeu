package p.studio.language.internal;

import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.*;
import p.studio.language.api.*;

final class FrontendCompletionLanguage implements CompletionLanguage {
    private final FrontendCompletionProvider provider;

    FrontendCompletionLanguage(FrontendCompletionProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public boolean triggersAutomatically(int codePoint) {
        return provider.triggersAutomatically(codePoint);
    }

    @Override
    public Set<String> triggerCharacters() {
        return Set.copyOf(provider.triggerCharacters());
    }

    @Override
    public CompletionResult complete(CompletionRequest request, BooleanSupplier cancelled) {
        try {
            if (cancelled.getAsBoolean()) return empty(request, CompletionStatus.CANCELLED);
            var sources = request.sources();
            var input =
                    new FrontendHighlightSnapshot(
                            FrontendHighlightLanguage.source(sources.document()),
                            sources.sources().stream()
                                    .map(FrontendHighlightLanguage::source)
                                    .toList(),
                            sources.contextIdentity());
            var result =
                    provider.complete(
                            new FrontendCompletionRequest(
                                    input,
                                    request.caretUtf16(),
                                    request.anchorUtf16(),
                                    FrontendCompletionTrigger.valueOf(request.trigger().name()),
                                    request.contextComplete()),
                            cancelled);
            if (cancelled.getAsBoolean()) return empty(request, CompletionStatus.CANCELLED);
            return new CompletionResult(
                    CompletionStatus.valueOf(result.status().name()),
                    result.prefixStartUtf16(),
                    result.prefixEndUtf16(),
                    result.items().stream()
                            .map(item ->
                                    new CompletionItem(
                                            item.id(),
                                            item.label(),
                                            item.detail(),
                                            edit(item.enter()),
                                            edit(item.tab())))
                            .toList());
        } catch (java.util.concurrent.CancellationException ex) {
            return empty(request, CompletionStatus.CANCELLED);
        } catch (RuntimeException ex) {
            return empty(request, CompletionStatus.FAILED);
        }
    }

    private static CompletionResult empty(CompletionRequest request, CompletionStatus status) {
        return new CompletionResult(
                status, request.caretUtf16(), request.caretUtf16(), java.util.List.of());
    }

    private static CompletionEdit edit(FrontendCompletionEdit edit) {
        return new CompletionEdit(
                edit.startUtf16(), edit.endUtf16(), edit.text(), edit.caretAfterUtf16());
    }
}
