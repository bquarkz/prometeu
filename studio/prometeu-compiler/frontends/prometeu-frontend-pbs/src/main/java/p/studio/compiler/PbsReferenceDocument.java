package p.studio.compiler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** A document and the bindings computed specifically for its source context. */
record PbsReferenceDocument(
        FrontendSourceDocument source,
        ReadOnlyList<PbsToken> tokens,
        PbsDeclarationContext context,
        PbsAst.File ast,
        Map<Integer, PbsSemanticKind> names,
        boolean syntaxIncomplete,
        IntFunction<Span> declarations,
        IntFunction<List<PbsEditorialLocation>> definitions,
        IntFunction<List<PbsEditorialLocation>> candidates) {
    static PbsReferenceDocument create(
            FrontendHighlightSnapshot snapshot, FrontendSourceDocument source, Runnable check) {
        var id = new FileId(Integer.MAX_VALUE);
        var sink = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(source.text(), id, sink, Integer.MAX_VALUE, check);
        var mode =
                source.origin().equals("CORE") || source.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        PbsParser.parse(tokens, id, sink, mode, check);
        var presented = PbsParser.parseForPresentation(tokens, id, mode, check);
        var parsed = presented.file();
        var context = new PbsDeclarationContext[1];
        var capturedSources = new ArrayList<FrontendSourceDocument>();
        boolean includedDocument = false;
        for (var captured : snapshot.sources()) {
            check.run();
            if (captured.path().equals(snapshot.document().path())) {
                if (!includedDocument) capturedSources.add(snapshot.document());
                includedDocument = true;
            } else {
                capturedSources.add(captured);
            }
        }
        if (!includedDocument) capturedSources.add(snapshot.document());
        PbsHighlightImports.resolve(
                new FrontendHighlightSnapshot(source, capturedSources, snapshot.contextIdentity()),
                parsed,
                check,
                value -> context[0] = value);
        if (context[0] == null) throw new IllegalStateException("missing reference context");
        var definitions =
                new PbsEditorialSupportService()
                        .referenceDefinitions(
                                source.text(),
                                parsed,
                                ReadOnlyList.wrap(context[0].supplemental()),
                                FESurfaceContext.empty(),
                                check,
                                context[0].bindings());
        var declarations =
                new PbsEditorialSupportService()
                        .referenceDeclarations(
                                source.text(),
                                parsed,
                                ReadOnlyList.wrap(context[0].supplemental()),
                                FESurfaceContext.empty(),
                                check);
        var candidates =
                new PbsEditorialSupportService()
                        .referenceDefinitions(
                                source.text(),
                                parsed,
                                ReadOnlyList.wrap(context[0].supplemental()),
                                FESurfaceContext.empty(),
                                check,
                                context[0].bindings(),
                                true);
        return new PbsReferenceDocument(
                source,
                tokens,
                context[0],
                parsed,
                presented.names(),
                sink.hasErrors(),
                declarations,
                definitions,
                candidates);
    }
}
