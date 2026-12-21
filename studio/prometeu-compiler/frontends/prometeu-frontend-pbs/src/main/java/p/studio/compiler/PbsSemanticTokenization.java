package p.studio.compiler;

import java.util.List;
import java.util.Set;
import p.studio.compiler.models.FrontendSemanticToken;

record PbsSemanticTokenization(List<FrontendSemanticToken> tokens, Set<Integer> syntaxOffsets) {}
