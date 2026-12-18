package p.studio.compiler.workspaces;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.DependencyConfig;
import p.studio.compiler.models.DependencyContext;
import p.studio.compiler.models.ResolvedWorkspace;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.workspaces.phases.*;
import p.studio.utilities.logs.LogAggregator;

@Slf4j
public final class DependencyService {
    public static final DependencyService INSTANCE;

    static {
        final var phases =
                List.of(
                        new SeedPhase(),
                        new DiscoverPhase(),
                        new WireProjectsPhase(),
                        new ValidatePhase(),
                        new StackPhase());
        INSTANCE = new DependencyService(phases);
    }

    private final List<DependencyPhase> phases;

    DependencyService(List<DependencyPhase> phases) {
        this.phases = phases;
    }

    public ResolvedWorkspace run(final DependencyConfig config, final LogAggregator logs) {
        return run(config, logs, FrontendRegistryService::getProvider);
    }

    public ResolvedWorkspace run(
            DependencyConfig config,
            LogAggregator logs,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        final var ctx = DependencyContext.basedOn(config, frontendResolver);

        for (final var dependencyPhase : phases) {
            final var issues = dependencyPhase.run(ctx);
            issues.forEach(issue -> issue.print(logs.using(log)));
            if (issues.hasErrors()) {
                throw new BuildException(
                        "[DEPS]: issues found during dependency phase: "
                                + dependencyPhase.getClass().getSimpleName(),
                        null,
                        issues.asCollection().stream().toList(),
                        dependencyPhase.getClass().getSimpleName(),
                        Map.of());
            }
        }

        // logs.using(log).info("[DEPS]: dependency completed successfully");

        return ctx.toResolvedWorkspace();
    }
}
