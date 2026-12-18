package p.studio.compiler.workspaces.stages;

import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.lifecycle.LifecycleAssemblerService;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.workspaces.PipelineStage;
import p.studio.utilities.logs.LogAggregator;

@Slf4j
public final class AssembleLifecyclePipelineStage implements PipelineStage {
    private final LifecycleAssemblerService assembler;

    public AssembleLifecyclePipelineStage() {
        this(new LifecycleAssemblerService());
    }

    AssembleLifecyclePipelineStage(final LifecycleAssemblerService assembler) {
        this.assembler = assembler;
    }

    @Override
    public BuildingIssueSink run(final BuilderPipelineContext ctx, final LogAggregator logs) {
        final var issues = BuildingIssueSink.empty();
        if (ctx.rootProjectPathCanon != null && ctx.irBackend != null) {
            final var slots =
                    p.studio.compiler.utilities.PrometeuManifestUtils.memcardSlots(
                            ctx.rootProjectPathCanon.resolve("prometeu.json"), issues);
            final var roles =
                    ctx.irBackend.getExecutableFunctions().stream()
                            .filter(f ->
                                    f.metadata() != null
                                            && f.metadata().role()
                                                    == p.studio.compiler.models.registry.IRRegistry
                                                            .Role.MEMCARD_BOOT)
                            .count();
            final var capability =
                    ctx.irBackend.getReservedMetadata().requiredCapabilities().contains("memcard");
            final var boundary =
                    ctx.irBackend.getLifecycleDeclaration() != null
                            && ctx.irBackend.getLifecycleDeclaration().bootstrapCalls().stream()
                                    .anyMatch(c ->
                                            c.module().equals("mem")
                                                    && c.name().equals("bootstrap")
                                                    && c.version() == 1
                                                    && c.argSlots() == 0
                                                    && c.retSlots() == 1);
            if ((slots != null || roles != 0 || capability || boundary)
                    && (slots == null || roles != 1 || !capability || !boundary)) {
                issues.report(b ->
                        b.error(true)
                                .phase("lifecycle-assembly")
                                .code("COMMON_MEMCARD_CONFIGURATION")
                                .message(
                                        "memcard requires memcard_slots (1..64), capability, one MemcardBoot role and a bootstrap boundary"));
            }
            if (slots != null
                    && ctx.resolvedWorkspace != null
                    && ctx.resolvedWorkspace.target() != p.studio.AppMode.Game) {
                issues.report(b ->
                        b.error(true)
                                .phase("lifecycle-assembly")
                                .code("COMMON_MEMCARD_CONFIGURATION")
                                .message("memcard is available only to the runtime Game profile"));
            }
            if (issues.hasErrors()) return issues;
        }
        final var assembled = assembler.assemble(ctx.irBackend, issues);
        if (!issues.hasErrors()) {
            ctx.irBackend = assembled;
            logs.using(log).debug("Common lifecycle assembly completed successfully!");
        }
        return issues;
    }
}
