package p.studio.core.session;

import java.util.Map;
import p.studio.api.session.ProjectHighlightSource;
import p.vfs.api.VfsSnapshot;

record ProjectHighlightBackingInventory(
        Map<String, ProjectHighlightSource> sources, Map<String, VfsSnapshot> versions) {}
