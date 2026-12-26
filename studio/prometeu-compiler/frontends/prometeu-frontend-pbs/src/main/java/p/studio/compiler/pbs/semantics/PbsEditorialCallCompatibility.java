package p.studio.compiler.pbs.semantics;

import java.util.List;
import p.studio.compiler.pbs.semantics.PbsEditorialCallArguments.SignatureArguments;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Kind;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TupleField;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.services.FrontendSignatureCompatibility;

final class PbsEditorialCallCompatibility {
    private final PbsFlowTypeOps typeOps;

    PbsEditorialCallCompatibility(PbsFlowTypeOps typeOps) {
        this.typeOps = typeOps;
    }

    FrontendSignatureCompatibility compare(
            PbsEditorialSignature signature,
            SignatureArguments arguments,
            List<TypeView> values,
            boolean constructor) {
        var parameters = signature.parameterTypes();
        if (values.isEmpty() || parameters.size() != signature.parameterLabels().size())
            return FrontendSignatureCompatibility.UNKNOWN;

        // Calls canonically receive a unit, scalar or tuple. A single tuple value
        // may supply several parameters, and several values may form one tuple.
        if (!constructor && arguments.closed()) {
            var input =
                    values.size() == 1
                            ? values.getFirst()
                            : TypeView.tuple(
                                    values.stream()
                                            .map(type -> new TupleField(null, type))
                                            .toList());
            if (isKnownSignatureType(input)
                    && parameters.stream().allMatch(this::isKnownSignatureType))
                return typeOps.inputCompatible(parameters, input)
                        ? FrontendSignatureCompatibility.COMPATIBLE
                        : FrontendSignatureCompatibility.INCOMPATIBLE;
        }

        boolean unknown = arguments.unknownArgument();
        if (!constructor
                && parameters.size() == 1
                && parameters.getFirst().kind() == Kind.TUPLE) {
            if (values.size() == 1
                    && values.getFirst().kind() == Kind.TUPLE
                    && !arguments.nextArgument())
                return compareSignatureType(values.getFirst(), parameters.getFirst());
            parameters =
                    parameters.getFirst().tupleFields().stream().map(TupleField::type).toList();
        } else if (!constructor
                && parameters.size() > 1
                && values.size() == 1
                && values.getFirst().kind() == Kind.TUPLE
                && !arguments.nextArgument()) {
            values = values.getFirst().tupleFields().stream().map(TupleField::type).toList();
        }
        if (values.size() + (arguments.nextArgument() ? 1 : 0) > parameters.size())
            return FrontendSignatureCompatibility.INCOMPATIBLE;
        if (constructor && arguments.closed() && values.size() != parameters.size())
            return FrontendSignatureCompatibility.INCOMPATIBLE;
        for (int i = 0; i < values.size(); i++) {
            var status = compareSignatureType(values.get(i), parameters.get(i));
            if (status == FrontendSignatureCompatibility.INCOMPATIBLE) return status;
            unknown |= status == FrontendSignatureCompatibility.UNKNOWN;
        }
        return unknown
                ? FrontendSignatureCompatibility.UNKNOWN
                : FrontendSignatureCompatibility.COMPATIBLE;
    }

    private FrontendSignatureCompatibility compareSignatureType(
            TypeView actual, TypeView expected) {
        if (!isKnownSignatureType(actual) || !isKnownSignatureType(expected))
            return FrontendSignatureCompatibility.UNKNOWN;
        return typeOps.compatible(actual, expected)
                ? FrontendSignatureCompatibility.COMPATIBLE
                : FrontendSignatureCompatibility.INCOMPATIBLE;
    }

    boolean isKnownSignatureType(TypeView type) {
        return type.kind() != Kind.UNKNOWN
                && (type.inner() == null || isKnownSignatureType(type.inner()))
                && (type.errorType() == null || isKnownSignatureType(type.errorType()))
                && (type.functionOutput() == null
                        || isKnownSignatureType(type.functionOutput()))
                && type.functionInputs().stream().allMatch(this::isKnownSignatureType)
                && type.tupleFields().stream()
                        .allMatch(field -> isKnownSignatureType(field.type()));
    }
}
