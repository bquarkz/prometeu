package p.studio.compiler.models.registry;

import java.util.Objects;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.utilities.structures.ReadOnlyList;

/**
 * Frontend-neutral declarations. References are stable keys, never Java object identity or image
 * IDs.
 */
public record IRRegistry(
        ReadOnlyList<TypeDeclaration> types, ReadOnlyList<Implementation> implementations) {
    public IRRegistry {
        types = copy(types);
        implementations = copy(implementations);
    }

    public static IRRegistry empty() {
        return new IRRegistry(null, null);
    }

    private static <T> ReadOnlyList<T> copy(ReadOnlyList<T> values) {
        return values == null ? ReadOnlyList.empty() : ReadOnlyList.wrap(values.asList());
    }

    public record TypeRef(String declarationKey) {
        public TypeRef {
            Objects.requireNonNull(declarationKey, "declarationKey");
            if (declarationKey.isBlank())
                throw new IllegalArgumentException("empty type declaration key");
        }

        public static TypeRef builtin(int id) {
            return new TypeRef("builtin:" + id);
        }
    }

    public record TypeDeclaration(TypeRef identity, String name, TypeBody body) {
        public TypeDeclaration {
            Objects.requireNonNull(identity);
            Objects.requireNonNull(body);
        }
    }

    public sealed interface TypeBody permits Builtin, Struct, Array, Trait, Fn {}

    public record Builtin(int id) implements TypeBody {
        public Builtin {
            switch (id) {
                case 1,
                        2,
                        3,
                        0x10,
                        0x11,
                        0x12,
                        0x13,
                        0x14,
                        0x15,
                        0x16,
                        0x17,
                        0x18,
                        0x19,
                        0x1A,
                        0x1B,
                        0x1C -> {}
                default -> throw new IllegalArgumentException("unsupported BuiltinId: " + id);
            }
        }
    }

    public record Struct(ReadOnlyList<NamedType> fields) implements TypeBody {
        public Struct {
            fields = copy(fields);
        }
    }

    public record Array(TypeRef element) implements TypeBody {
        public Array {
            Objects.requireNonNull(element);
        }
    }

    public record Trait(ReadOnlyList<Method> methods) implements TypeBody {
        public Trait {
            methods = copy(methods);
        }
    }

    public record Fn(Signature signature) implements TypeBody {
        public Fn {
            Objects.requireNonNull(signature);
        }
    }

    public record NamedType(TypeRef type, String name) {
        public NamedType {
            Objects.requireNonNull(type);
        }
    }

    public record Signature(ReadOnlyList<NamedType> parameters, ReadOnlyList<TypeRef> results) {
        public Signature {
            parameters = copy(parameters);
            results = copy(results);
        }

        public static Signature empty() {
            return new Signature(null, null);
        }
    }

    public record Method(String name, Signature signature) {
        public Method {
            Objects.requireNonNull(signature);
        }
    }

    public record Implementation(
            String declarationKey, TypeRef owner, TypeRef trait, ReadOnlyList<CallableId> methods) {
        public Implementation {
            Objects.requireNonNull(declarationKey);
            if (declarationKey.isBlank())
                throw new IllegalArgumentException("empty implementation key");
            Objects.requireNonNull(owner);
            Objects.requireNonNull(trait);
            methods = copy(methods);
        }
    }

    public enum Role {
        NONE(0),
        BEFORE_PAUSE(1),
        BEFORE_RESUME(2),
        MEMCARD_BOOT(3);
        private final int wire;

        Role(int wire) {
            this.wire = wire;
        }

        public int wire() {
            return wire;
        }
    }

    public record FunctionMetadata(
            Signature signature, ReadOnlyList<TypeRef> captures, Role role, String name) {
        public FunctionMetadata(Signature signature, ReadOnlyList<TypeRef> captures, Role role) {
            this(signature, captures, role, null);
        }

        public FunctionMetadata {
            Objects.requireNonNull(signature);
            captures = copy(captures);
            Objects.requireNonNull(role);
        }

        public static FunctionMetadata ordinary(Signature signature) {
            return new FunctionMetadata(signature, null, Role.NONE);
        }

        public static FunctionMetadata empty() {
            return ordinary(Signature.empty());
        }
    }
}
