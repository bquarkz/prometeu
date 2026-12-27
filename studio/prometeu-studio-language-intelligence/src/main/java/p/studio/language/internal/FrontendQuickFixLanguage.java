package p.studio.language.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendQuickFixProvider;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.QuickFix;
import p.studio.language.api.QuickFixLanguage;
import p.studio.language.api.QuickFixResult;

record FrontendQuickFixLanguage(FrontendQuickFixProvider provider) implements QuickFixLanguage {
    @Override
    public QuickFixResult resolve(
            HighlightSource source, List<Diagnostic> diagnostics, BooleanSupplier cancelled) {
        check(cancelled);
        if (source.readOnly())
            return new QuickFixResult(QuickFixResult.Status.UNAVAILABLE, List.of());
        var problems = new LinkedHashMap<FrontendQuickFixProvider.Problem, Diagnostic>();
        for (var diagnostic : diagnostics) {
            check(cancelled);
            var location = diagnostic.location().orElse(null);
            if (location == null
                    || !location.path().equals(source.path())
                    || !diagnostic.sourcePath().equals(source.path())
                    || !diagnostic.origin().equals(source.origin())
                    || !boundary(source.text(), location.startOffset())
                    || !boundary(source.text(), location.endOffset())) continue;
            var problem =
                    new FrontendQuickFixProvider.Problem(
                            problems.size(),
                            diagnostic.identity(),
                            diagnostic.code(),
                            diagnostic.phase(),
                            diagnostic.messageTemplate(),
                            diagnostic.parameters(),
                            location.startOffset(),
                            location.endOffset());
            problems.put(problem, diagnostic);
        }
        if (problems.isEmpty())
            return new QuickFixResult(QuickFixResult.Status.COMPLETE, List.of());
        var result =
                provider.resolve(
                        FrontendHighlightLanguage.source(source),
                        List.copyOf(problems.keySet()),
                        cancelled);
        check(cancelled);
        var status = QuickFixResult.Status.valueOf(result.status().name());
        if (status != QuickFixResult.Status.COMPLETE) return new QuickFixResult(status, List.of());
        var fixes = new ArrayList<QuickFix>();
        for (var repair : result.repairs()) {
            check(cancelled);
            var matching = problems.get(repair.problem());
            if (matching == null
                    || repair.title() == null
                    || repair.title().isBlank()
                    || repair.replacement() == null
                    || repair.endUtf16() < repair.startUtf16()
                    || !boundary(source.text(), repair.startUtf16())
                    || !boundary(source.text(), repair.endUtf16()))
                return new QuickFixResult(QuickFixResult.Status.FAILED, List.of());
            fixes.add(
                    new QuickFix(
                            matching,
                            repair.title(),
                            repair.startUtf16(),
                            repair.endUtf16(),
                            repair.replacement(),
                            repair.titleKey()));
        }
        return new QuickFixResult(status, fixes);
    }

    private static boolean boundary(String text, int offset) {
        return offset >= 0
                && offset <= text.length()
                && (offset == 0
                        || offset == text.length()
                        || !Character.isSurrogatePair(
                                text.charAt(offset - 1), text.charAt(offset)));
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }
}
