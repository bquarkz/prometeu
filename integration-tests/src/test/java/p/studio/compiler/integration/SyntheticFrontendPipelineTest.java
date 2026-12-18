package p.studio.compiler.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackendReader;
import p.studio.compiler.models.IRHiddenGlobalKind;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.synth.SyntheticFrontendProvider;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

@Tag("integration")
class SyntheticFrontendPipelineTest {

    @TempDir Path projectRoot;

    @Test
    void invalidCommonIrMustReachFacadeWithSourceWithoutPbs() throws IOException {
        writeSyntheticProject();
        Files.writeString(projectRoot.resolve("src/probe.synth"), "x");
        var provider = new SyntheticFrontendProvider(true);
        FrontendRegistryService.register(provider);
        try {
            var context =
                    BuilderPipelineContext.fromConfig(
                            new BuilderPipelineConfig(false, projectRoot.toString()));
            var failure =
                    Assertions.assertThrows(
                            BuildException.class,
                            () ->
                                    RustBackendPipeline.create()
                                            .compile(context, LogAggregator.empty()));
            var issue =
                    failure.getDiagnostics().stream()
                            .filter(item ->
                                    "MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT"
                                            .equals(item.getCode()))
                            .findFirst()
                            .orElseThrow();
            assertTrue(failure.hasDiagnosticPayload());
            assertEquals("lowering-output", issue.getContext().verification().validationPoint());
            assertEquals(FailureKind.INTERNAL_FAILURE, issue.getContext().failureKind());
            assertEquals(0, issue.getStart());
            assertEquals(
                    projectRoot.resolve("src/probe.synth").toRealPath().toString(),
                    failure.getSourceReferences().get(issue.getFileId()).canonicalPath());
            assertTrue(noPbsSources(projectRoot));
            Assertions.assertNull(context.bytecodeBytes);
        } finally {
            FrontendRegistryService.unregister(SyntheticFrontendProvider.LANGUAGE_ID);
        }
    }

    @Test
    void compileMustEmitVerifiedBytecodeWithoutPbs() throws IOException {
        writeSyntheticProject();
        final var provider = new SyntheticFrontendProvider();
        FrontendRegistryService.register(provider);
        try {
            final var context =
                    BuilderPipelineContext.fromConfig(
                            new BuilderPipelineConfig(false, projectRoot.toString()));
            final var result = RustBackendPipeline.create().compile(context, LogAggregator.empty());

            assertTrue(
                    provider.syntheticCompiler().invoked(),
                    "synthetic compiler must be the effective frontend");
            assertEquals(
                    SyntheticFrontendProvider.LANGUAGE_ID,
                    result.analysisSnapshot().frontendSpec().getLanguageId());
            assertFalse("pbs".equals(result.analysisSnapshot().frontendSpec().getLanguageId()));
            assertTrue(provider.languageService().isEmpty());
            assertTrue(
                    result.diagnostics().stream().noneMatch(issue -> issue.isError()),
                    result.diagnostics().toString());
            assertNotNull(result.bytecodeBytes());
            assertTrue(result.bytecodeBytes().length > 0);

            final var backend = result.analysisSnapshot().irBackend();
            assertEquals(
                    "__prometeu.lifecycle.frame_wrapper$m0", backend.getEntryPointCallableName());
            assertTrue(
                    backend.getGlobals().stream()
                            .anyMatch(global ->
                                    global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD
                                            && "__prometeu.lifecycle.boot_guard$m0"
                                                    .equals(global.name())));
            assertNoPbsNames(backend);
            assertTrue(noPbsSources(projectRoot));
        } finally {
            FrontendRegistryService.unregister(SyntheticFrontendProvider.LANGUAGE_ID);
            assertEquals(1, FrontendRegistryService.listProviders().size());
            assertEquals(
                    "pbs",
                    FrontendRegistryService.listProviders()
                            .getFirst()
                            .specification()
                            .getLanguageId());
        }
    }

    private void writeSyntheticProject() throws IOException {
        Files.writeString(
                projectRoot.resolve("prometeu.json"),
                """
                {
                  "name": "synth-fixture",
                  "version": "1.0.0",
                  "language": "synth",
                  "stdlib": "1",
                  "target": "Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "dependencies": []
                }
                """);
        Files.createDirectory(projectRoot.resolve("src"));
    }

    private void assertNoPbsNames(final IRBackendReader backend) {
        assertFalse(backend.getEntryPointCallableName().contains("__pbs."));
        assertTrue(
                backend.getExecutableFunctions().stream()
                        .noneMatch(function -> function.callableName().contains("__pbs.")));
        assertTrue(
                backend.getSyntheticFunctions().stream()
                        .noneMatch(function -> function.callableName().contains("__pbs.")));
        assertTrue(
                backend.getGlobals().stream()
                        .noneMatch(global -> global.name().contains("__pbs.")));
    }

    private boolean noPbsSources(final Path root) throws IOException {
        try (final var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .noneMatch(name -> name.endsWith(".pbs") || name.endsWith(".barrel"));
        }
    }
}
