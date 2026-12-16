package p.studio.compiler.models;

/** Organizes sources already admitted for a project and its effective targets. */
@FunctionalInterface
public interface FrontendProjectPolicy {
    ProjectOrganization describe(ProjectOrganization.Inventory inventory, Runnable checkCancelled);
}
