package p.studio.compiler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDocumentationContext;
import p.studio.compiler.services.FrontendSignature;
import p.studio.compiler.services.FrontendSignatureHelpResult;

/** Resolves project documentation only through the revision-bound project inputs. */
final class PbsSignatureDocumentation {
    private PbsSignatureDocumentation() {}

    static FrontendSignatureHelpResult resolve(
            FrontendSignatureHelpResult result,
            Optional<FrontendDocumentationContext> inputs,
            Locale locale,
            BooleanSupplier cancelled) {
        return resolve(
                result,
                inputs,
                inputs.map(FrontendDocumentationContext::installed).orElse(List.of()),
                locale,
                cancelled);
    }

    static FrontendSignatureHelpResult resolve(
            FrontendSignatureHelpResult result,
            Optional<FrontendDocumentationContext> inputs,
            List<FrontendDocumentationContext.InstalledResource> installed,
            Locale locale,
            BooleanSupplier cancelled) {
        var candidates = new ArrayList<FrontendSignature>();
        boolean complete = result.complete();
        for (var candidate : result.signatures()) {
            var resource = candidate.resource();
            String documentation = candidate.documentation();
            if (resource.isPresent()) {
                var item = resource.orElseThrow();
                try {
                    var found =
                            PbsDocumentationResources.find(
                                    item,
                                    inputs,
                                    installed,
                                    PbsDocumentationResources.Origin.SIGNATURE_OWNER,
                                    locale,
                                    cancelled);
                    if (found.isPresent()) documentation = found.orElseThrow();
                    else if (documentation.isBlank()) complete = false;
                } catch (IOException | IllegalArgumentException failure) {
                    complete = false;
                }
            }
            candidates.add(
                    new FrontendSignature(
                            candidate.label(),
                            candidate.parameterLabels(),
                            documentation,
                            candidate.resource(),
                            candidate.compatibility()));
        }
        return new FrontendSignatureHelpResult(
                candidates,
                result.activeSignature(),
                result.activeParameter(),
                complete,
                result.available(),
                result.callRange());
    }
}
