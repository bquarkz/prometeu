package p.studio.compiler.services;

import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;

record PbsParsedSourceFile(
        FileId fileId,
        PbsAst.File ast,
        ModuleId moduleId,
        SourceKind sourceKind) {
}
