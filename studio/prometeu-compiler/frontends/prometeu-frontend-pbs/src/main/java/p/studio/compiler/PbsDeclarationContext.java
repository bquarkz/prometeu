package p.studio.compiler;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsSourceBindings;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

record PbsDeclarationContext(
        List<PbsAst.TopDecl> supplemental,
        PbsSourceBindings bindings,
        Map<FileId, Path> paths,
        Map<String, List<Span>> selected,
        Map<List<String>, List<String>> exports,
        boolean incomplete) {}
