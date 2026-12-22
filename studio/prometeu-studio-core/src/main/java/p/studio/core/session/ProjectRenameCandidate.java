package p.studio.core.session;

import p.studio.api.session.SemanticRenameCandidate;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.RenameLanguage;

record ProjectRenameCandidate(
        ProjectSemanticRenameService owner,
        ProjectRenameCapture capture,
        RenameLanguage language,
        DeclarationTarget target,
        String placeholder)
        implements SemanticRenameCandidate {
    public String label() {
        return target.label();
    }
}
