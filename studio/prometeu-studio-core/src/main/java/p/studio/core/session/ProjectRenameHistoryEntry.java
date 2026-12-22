package p.studio.core.session;

import java.util.Set;

record ProjectRenameHistoryEntry(
        ProjectRenameCommand original, ProjectRenameCommand current, Set<String> linked) {}
