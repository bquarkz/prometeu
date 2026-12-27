package p.studio.compiler.services;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Computes source edits for specific diagnostics in one captured source. */
@FunctionalInterface
public interface FrontendQuickFixProvider {
    Result resolve(
            FrontendSourceDocument source, List<Problem> problems, BooleanSupplier cancelled);

    enum Status {
        COMPLETE,
        UNAVAILABLE,
        FAILED
    }

    /**
     * A diagnostic from the publication with a request-local index and half-open UTF-16 location.
     */
    record Problem(
            int index,
            String identity,
            String code,
            String phase,
            String messageTemplate,
            Map<String, String> parameters,
            int startUtf16,
            int endUtf16) {
        public Problem {
            parameters = Map.copyOf(parameters);
        }
    }

    /** Half-open UTF-16 replacement tied to one of the requested problems. */
    record Repair(
            Problem problem,
            String title,
            int startUtf16,
            int endUtf16,
            String replacement,
            String titleKey) {
        public Repair(
                Problem problem, String title, int startUtf16, int endUtf16, String replacement) {
            this(problem, title, startUtf16, endUtf16, replacement, "");
        }
    }

    record Result(Status status, List<Repair> repairs) {
        public Result {
            Objects.requireNonNull(status);
            repairs = List.copyOf(repairs);
        }
    }
}
