package p.studio.compiler.pbs.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsAst {
    private PbsAst() {}

    public enum ReturnKind {
        INFERRED_UNIT,
        EXPLICIT_UNIT,
        PLAIN,
        RESULT
    }

    public enum TypeRefKind {
        SIMPLE,
        FN,
        SELF,
        OPTIONAL,
        ARRAY,
        ROM_ARRAY,
        ROM_MAP,
        ROM_TABLE,
        UNIT,
        GROUP,
        NAMED_TUPLE,
        ERROR
    }

    public record File(
            ReadOnlyList<ImportDecl> imports, ReadOnlyList<TopDecl> topDecls, Span span) {

        public ReadOnlyList<FunctionDecl> functions() {
            final var functions = new ArrayList<FunctionDecl>();
            for (final var topDecl : topDecls) {
                if (topDecl instanceof FunctionDecl functionDecl) {
                    functions.add(functionDecl);
                }
            }
            return ReadOnlyList.wrap(functions);
        }
    }

    public record ImportDecl(ReadOnlyList<ImportItem> items, ModuleRef moduleRef, Span span) {}

    public record ImportItem(
            String name,
            String alias,
            Span span,
            Span internalDeclaration,
            Span nameSpan,
            Span aliasSpan) {
        public ImportItem(String name, String alias, Span span, Span internalDeclaration) {
            this(name, alias, span, internalDeclaration, null, null);
        }

        public ImportItem(String name, String alias, Span span) {
            this(name, alias, span, null);
        }
    }

    public record ModuleRef(String project, ReadOnlyList<String> pathSegments, Span span) {}

    public record BarrelFile(
            ReadOnlyList<BarrelItem> items,
            Span span,
            Map<BarrelItem, Span> nameSpans,
            ReadOnlyList<Span> parameterNameSpans) {
        public BarrelFile(ReadOnlyList<BarrelItem> items, Span span) {
            this(items, span, Map.of());
        }

        public BarrelFile(
                ReadOnlyList<BarrelItem> items, Span span, Map<BarrelItem, Span> nameSpans) {
            this(items, span, nameSpans, ReadOnlyList.empty());
        }

        public BarrelFile {
            nameSpans = Map.copyOf(nameSpans);
        }
    }

    public record Attribute(
            String name,
            ReadOnlyList<AttributeArgument> arguments,
            Span span,
            boolean trustedSdkOrigin) {
        public Attribute(String name, ReadOnlyList<AttributeArgument> arguments, Span span) {
            this(name, arguments, span, false);
        }
    }

    public record AttributeArgument(String name, AttributeValue value, Span span) {}

    public record AttributeIdentifierValue(String value, Span span) implements AttributeValue {}

    public sealed interface AttributeValue
            permits AttributeStringValue,
                    AttributeIdentifierValue,
                    AttributeDocTextBlockValue,
                    AttributeIntValue,
                    AttributeBoolValue,
                    AttributeErrorValue {
        Span span();
    }

    public record AttributeStringValue(String value, Span span) implements AttributeValue {}

    public record AttributeDocTextBlockValue(String value, Span span) implements AttributeValue {}

    public record AttributeIntValue(long value, Span span) implements AttributeValue {}

    public record AttributeBoolValue(boolean value, Span span) implements AttributeValue {}

    public record AttributeErrorValue(String value, Span span) implements AttributeValue {}

    public sealed interface TopDecl
            permits FunctionDecl,
                    StructDecl,
                    RomDecl,
                    ContractDecl,
                    HostDecl,
                    BuiltinTypeDecl,
                    ServiceDecl,
                    ErrorDecl,
                    EnumDecl,
                    GlobalDecl,
                    ConstDecl,
                    TypeBindingDecl,
                    ImplementsDecl,
                    InvalidDecl {
        Span span();
    }

    public record RomDecl(
            String name,
            ReadOnlyList<Parameter> fields,
            ReadOnlyList<Attribute> attributes,
            Map<String, ReadOnlyList<Attribute>> fieldAttributes,
            Map<String, Integer> fieldDefaults,
            Span span)
            implements TopDecl {
        public RomDecl {
            fieldAttributes = Map.copyOf(fieldAttributes);
            fieldDefaults = Map.copyOf(fieldDefaults);
        }

        public static int fieldWidth(Parameter field) {
            var kind = field.typeRef().kind();
            return kind == TypeRefKind.ROM_ARRAY
                            || kind == TypeRefKind.ROM_MAP
                            || kind == TypeRefKind.ROM_TABLE
                    ? 2 * Integer.BYTES
                    : Integer.BYTES;
        }

        public int fieldOffset(int index) {
            int offset = 0;
            for (int i = 0; i < index; i++)
                offset = Math.addExact(offset, fieldWidth(fields.get(i)));
            return offset;
        }

        public int byteSize() {
            return fieldOffset(fields.size());
        }
    }

    public enum LifecycleMarker {
        NONE(""),
        INIT("Init"),
        FRAME("Frame"),
        BEFORE_PAUSE("BeforePause"),
        BEFORE_RESUME("BeforeResume"),
        MEMCARD_BOOT("MemcardBoot");

        private final String attributeName;

        LifecycleMarker(String attributeName) {
            this.attributeName = attributeName;
        }

        public String attributeName() {
            return attributeName;
        }

        public static LifecycleMarker forAttribute(String name) {
            for (var marker : values()) {
                if (marker != NONE && marker.attributeName.equals(name)) return marker;
            }
            return NONE;
        }
    }

    public record FunctionDecl(
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            ReadOnlyList<Parameter> parameters,
            ReturnKind returnKind,
            TypeRef returnType,
            TypeRef resultErrorType,
            ReadOnlyList<Attribute> attributes,
            LifecycleMarker lifecycleMarker,
            Block body,
            ApplicationOrigin applicationOrigin,
            Span span)
            implements TopDecl {
        public FunctionDecl(
                String name,
                ReadOnlyList<TypeParameter> typeParameters,
                ReadOnlyList<Parameter> parameters,
                ReturnKind returnKind,
                TypeRef returnType,
                TypeRef resultErrorType,
                ReadOnlyList<Attribute> attributes,
                LifecycleMarker lifecycleMarker,
                Block body,
                Span span) {
            this(
                    name,
                    typeParameters,
                    parameters,
                    returnKind,
                    returnType,
                    resultErrorType,
                    attributes,
                    lifecycleMarker,
                    body,
                    null,
                    span);
        }

        public FunctionDecl(
                String name,
                ReadOnlyList<Parameter> parameters,
                ReturnKind returnKind,
                TypeRef returnType,
                TypeRef resultErrorType,
                ReadOnlyList<Attribute> attributes,
                LifecycleMarker lifecycleMarker,
                Block body,
                Span span) {
            this(
                    name,
                    ReadOnlyList.empty(),
                    parameters,
                    returnKind,
                    returnType,
                    resultErrorType,
                    attributes,
                    lifecycleMarker,
                    body,
                    span);
        }
    }

    /** Source composition is resolved before ordinary type checking and lowering. */
    public record Composition(boolean mixin, TypeRef base, Map<Span, String> memberOrigins) {
        public Composition(boolean mixin, TypeRef base) {
            this(mixin, base, Map.of());
        }

        public Composition {
            memberOrigins = Map.copyOf(memberOrigins);
        }
    }

    public record StructDecl(
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            ReadOnlyList<StructField> fields,
            ReadOnlyList<FunctionDecl> methods,
            ReadOnlyList<CtorDecl> ctors,
            boolean hasBody,
            ReadOnlyList<Attribute> attributes,
            ApplicationOrigin applicationOrigin,
            Composition composition,
            Span span)
            implements TopDecl {
        public StructDecl(
                String name,
                ReadOnlyList<TypeParameter> typeParameters,
                ReadOnlyList<StructField> fields,
                ReadOnlyList<FunctionDecl> methods,
                ReadOnlyList<CtorDecl> ctors,
                boolean hasBody,
                ReadOnlyList<Attribute> attributes,
                ApplicationOrigin origin,
                Span span) {
            this(
                    name,
                    typeParameters,
                    fields,
                    methods,
                    ctors,
                    hasBody,
                    attributes,
                    origin,
                    null,
                    span);
        }

        public StructDecl(
                String name,
                ReadOnlyList<TypeParameter> typeParameters,
                ReadOnlyList<StructField> fields,
                ReadOnlyList<FunctionDecl> methods,
                ReadOnlyList<CtorDecl> ctors,
                boolean hasBody,
                ReadOnlyList<Attribute> attributes,
                Span span) {
            this(name, typeParameters, fields, methods, ctors, hasBody, attributes, null, span);
        }

        public StructDecl(
                String name,
                ReadOnlyList<StructField> fields,
                ReadOnlyList<FunctionDecl> methods,
                ReadOnlyList<CtorDecl> ctors,
                boolean hasBody,
                ReadOnlyList<Attribute> attributes,
                Span span) {
            this(name, ReadOnlyList.empty(), fields, methods, ctors, hasBody, attributes, span);
        }
    }

    public record ContractDecl(
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            ReadOnlyList<FunctionSignature> signatures,
            ReadOnlyList<Attribute> attributes,
            ApplicationOrigin applicationOrigin,
            Span span)
            implements TopDecl {
        public ContractDecl(
                String name,
                ReadOnlyList<TypeParameter> typeParameters,
                ReadOnlyList<FunctionSignature> signatures,
                ReadOnlyList<Attribute> attributes,
                Span span) {
            this(name, typeParameters, signatures, attributes, null, span);
        }

        public ContractDecl(
                String name,
                ReadOnlyList<FunctionSignature> signatures,
                ReadOnlyList<Attribute> attributes,
                Span span) {
            this(name, ReadOnlyList.empty(), signatures, attributes, span);
        }
    }

    public record TypeParameter(String name, Span span) {}

    /** Logical application identity and source provenance; never a runtime template descriptor. */
    public record ApplicationOrigin(
            TopDecl declaration,
            ReadOnlyList<TypeRef> arguments,
            String key,
            String display,
            Span requestedAt,
            ReadOnlyList<String> chain) {
        public ApplicationOrigin(
                TopDecl declaration,
                ReadOnlyList<TypeRef> arguments,
                String key,
                String display,
                Span requestedAt) {
            this(
                    declaration,
                    arguments,
                    key,
                    display,
                    requestedAt,
                    ReadOnlyList.wrap(List.of(display)));
        }
    }

    /**
     * Imported lexical binding; retains the original declaration and the importing source scope.
     */
    public record TypeBindingDecl(String name, TopDecl declaration, Span span, boolean sameModule)
            implements TopDecl {
        public TypeBindingDecl(String name, TopDecl declaration, Span span) {
            this(name, declaration, span, false);
        }
    }

    public record HostDecl(
            String name,
            ReadOnlyList<FunctionSignature> signatures,
            ReadOnlyList<Attribute> attributes,
            Span span)
            implements TopDecl {}

    public record BuiltinTypeDecl(
            String name,
            ReadOnlyList<BuiltinFieldDecl> fields,
            ReadOnlyList<FunctionSignature> signatures,
            ReadOnlyList<Attribute> attributes,
            Span span)
            implements TopDecl {}

    public record ServiceDecl(
            String name,
            ReadOnlyList<FunctionDecl> methods,
            ReadOnlyList<ConstDecl> constants,
            ReadOnlyList<Attribute> attributes,
            Span span)
            implements TopDecl {
        public ServiceDecl(
                String name,
                ReadOnlyList<FunctionDecl> methods,
                ReadOnlyList<Attribute> attributes,
                Span span) {
            this(name, methods, ReadOnlyList.empty(), attributes, span);
        }
    }

    public record ErrorDecl(
            String name, ReadOnlyList<String> cases, ReadOnlyList<Attribute> attributes, Span span)
            implements TopDecl {}

    public record EnumDecl(
            String name,
            ReadOnlyList<EnumCase> cases,
            ReadOnlyList<Attribute> attributes,
            Span span)
            implements TopDecl {}

    public record GlobalDecl(String name, TypeRef explicitType, Expression initializer, Span span)
            implements TopDecl {}

    public record ConstDecl(
            String name,
            TypeRef explicitType,
            Expression initializer,
            ReadOnlyList<Attribute> attributes,
            Span span)
            implements TopDecl {}

    public record ImplementsDecl(
            ReadOnlyList<TypeParameter> typeParameters,
            TypeRef contractType,
            TypeRef ownerType,
            String binderName,
            ReadOnlyList<FunctionDecl> methods,
            boolean override,
            boolean sealed,
            PreviousImplementation previousImplementation,
            Span span)
            implements TopDecl {
        public ImplementsDecl(
                ReadOnlyList<TypeParameter> parameters,
                TypeRef contract,
                TypeRef owner,
                String binder,
                ReadOnlyList<FunctionDecl> methods,
                boolean override,
                boolean sealed,
                Span span) {
            this(parameters, contract, owner, binder, methods, override, sealed, null, span);
        }

        public ImplementsDecl(
                ReadOnlyList<TypeParameter> parameters,
                TypeRef contract,
                TypeRef owner,
                String binder,
                ReadOnlyList<FunctionDecl> methods,
                Span span) {
            this(parameters, contract, owner, binder, methods, false, false, span);
        }

        public ImplementsDecl(
                TypeRef contractType,
                String ownerName,
                String binderName,
                ReadOnlyList<FunctionDecl> methods,
                Span span) {
            this(
                    ReadOnlyList.empty(),
                    contractType,
                    TypeRef.simple(ownerName, span),
                    binderName,
                    methods,
                    span);
        }

        public ImplementsDecl(
                String contractName,
                String ownerName,
                String binderName,
                ReadOnlyList<FunctionDecl> methods,
                Span span) {
            this(TypeRef.simple(contractName, span), ownerName, binderName, methods, span);
        }

        public String contractName() {
            return contractType.surface();
        }

        public String ownerName() {
            return ownerType.surface();
        }
    }

    /** Source declarations selected for base calls in an override. */
    public record PreviousImplementation(String ownerName, ReadOnlyList<FunctionDecl> methods) {}

    public record InvalidDecl(String reason, Span span) implements TopDecl {}

    public record Parameter(String name, TypeRef typeRef, Span span) {}

    public record CtorDecl(
            String name, ReadOnlyList<Parameter> parameters, Block body, Span span) {}

    public record TypeRef(
            TypeRefKind kind,
            String name,
            ReadOnlyList<NamedTypeField> fields,
            TypeRef inner,
            ReadOnlyList<TypeRef> arguments,
            Span span) {
        public TypeRef(
                TypeRefKind kind,
                String name,
                ReadOnlyList<NamedTypeField> fields,
                TypeRef inner,
                Span span) {
            this(kind, name, fields, inner, ReadOnlyList.empty(), span);
        }

        public static TypeRef applied(String name, ReadOnlyList<TypeRef> arguments, Span span) {
            return new TypeRef(
                    TypeRefKind.SIMPLE, name, ReadOnlyList.empty(), null, arguments, span);
        }

        public String surface() {
            return switch (kind) {
                case SIMPLE ->
                        name
                                + (arguments.isEmpty()
                                        ? ""
                                        : "<"
                                                + arguments.stream()
                                                        .map(TypeRef::surface)
                                                        .collect(Collectors.joining(", "))
                                                + ">");
                case ARRAY -> "array<" + inner.surface() + ">";
                case ROM_ARRAY -> "rom_array<" + inner.surface() + ">";
                case ROM_TABLE -> "rom_table";
                case ROM_MAP -> "rom_map<str, " + inner.surface() + ">";
                case OPTIONAL -> "optional " + inner.surface();
                case GROUP -> "(" + inner.surface() + ")";
                case FN ->
                        "Fn("
                                + fields.stream()
                                        .map(f -> f.typeRef().surface())
                                        .collect(Collectors.joining(", "))
                                + ") -> "
                                + inner.surface();
                case NAMED_TUPLE ->
                        "("
                                + fields.stream()
                                        .map(f -> f.label() + ": " + f.typeRef().surface())
                                        .collect(Collectors.joining(", "))
                                + ")";
                case UNIT -> "void";
                case SELF -> "Self";
                case ERROR -> "?";
            };
        }

        public static TypeRef function(
                ReadOnlyList<NamedTypeField> inputs, TypeRef output, Span span) {
            return new TypeRef(TypeRefKind.FN, "Fn", inputs, output, span);
        }

        public static TypeRef simple(final String name, final Span span) {
            return new TypeRef(TypeRefKind.SIMPLE, name, ReadOnlyList.empty(), null, span);
        }

        public static TypeRef self(final Span span) {
            return new TypeRef(TypeRefKind.SELF, "Self", ReadOnlyList.empty(), null, span);
        }

        public static TypeRef romArray(final TypeRef inner, final Span span) {
            return new TypeRef(
                    TypeRefKind.ROM_ARRAY, "rom_array", ReadOnlyList.empty(), inner, span);
        }

        public static TypeRef romTable(Span span) {
            return new TypeRef(
                    TypeRefKind.ROM_TABLE, "rom_table", ReadOnlyList.empty(), null, span);
        }

        public static TypeRef romMap(final TypeRef inner, final Span span) {
            return new TypeRef(TypeRefKind.ROM_MAP, "rom_map", ReadOnlyList.empty(), inner, span);
        }

        public static TypeRef array(final TypeRef inner, final Span span) {
            return new TypeRef(TypeRefKind.ARRAY, "array", ReadOnlyList.empty(), inner, span);
        }

        public static TypeRef optional(final TypeRef inner, final Span span) {
            return new TypeRef(TypeRefKind.OPTIONAL, "optional", ReadOnlyList.empty(), inner, span);
        }

        public static TypeRef unit(final Span span) {
            return new TypeRef(TypeRefKind.UNIT, "void", ReadOnlyList.empty(), null, span);
        }

        public static TypeRef group(final TypeRef inner, final Span span) {
            return new TypeRef(TypeRefKind.GROUP, "group", ReadOnlyList.empty(), inner, span);
        }

        public static TypeRef namedTuple(
                final ReadOnlyList<NamedTypeField> fields, final Span span) {
            return new TypeRef(TypeRefKind.NAMED_TUPLE, "tuple", fields, null, span);
        }

        public static TypeRef error(final Span span) {
            return new TypeRef(TypeRefKind.ERROR, "<error>", ReadOnlyList.empty(), null, span);
        }
    }

    public record NamedTypeField(String label, TypeRef typeRef, Span span) {}

    public record StructField(
            String name,
            TypeRef typeRef,
            boolean isPublic,
            boolean isMutable,
            Expression defaultValue,
            Span span) {
        public StructField(
                String name, TypeRef typeRef, boolean isPublic, boolean isMutable, Span span) {
            this(name, typeRef, isPublic, isMutable, null, span);
        }
    }

    public record BuiltinFieldDecl(
            String name,
            TypeRef typeRef,
            boolean isPublic,
            ReadOnlyList<Attribute> attributes,
            Span span) {}

    public record FunctionSignature(
            String name,
            ReadOnlyList<Parameter> parameters,
            ReturnKind returnKind,
            TypeRef returnType,
            TypeRef resultErrorType,
            ReadOnlyList<Attribute> attributes,
            Span span) {}

    public record EnumCase(String name, Long explicitValue, Span span) {}

    public enum AssignOperator {
        ASSIGN,
        ADD_ASSIGN,
        SUB_ASSIGN,
        MUL_ASSIGN,
        DIV_ASSIGN,
        MOD_ASSIGN
    }

    public sealed interface Statement
            permits LetStatement,
                    AssignStatement,
                    ReturnStatement,
                    IfStatement,
                    ForStatement,
                    WhileStatement,
                    BreakStatement,
                    ContinueStatement,
                    ExpressionStatement {
        Span span();
    }

    public record Block(ReadOnlyList<Statement> statements, Expression tailExpression, Span span) {}

    public record LValue(
            String rootName, ReadOnlyList<String> pathSegments, Span span, Expression expression) {
        public LValue(String rootName, ReadOnlyList<String> pathSegments, Span span) {
            this(rootName, pathSegments, span, null);
        }
    }

    public record LetStatement(
            boolean isConst,
            String name,
            Span nameSpan,
            TypeRef explicitType,
            Expression initializer,
            Span span)
            implements Statement {}

    public record AssignStatement(
            LValue target, AssignOperator operator, Expression value, Span span)
            implements Statement {}

    public record ReturnStatement(Expression value, Span span) implements Statement {}

    public record IfStatement(
            Expression condition,
            Block thenBlock,
            IfStatement elseIf,
            Block elseBlock,
            Span span,
            String bindingName,
            Span bindingSpan)
            implements Statement {
        public IfStatement(
                Expression condition,
                Block thenBlock,
                IfStatement elseIf,
                Block elseBlock,
                Span span) {
            this(condition, thenBlock, elseIf, elseBlock, span, null, null);
        }
    }

    public record ForStatement(
            String iteratorName,
            TypeRef iteratorType,
            Expression fromExpression,
            Expression untilExpression,
            Expression stepExpression,
            Block body,
            Span span)
            implements Statement {}

    public record WhileStatement(Expression condition, Block body, Span span)
            implements Statement {}

    public record BreakStatement(Span span) implements Statement {}

    public record ContinueStatement(Span span) implements Statement {}

    public record ExpressionStatement(Expression expression, Span span) implements Statement {}

    public sealed interface Expression
            permits IdentifierExpr,
                    IntLiteralExpr,
                    FloatLiteralExpr,
                    BoundedLiteralExpr,
                    StringLiteralExpr,
                    BoolLiteralExpr,
                    UnaryExpr,
                    BinaryExpr,
                    ApplyExpr,
                    ElseExpr,
                    IfExpr,
                    SwitchExpr,
                    HandleExpr,
                    AsExpr,
                    CallExpr,
                    MemberExpr,
                    IndexExpr,
                    ArrayLiteralExpr,
                    PropagateExpr,
                    GroupExpr,
                    ThisExpr,
                    NewExpr,
                    LambdaExpr,
                    SomeExpr,
                    NoneExpr,
                    OkExpr,
                    ErrExpr,
                    UnitExpr,
                    TupleExpr,
                    BlockExpr {
        Span span();
    }

    public record IdentifierExpr(
            String name,
            ReadOnlyList<TypeRef> typeArguments,
            boolean applied,
            Span span,
            String authoredName)
            implements Expression {
        public IdentifierExpr(
                String name, ReadOnlyList<TypeRef> typeArguments, boolean applied, Span span) {
            this(name, typeArguments, applied, span, name);
        }

        public IdentifierExpr(String name, Span span) {
            this(name, ReadOnlyList.empty(), false, span);
        }
    }

    public record IntLiteralExpr(long value, Span span) implements Expression {}

    public record FloatLiteralExpr(double value, Span span) implements Expression {}

    public record BoundedLiteralExpr(int value, Span span) implements Expression {}

    public record StringLiteralExpr(String value, Span span) implements Expression {}

    public record BoolLiteralExpr(boolean value, Span span) implements Expression {}

    public record UnaryExpr(String operator, Expression expression, Span span)
            implements Expression {}

    public record BinaryExpr(String operator, Expression left, Expression right, Span span)
            implements Expression {}

    public record ApplyExpr(Expression callee, Expression argument, Span span)
            implements Expression {}

    public record ElseExpr(Expression optionalExpression, Expression fallbackExpression, Span span)
            implements Expression {}

    public record IfExpr(
            Expression condition, Block thenBlock, Expression elseExpression, Span span)
            implements Expression {}

    public sealed interface SwitchPattern
            permits WildcardSwitchPattern, LiteralSwitchPattern, EnumCaseSwitchPattern {
        Span span();
    }

    public enum WildcardSwitchKind {
        DEFAULT,
        UNDERSCORE,
        RECOVERY
    }

    public record WildcardSwitchPattern(WildcardSwitchKind kind, Span span)
            implements SwitchPattern {}

    public record LiteralSwitchPattern(Expression literal, Span span) implements SwitchPattern {}

    public record EnumCaseSwitchPattern(ErrorPath path, Span span) implements SwitchPattern {}

    public record SwitchArm(SwitchPattern pattern, Block block, Span span) {}

    public record SwitchExpr(Expression selector, ReadOnlyList<SwitchArm> arms, Span span)
            implements Expression {}

    public sealed interface HandlePattern permits WildcardHandlePattern, ErrorPathHandlePattern {
        Span span();
    }

    public record WildcardHandlePattern(Span span) implements HandlePattern {}

    public record ErrorPathHandlePattern(ErrorPath path, Span span) implements HandlePattern {}

    public record HandleArm(HandlePattern pattern, ErrorPath remapTarget, Block block, Span span) {}

    public record HandleExpr(Expression value, ReadOnlyList<HandleArm> arms, Span span)
            implements Expression {}

    public record AsExpr(Expression expression, TypeRef contractType, Span span)
            implements Expression {
        public AsExpr(Expression expression, String contractName, Span span) {
            this(expression, TypeRef.simple(contractName, span), span);
        }

        public String contractName() {
            return contractType.surface();
        }
    }

    public record CallExpr(
            Expression callee, ReadOnlyList<Expression> arguments, Span span, boolean incomplete)
            implements Expression {
        public CallExpr(Expression callee, ReadOnlyList<Expression> arguments, Span span) {
            this(callee, arguments, span, false);
        }
    }

    public record IndexExpr(Expression receiver, Expression index, Span span)
            implements Expression {}

    public record ArrayLiteralExpr(ReadOnlyList<Expression> elements, Span span)
            implements Expression {}

    public record MemberExpr(Expression receiver, String memberName, Span span)
            implements Expression {}

    public record PropagateExpr(Expression expression, Span span) implements Expression {}

    public record GroupExpr(Expression expression, Span span) implements Expression {}

    public record ThisExpr(Span span) implements Expression {}

    public record NewExpr(
            String typeName,
            String ctorName,
            ReadOnlyList<Expression> arguments,
            TypeRef explicitType,
            boolean diamond,
            Span typeNameSpan,
            Span span,
            String authoredTypeName)
            implements Expression {
        public NewExpr(
                String typeName,
                String ctorName,
                ReadOnlyList<Expression> arguments,
                TypeRef explicitType,
                boolean diamond,
                Span typeNameSpan,
                Span span) {
            this(
                    typeName,
                    ctorName,
                    arguments,
                    explicitType,
                    diamond,
                    typeNameSpan,
                    span,
                    typeName);
        }

        public NewExpr(
                String typeName,
                String ctorName,
                ReadOnlyList<Expression> arguments,
                TypeRef explicitType,
                boolean diamond,
                Span span) {
            this(typeName, ctorName, arguments, explicitType, diamond, span, span);
        }

        public NewExpr(
                String typeName, String ctorName, ReadOnlyList<Expression> arguments, Span span) {
            this(typeName, ctorName, arguments, null, false, span, span);
        }
    }

    public record LambdaExpr(
            ReadOnlyList<IdentifierExpr> captures,
            ReadOnlyList<Parameter> parameters,
            TypeRef returnType,
            Block body,
            Span span)
            implements Expression {
        public TypeRef functionType() {
            return TypeRef.function(
                    ReadOnlyList.wrap(
                            parameters.stream()
                                    .map(p -> new NamedTypeField(null, p.typeRef(), p.span()))
                                    .toList()),
                    returnType,
                    span);
        }
    }

    public record SomeExpr(Expression value, Span span) implements Expression {}

    public record NoneExpr(Span span) implements Expression {}

    public record OkExpr(Expression value, Span span) implements Expression {}

    public record ErrExpr(ErrorPath errorPath, Span span) implements Expression {}

    public record UnitExpr(Span span) implements Expression {}

    public record TupleItem(String label, Expression expression, Span span) {}

    public record TupleExpr(ReadOnlyList<TupleItem> items, Span span) implements Expression {}

    public record BlockExpr(Block block, Span span) implements Expression {}

    public record ErrorPath(ReadOnlyList<String> segments, Span span) {}

    // Barrel declarations are represented explicitly for linking-visible declaration families.
    public sealed interface BarrelItem
            permits BarrelFunctionItem,
                    BarrelRomItem,
                    BarrelStructItem,
                    BarrelContractItem,
                    BarrelHostItem,
                    BarrelErrorItem,
                    BarrelEnumItem,
                    BarrelServiceItem,
                    BarrelGlobalItem,
                    BarrelConstItem {
        String name();

        Visibility visibility();

        Span span();
    }

    public enum Visibility {
        MOD,
        PUB
    }

    public record BarrelFunctionItem(
            Visibility visibility,
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            ReadOnlyList<TypeRef> parameterTypes,
            ReturnKind returnKind,
            TypeRef returnType,
            TypeRef resultErrorType,
            Span span)
            implements BarrelItem {
        public BarrelFunctionItem(
                Visibility visibility,
                String name,
                ReadOnlyList<TypeRef> parameterTypes,
                ReturnKind returnKind,
                TypeRef returnType,
                TypeRef resultErrorType,
                Span span) {
            this(
                    visibility,
                    name,
                    ReadOnlyList.empty(),
                    parameterTypes,
                    returnKind,
                    returnType,
                    resultErrorType,
                    span);
        }
    }

    public record BarrelRomItem(Visibility visibility, String name, Span span, Span keywordSpan)
            implements BarrelItem {
        public BarrelRomItem(Visibility visibility, String name, Span span) {
            this(visibility, name, span, Span.none());
        }
    }

    public record BarrelStructItem(
            Visibility visibility,
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            boolean mixin,
            Span span)
            implements BarrelItem {
        public BarrelStructItem(
                Visibility visibility,
                String name,
                ReadOnlyList<TypeParameter> parameters,
                Span span) {
            this(visibility, name, parameters, false, span);
        }

        public BarrelStructItem(Visibility visibility, String name, Span span) {
            this(visibility, name, ReadOnlyList.empty(), span);
        }
    }

    public record BarrelContractItem(
            Visibility visibility,
            String name,
            ReadOnlyList<TypeParameter> typeParameters,
            Span span)
            implements BarrelItem {
        public BarrelContractItem(Visibility visibility, String name, Span span) {
            this(visibility, name, ReadOnlyList.empty(), span);
        }
    }

    public record BarrelHostItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}

    public record BarrelErrorItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}

    public record BarrelEnumItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}

    public record BarrelServiceItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}

    public record BarrelGlobalItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}

    public record BarrelConstItem(Visibility visibility, String name, Span span)
            implements BarrelItem {}
}
