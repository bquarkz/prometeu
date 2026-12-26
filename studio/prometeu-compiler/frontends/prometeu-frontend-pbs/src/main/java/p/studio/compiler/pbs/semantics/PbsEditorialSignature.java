package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.services.FrontendSignatureCompatibility;
import p.studio.compiler.source.Span;

public record PbsEditorialSignature(
        String callableName,
        String label,
        List<String> parameterLabels,
        String returnLabel,
        String documentation,
        String documentationCode,
        Span declarationSpan,
        List<TypeView> parameterTypes,
        TypeView returnType,
        FrontendSignatureCompatibility compatibility) {
    public PbsEditorialSignature(
            String callableName, String label, List<String> parameterLabels, String returnLabel) {
        this(callableName, label, parameterLabels, returnLabel, "");
    }

    public PbsEditorialSignature(
            String callableName,
            String label,
            List<String> parameterLabels,
            String returnLabel,
            String documentation) {
        this(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                "",
                null,
                List.of(),
                null,
                FrontendSignatureCompatibility.UNKNOWN);
    }

    public PbsEditorialSignature withResource(String code, Span span) {
        return new PbsEditorialSignature(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                code,
                span,
                parameterTypes,
                returnType,
                compatibility);
    }

    public PbsEditorialSignature withDocumentation(String documentation) {
        return new PbsEditorialSignature(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                documentationCode,
                declarationSpan,
                parameterTypes,
                returnType,
                compatibility);
    }

    PbsEditorialSignature withCallableAlias(String alias) {
        if (callableName.equals(alias)) return this;
        return new PbsEditorialSignature(
                alias,
                alias + "(" + String.join(", ", parameterLabels) + ") -> " + returnLabel,
                parameterLabels,
                returnLabel,
                documentation,
                documentationCode,
                declarationSpan,
                parameterTypes,
                returnType,
                compatibility);
    }

    PbsEditorialSignature withParameterTypes(List<TypeView> types) {
        return new PbsEditorialSignature(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                documentationCode,
                declarationSpan,
                types,
                returnType,
                compatibility);
    }

    PbsEditorialSignature withReturnType(TypeView type) {
        return new PbsEditorialSignature(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                documentationCode,
                declarationSpan,
                parameterTypes,
                type,
                compatibility);
    }

    PbsEditorialSignature withCompatibility(FrontendSignatureCompatibility value) {
        return new PbsEditorialSignature(
                callableName,
                label,
                parameterLabels,
                returnLabel,
                documentation,
                documentationCode,
                declarationSpan,
                parameterTypes,
                returnType,
                value);
    }

    public PbsEditorialSignature {
        callableName = requireText(callableName, "callableName");
        label = requireText(label, "label");
        parameterLabels = List.copyOf(Objects.requireNonNull(parameterLabels, "parameterLabels"));
        returnLabel = requireText(returnLabel, "returnLabel");
        documentation = Objects.requireNonNull(documentation);
        documentationCode = Objects.requireNonNull(documentationCode);
        parameterTypes = List.copyOf(parameterTypes);
        Objects.requireNonNull(compatibility);
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
