package p.studio.compiler.services;

import java.util.List;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendDocumentLinksProvider {
    Result resolve(FrontendHighlightSnapshot snapshot, BooleanSupplier cancelled);

    record Link(int startUtf16, int endUtf16, FrontendDeclarationTarget target) {}

    record Result(FrontendDeclarationStatus status, List<Link> links) {
        public Result {
            links = List.copyOf(links);
        }
    }
}
