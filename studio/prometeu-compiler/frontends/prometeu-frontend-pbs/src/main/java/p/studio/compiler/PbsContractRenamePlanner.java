package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.services.*;

/** Finds implementation method sites using the resolved identity of the contract. */
final class PbsContractRenamePlanner {
    private PbsContractRenamePlanner() {}

    static List<FrontendUsageLocation> implementations(
            FrontendDeclarationSnapshot request,
            FrontendDeclarationTarget selected,
            Runnable check,
            BooleanSupplier cancelled) {
        var snapshot = request.sources();
        var docs = new LinkedHashMap<Path, FrontendSourceDocument>();
        for (var doc : snapshot.sources()) docs.put(doc.path(), doc);
        docs.put(snapshot.document().path(), snapshot.document());
        var declaration = docs.get(selected.sourceKey());
        if (declaration == null) return null;
        var parsed = PbsReferenceDocument.create(snapshot, declaration, check);
        int offset =
                declaration
                        .text()
                        .substring(0, selected.startUtf16())
                        .getBytes(StandardCharsets.UTF_8)
                        .length;
        PbsReferenceIdentity contractIdentity = null;
        for (var top : parsed.ast().topDecls()) {
            if (top instanceof PbsAst.StructDecl struct)
                for (var method : struct.methods())
                    if (method.span().contains(offset) && method.name().equals(selected.label()))
                        return List.of();
            if (top instanceof PbsAst.ContractDecl c)
                for (var signature : c.signatures())
                    if (signature.span().contains(offset)
                            && signature.name().equals(selected.label()))
                        contractIdentity = PbsReferenceIdentity.of(parsed, c.span());
            if (top instanceof PbsAst.ImplementsDecl impl)
                for (var method : impl.methods()) {
                    if (!method.span().contains(offset) || !method.name().equals(selected.label()))
                        continue;
                    var definitions =
                            parsed.definitions().apply((int) impl.contractType().span().getStart());
                    if (definitions.size() != 1) return null;
                    contractIdentity =
                            PbsReferenceIdentity.of(parsed, definitions.getFirst().span());
                }
        }
        if (contractIdentity == null) return null;
        var identity = contractIdentity;
        var contractSource = docs.get(identity.sourceKey());
        if (contractSource == null
                || contractSource.readOnly()
                || contractSource.origin().equals("CORE")
                || contractSource.origin().equals("SDK")) return null;
        var contractDoc = PbsReferenceDocument.create(snapshot, contractSource, check);
        PbsAst.ContractDecl contract = null;
        for (var top : contractDoc.ast().topDecls())
            if (top instanceof PbsAst.ContractDecl c
                    && identity.equals(PbsReferenceIdentity.of(contractDoc, c.span())))
                contract = c;
        if (contract == null) return null;
        var signatures =
                contract.signatures().stream()
                        .filter(s -> s.name().equals(selected.label()))
                        .toList();
        if (signatures.size() != 1) return null;
        var sites = new ArrayList<FrontendUsageLocation>();
        var signature = signatures.getFirst();
        var signatureNames =
                contractDoc.tokens().stream()
                        .filter(t ->
                                t.kind() == PbsTokenKind.IDENTIFIER
                                        && t.lexeme().equals(signature.name())
                                        && signature.span().contains(t.start()))
                        .toList();
        if (signatureNames.isEmpty()) return null;
        var signatureName = signatureNames.getFirst();
        int signatureStart = utf16(contractSource.text(), signatureName.start());
        int signatureEnd = utf16(contractSource.text(), signatureName.end());
        if (signatureStart < 0 || signatureEnd < signatureStart) return null;
        var signatureSnapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                contractSource,
                                List.copyOf(docs.values()),
                                snapshot.contextIdentity()),
                        signatureStart,
                        request.contextComplete());
        var signatureUsages =
                new PbsFrontendUsagesProvider()
                        .search(signatureSnapshot, Optional.empty(), cancelled);
        if (signatureUsages.status() != FrontendUsagesStatus.COMPLETE
                || signatureUsages.declarations().size() != 1) return null;
        sites.add(new FrontendUsageLocation(contractSource.path(), signatureStart, signatureEnd));
        sites.addAll(signatureUsages.usages());
        for (var doc : docs.values()) {
            check.run();
            if (doc.sourceRole() == FrontendSourceRole.MODULE_SURFACE) continue;
            if (doc.sourceRole() != FrontendSourceRole.SOURCE) return null;
            var current = PbsReferenceDocument.create(snapshot, doc, check);
            if (current.syntaxIncomplete() || current.context().incomplete()) return null;
            for (var top : current.ast().topDecls()) {
                if (!(top instanceof PbsAst.ImplementsDecl impl)) continue;
                var type = impl.contractType();
                var definitions = current.definitions().apply((int) type.span().getStart());
                if (definitions.isEmpty()
                        || definitions.stream()
                                .anyMatch(loc ->
                                        PbsReferenceIdentity.of(current, loc.span()) == null))
                    return null;
                boolean matches =
                        definitions.stream()
                                .map(loc -> PbsReferenceIdentity.of(current, loc.span()))
                                .anyMatch(identity::equals);
                if (!matches) continue;
                var methods =
                        impl.methods().stream()
                                .filter(m -> m.name().equals(selected.label()))
                                .toList();
                if (methods.size() != 1
                        || doc.readOnly()
                        || doc.origin().equals("CORE")
                        || doc.origin().equals("SDK")) return null;
                var method = methods.getFirst();
                var names =
                        current.tokens().stream()
                                .filter(t ->
                                        t.kind() == PbsTokenKind.IDENTIFIER
                                                && t.lexeme().equals(method.name())
                                                && method.span().contains(t.start()))
                                .toList();
                if (names.isEmpty()) return null;
                var name = names.getFirst();
                int start = utf16(doc.text(), name.start());
                int end = utf16(doc.text(), name.end());
                if (start < 0 || end < start) return null;
                var methodSnapshot =
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(
                                        doc,
                                        List.copyOf(docs.values()),
                                        snapshot.contextIdentity()),
                                start,
                                request.contextComplete());
                var usages =
                        new PbsFrontendUsagesProvider()
                                .search(methodSnapshot, Optional.empty(), cancelled);
                if (usages.status() != FrontendUsagesStatus.COMPLETE
                        || usages.declarations().size() != 1) return null;
                sites.add(new FrontendUsageLocation(doc.path(), start, end));
                sites.addAll(usages.usages());
            }
        }
        return sites;
    }

    private static int utf16(String text, int bytes) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            if (count == bytes) return i;
            int cp = text.codePointAt(i);
            count += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        return count == bytes ? text.length() : -1;
    }
}
