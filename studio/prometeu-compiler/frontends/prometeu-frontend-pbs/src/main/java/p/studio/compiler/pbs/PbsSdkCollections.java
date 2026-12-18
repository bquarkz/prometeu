package p.studio.compiler.pbs;

import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.utilities.structures.ReadOnlyList;

/** Reserved SDK bindings retain parser-established origin through specialization. */
public final class PbsSdkCollections {
    private PbsSdkCollections() {}

    public static boolean isList(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkList") != null;
    }

    public static boolean isLinked(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkLinked") != null;
    }

    public static boolean isIndexedCollection(PbsAst.TopDecl declaration) {
        return isList(declaration) || isLinked(declaration);
    }

    public static boolean isStack(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkStack") != null;
    }

    public static boolean isQueue(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkQueue") != null;
    }

    public static boolean hasCapacityConstructor(PbsAst.TopDecl declaration) {
        return isIndexedCollection(declaration) || isStack(declaration) || isQueue(declaration);
    }

    public static boolean isSet(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkSet") != null;
    }

    public static boolean isMap(PbsAst.TopDecl declaration) {
        return declaration instanceof PbsAst.StructDecl s
                && attribute(s.attributes(), "SdkMap") != null;
    }

    public static boolean hasIndexer(PbsAst.TopDecl declaration) {
        return isIndexedCollection(declaration) || isMap(declaration);
    }

    public static boolean isCollection(PbsAst.TopDecl declaration) {
        return hasIndexer(declaration)
                || isSet(declaration)
                || isStack(declaration)
                || isQueue(declaration);
    }

    public static boolean hasDefaultIdentity(PbsAst.TypeRef type, PbsContractTypes types) {
        while (type != null && type.kind() == PbsAst.TypeRefKind.GROUP) type = type.inner();
        if (type == null) return false;
        if (type.kind() == PbsAst.TypeRefKind.ARRAY || type.kind() == PbsAst.TypeRefKind.FN)
            return true;
        if (type.kind() != PbsAst.TypeRefKind.SIMPLE) return false;
        if (Set.of("int", "long", "bool", "float", "str").contains(type.name())) return true;
        var declaration = types.declaration(type);
        if (PbsSdkSceneRef.isReference(declaration)) return false;
        if (declaration instanceof PbsAst.StructDecl
                || declaration instanceof PbsAst.ServiceDecl
                || declaration instanceof PbsAst.ContractDecl) return true;
        if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) {
            var binding =
                    builtin.attributes().stream()
                            .filter(a -> a.name().equals("BuiltinType"))
                            .findFirst()
                            .orElse(null);
            return binding != null && argument(binding, "name").equals("Random");
        }
        return false;
    }

    public static PbsAst.Attribute attribute(
            ReadOnlyList<PbsAst.Attribute> attributes, String name) {
        return attributes.stream()
                .filter(a -> a.trustedSdkOrigin() && a.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    public static String argument(PbsAst.Attribute attribute, String name) {
        var value =
                attribute.arguments().stream()
                        .filter(a -> a.name().equals(name))
                        .map(PbsAst.AttributeArgument::value)
                        .findFirst()
                        .orElse(null);
        if (!(value instanceof PbsAst.AttributeStringValue s))
            throw new IllegalArgumentException("Missing SDK binding argument: " + name);
        var text = s.value();
        return text.startsWith("\"") ? text.substring(1, text.length() - 1) : text;
    }

    public static boolean directOptional(PbsAst.TypeRef type) {
        while (type != null && type.kind() == PbsAst.TypeRefKind.GROUP) type = type.inner();
        return type != null && type.kind() == PbsAst.TypeRefKind.OPTIONAL;
    }
}
