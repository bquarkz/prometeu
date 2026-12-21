package p.studio.app.compiler;

import java.util.List;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.language.api.HighlightSource;

final class EditorSurfaceCacheEntry {
    Object identity;
    Object desiredIdentity;
    List<HighlightSource> sources;
    List<HighlightSource> desiredSources;
    FESurfaceContext surface;
}
