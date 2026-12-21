package p.studio.compiler.services;

import p.studio.compiler.source.Span;

public record PbsImportEdge<K>(
        K source, K target, String importedName, String localName, Span internalDeclaration) {
    public PbsImportEdge(K source, K target, String importedName, String localName) {
        this(source, target, importedName, localName, null);
    }
}
