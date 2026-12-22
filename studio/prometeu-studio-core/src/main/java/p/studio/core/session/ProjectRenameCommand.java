package p.studio.core.session;

import java.util.List;
import java.util.UUID;

/** Exact source and document states captured during a successful rename publication. */
record ProjectRenameCommand(UUID id, List<ProjectRenameCommandEntry> entries) {
    ProjectRenameCommand {
        entries = List.copyOf(entries);
    }
}
