package p.studio.compiler.specs;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlySet;

class FrontendProviderBoundaryTest {

    @Test
    void compileOnlyFrontendProviderMayOmitLanguageService() {
        final FrontendProvider provider = new CompileOnlyFrontendProvider();

        assertTrue(provider.languageService().isEmpty());
        assertNotNull(
                provider.compiler()
                        .compile(
                                null,
                                DiagnosticSink.empty(),
                                LogAggregator.empty(),
                                BuildingIssueSink.empty()));
    }

    private static final class CompileOnlyFrontendProvider implements FrontendProvider {
        private final FrontendSpec specification =
                FrontendSpec.builder()
                        .languageId("compile-only")
                        .allowedExtensions(ReadOnlySet.from("co"))
                        .sourceRoots(ReadOnlySet.from("src"))
                        .build();
        private final FrontendPhaseService compiler = new CompileOnlyFrontendPhaseService();

        @Override
        public FrontendSpec specification() {
            return specification;
        }

        @Override
        public FrontendPhaseService compiler() {
            return compiler;
        }
    }

    private static final class CompileOnlyFrontendPhaseService implements FrontendPhaseService {
        @Override
        public IRBackend compile(
                final FrontendPhaseContext request,
                final DiagnosticSink diagnostics,
                final LogAggregator logs,
                final BuildingIssueSink issues) {
            return IRBackend.builder().build();
        }
    }
}
