package p.studio.compiler.pbs;

import java.util.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.diagnostics.*;
import p.studio.utilities.structures.ReadOnlyList;

/** Presents source applications and retains both ends of specialization diagnostics. */
public final class PbsGenericDiagnostics extends DiagnosticSink {
    private final DiagnosticSink delegate;
    private final PbsAst.ApplicationOrigin origin;
    private final Map<String, String> names;

    private PbsGenericDiagnostics(
            DiagnosticSink delegate, PbsAst.ApplicationOrigin origin, Map<String, String> names) {
        this.delegate = delegate;
        this.origin = origin;
        this.names = names;
    }

    public static DiagnosticSink forDeclaration(PbsAst.TopDecl declaration, DiagnosticSink sink) {
        var origin = PbsContractTypes.applicationOrigin(declaration);
        return forOrigin(origin, sink);
    }

    public static DiagnosticSink forOrigin(PbsAst.ApplicationOrigin origin, DiagnosticSink sink) {
        return origin == null ? sink : new PbsGenericDiagnostics(sink, origin, Map.of());
    }

    public static DiagnosticSink forFile(
            PbsAst.File file, ReadOnlyList<PbsAst.TopDecl> supplemental, DiagnosticSink sink) {
        var names = new LinkedHashMap<String, String>();
        var declarations = new ArrayList<>(file.topDecls().asList());
        if (supplemental != null) declarations.addAll(supplemental.asList());
        for (var declaration : declarations) {
            if (declaration instanceof PbsAst.TypeBindingDecl b) declaration = b.declaration();
            var origin = PbsContractTypes.applicationOrigin(declaration);
            if (origin != null)
                names.put(PbsGenericInstantiation.name(declaration), origin.display());
        }
        return names.isEmpty() ? sink : new PbsGenericDiagnostics(sink, null, names);
    }

    @Override
    public DiagnosticSink report(Diagnostic diagnostic) {
        var message = diagnostic.getMessage();
        for (var entry : names.entrySet())
            message = message.replace(entry.getKey(), entry.getValue());
        var related = new ArrayList<>(diagnostic.getRelated().asList());
        if (origin != null) {
            var chain =
                    origin.chain().stream()
                            .limit(4)
                            .collect(java.util.stream.Collectors.joining(" -> "));
            if (origin.chain().size() > 4) chain += " -> ... -> " + origin.display();
            message += " (instantiating " + chain + ")";
            related.add(
                    new RelatedSpan(
                            "Generic declaration " + origin.display(),
                            origin.declaration().span()));
            related.add(new RelatedSpan("Application requested here", origin.requestedAt()));
        }
        delegate.report(
                new Diagnostic(
                        diagnostic.getSeverity(),
                        diagnostic.getCode(),
                        diagnostic.getPhase(),
                        diagnostic.getTemplateId(),
                        diagnostic.getPlaceholders(),
                        message,
                        diagnostic.getSpan(),
                        related,
                        diagnostic.getContext(),
                        diagnostic.getReportedPhase()));
        return this;
    }

    @Override
    public Collection<Diagnostic> asCollection() {
        return delegate.asCollection();
    }

    @Override
    public int errorCount() {
        return delegate.errorCount();
    }

    @Override
    public int warningCount() {
        return delegate.warningCount();
    }

    @Override
    public boolean hasErrors() {
        return delegate.hasErrors();
    }

    @Override
    public boolean hasWarnings() {
        return delegate.hasWarnings();
    }
}
