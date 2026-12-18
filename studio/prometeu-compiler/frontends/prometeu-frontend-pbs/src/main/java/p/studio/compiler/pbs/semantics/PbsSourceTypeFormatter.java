package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

/** Source presentation only: resolution, substitution and nominal identity stay in the model. */
final class PbsSourceTypeFormatter {
    private final PbsContractTypes types;

    PbsSourceTypeFormatter() {
        this(null);
    }

    PbsSourceTypeFormatter(final PbsContractTypes types) {
        this.types = types;
    }

    String format(final PbsAst.TypeRef type) {
        // Both existing AST projections preserve groups and recursively render type arguments.
        return types == null ? (type == null ? "void" : type.surface()) : types.display(type);
    }

    String formatReturn(
            final PbsAst.ReturnKind kind,
            final PbsAst.TypeRef payload,
            final PbsAst.TypeRef error) {
        if (kind == null) {
            return format(payload);
        }
        return switch (kind) {
            case INFERRED_UNIT, EXPLICIT_UNIT -> "void";
            case PLAIN -> format(payload);
            case RESULT -> result(error == null ? "unknown" : format(error), payload);
        };
    }

    /** Unknown semantic types suppress hints instead of manufacturing a concrete type. */
    String format(final TypeView type) {
        if (type == null) {
            return null;
        }
        if (type.kind() == PbsFlowSemanticSupport.Kind.RESULT) {
            final var error = sourceType(type.errorType());
            final var payload = sourceType(type.inner());
            return error == null || payload == null ? null : result(format(error), payload);
        }
        final var source = sourceType(type);
        return source == null ? null : format(source);
    }

    private String result(final String error, final PbsAst.TypeRef payload) {
        var ungrouped = payload;
        while (ungrouped != null && ungrouped.kind() == PbsAst.TypeRefKind.GROUP) {
            ungrouped = ungrouped.inner();
        }
        final boolean empty =
                ungrouped == null
                        || ungrouped.kind() == PbsAst.TypeRefKind.UNIT
                        || ungrouped.kind() == PbsAst.TypeRefKind.NAMED_TUPLE
                                && ungrouped.fields().isEmpty();
        return "result<" + error + ">" + (empty ? "" : " " + format(payload));
    }

    private PbsAst.TypeRef sourceType(final TypeView type) {
        if (type == null) {
            return null;
        }
        final var span = Span.none();
        return switch (type.kind()) {
            case UNKNOWN, ASSET_NAMESPACE, RESULT -> null;
            case UNIT -> PbsAst.TypeRef.unit(span);
            case INT,
                    LONG,
                    FLOAT,
                    BOOL,
                    STR,
                    STRUCT,
                    SERVICE,
                    CONTRACT,
                    ENUM,
                    ERROR,
                    TYPE_REF,
                    ROM,
                    ADDRESSABLE ->
                    type.sourceType() != null
                            ? type.sourceType()
                            : type.name() == null ? null : PbsAst.TypeRef.simple(type.name(), span);
            case ROM_ARRAY -> PbsAst.TypeRef.romArray(sourceType(type.inner()), span);
            case ROM_TABLE -> PbsAst.TypeRef.romTable(span);
            case ROM_MAP -> PbsAst.TypeRef.romMap(sourceType(type.inner()), span);
            case ARRAY, OPTIONAL -> {
                final var inner = sourceType(type.inner());
                yield inner == null
                        ? null
                        : type.kind() == PbsFlowSemanticSupport.Kind.ARRAY
                                ? PbsAst.TypeRef.array(inner, span)
                                : PbsAst.TypeRef.optional(inner, span);
            }
            case FN -> {
                final var inputs = new ArrayList<PbsAst.NamedTypeField>();
                for (final var input : type.functionInputs()) {
                    final var source = sourceType(input);
                    if (source == null) {
                        yield null;
                    }
                    inputs.add(new PbsAst.NamedTypeField(null, source, span));
                }
                final var output = sourceType(type.functionOutput());
                yield output == null
                        ? null
                        : PbsAst.TypeRef.function(ReadOnlyList.wrap(inputs), output, span);
            }
            case TUPLE -> {
                final var fields = new ArrayList<PbsAst.NamedTypeField>();
                for (final var field : type.tupleFields()) {
                    final var source = sourceType(field.type());
                    if (source == null) {
                        yield null;
                    }
                    fields.add(new PbsAst.NamedTypeField(field.label(), source, span));
                }
                yield PbsAst.TypeRef.namedTuple(ReadOnlyList.wrap(fields), span);
            }
        };
    }
}
