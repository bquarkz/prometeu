package p.studio.compiler.messages;

import java.nio.file.Path;
import p.studio.AppMode;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.compiler.source.tables.NameTable;
import p.studio.compiler.source.tables.ProjectTableReader;

public class FrontendPhaseContext {
    public final ProjectTableReader projectTable;
    public final FileTableReader fileTable;
    public final BuildStack stack;
    private final NameTable nameTable;
    private final int stdlibVersion;
    private final AppMode target;
    private final HostAdmissionContext hostAdmissionContext;
    private final FESurfaceContext feSurfaceContext;
    private final String buildTargetId;
    private final Path entrypoint;

    public FrontendPhaseContext(
            final ProjectTableReader projectTable,
            final FileTableReader fileTable,
            final BuildStack stack,
            final AppMode target) {
        this(
                projectTable,
                fileTable,
                stack,
                1,
                target,
                HostAdmissionContext.permissiveDefault(),
                FESurfaceContext.empty());
    }

    public FrontendPhaseContext(
            final ProjectTableReader projectTable,
            final FileTableReader fileTable,
            final BuildStack stack,
            final int stdlibVersion,
            final AppMode target) {
        this(
                projectTable,
                fileTable,
                stack,
                stdlibVersion,
                target,
                HostAdmissionContext.permissiveDefault(),
                FESurfaceContext.empty());
    }

    public FrontendPhaseContext(
            final ProjectTableReader projectTable,
            final FileTableReader fileTable,
            final BuildStack stack,
            final int stdlibVersion,
            final AppMode target,
            final HostAdmissionContext hostAdmissionContext) {
        this(
                projectTable,
                fileTable,
                stack,
                stdlibVersion,
                target,
                hostAdmissionContext,
                FESurfaceContext.empty());
    }

    public FrontendPhaseContext(
            final ProjectTableReader projectTable,
            final FileTableReader fileTable,
            final BuildStack stack,
            final int stdlibVersion,
            final AppMode target,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext) {
        this(
                projectTable,
                fileTable,
                stack,
                stdlibVersion,
                target,
                hostAdmissionContext,
                feSurfaceContext,
                "production",
                null);
    }

    public FrontendPhaseContext(
            final ProjectTableReader projectTable,
            final FileTableReader fileTable,
            final BuildStack stack,
            final int stdlibVersion,
            final AppMode target,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext,
            final String buildTargetId,
            final Path entrypoint) {
        this.projectTable = projectTable;
        this.fileTable = fileTable;
        this.stack = stack;
        this.nameTable = new NameTable();
        this.stdlibVersion = stdlibVersion;
        this.target = target;
        this.buildTargetId = buildTargetId == null ? "production" : buildTargetId;
        this.entrypoint = entrypoint;
        this.hostAdmissionContext =
                hostAdmissionContext == null
                        ? HostAdmissionContext.permissiveDefault()
                        : hostAdmissionContext;
        this.feSurfaceContext =
                feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext;
    }

    public SourceKind sourceKind(final ProjectId projectId) {
        return projectTable.sourceKind(projectId);
    }

    public String buildTargetId() {
        return buildTargetId;
    }

    public Path entrypoint() {
        return entrypoint;
    }

    public int stdlibVersion() {
        return stdlibVersion;
    }

    public AppMode target() {
        return target;
    }

    public HostAdmissionContext hostAdmissionContext() {
        return hostAdmissionContext;
    }

    public NameTable nameTable() {
        return nameTable;
    }

    public FESurfaceContext feSurfaceContext() {
        return feSurfaceContext;
    }
}
