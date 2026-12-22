package p.studio.ui.javafx.code;

import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HoverResult;

record CodeHoverResponse(HighlightSnapshot snapshot, HoverResult result) {}
