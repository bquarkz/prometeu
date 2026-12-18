package p.studio.compiler.pbs;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.BankRoute;
import p.studio.api.project.EditorScene.BehaviourReferenceField;
import p.studio.api.project.EditorScene.IntegerField;
import p.studio.api.project.EditorScene.Vector2;
import p.studio.api.project.EditorScene.Vector2Field;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.utilities.structures.ReadOnlyList;

/** Shared by the ROM writer and the Studio's read-only schema discovery. */
public record PbsBehaviourFields(
        Map<String, String> keysByMember,
        Map<String, IntegerField> bySerializedKey,
        Map<String, BehaviourReferenceField> references,
        Map<String, BehaviourReferenceField> bankFields,
        Map<String, Vector2Field> vectors) {
    public static String model(BankRoute kind) {
        return switch (kind) {
            case SFX -> "SfxDef";
            case TILE -> "TileRef";
            case PALETTE -> "PaletteRef";
            case DATA -> throw new IllegalArgumentException("Data has a nominal type");
        };
    }

    public static PbsBehaviourFields describe(PbsAst.RomDecl rom) {
        var keys = new LinkedHashMap<String, String>();
        var fields = new LinkedHashMap<String, IntegerField>();
        var references = new LinkedHashMap<String, BehaviourReferenceField>();
        var banks = new LinkedHashMap<String, BehaviourReferenceField>();
        var vectors = new LinkedHashMap<String, Vector2Field>();
        var usedKeys = new HashSet<String>();
        for (var member : rom.fields()) {
            String name = member.name();
            try {
                var builder = new FieldBuilder(name, rom.fieldDefaults().get(name));
                for (var attribute : rom.fieldAttributes().getOrDefault(name, ReadOnlyList.empty()))
                    builder.add(attribute);
                if (!usedKeys.add(builder.key))
                    throw new IllegalArgumentException("Duplicate serialized key " + builder.key);
                if (builder.bank == null
                        && builder.targetType == null
                        && !member.typeRef().surface().equals("int")
                        && rom.fieldAttributes()
                                .getOrDefault(name, ReadOnlyList.empty())
                                .isEmpty()) {
                    builder.bank = EditorScene.BankRoute.DATA;
                    builder.targetType = member.typeRef().surface();
                }
                String expected =
                        builder.seen.contains("Vec2")
                                ? "Vec2Def"
                                : builder.bank == null
                                        ? "int"
                                        : builder.bank == EditorScene.BankRoute.DATA
                                                ? builder.targetType
                                                : model(builder.bank);
                if (!member.typeRef().surface().equals(expected))
                    throw new IllegalArgumentException("Expected " + expected + " field");
                if (builder.seen.contains("Vec2")) {
                    if (builder.bank != null
                            || builder.targetType != null
                            || builder.initial != null
                            || builder.code != null
                            || builder.legacyMin != null && builder.seen.contains("Range")
                            || builder.seen.stream()
                                    .anyMatch(a ->
                                            !a.equals("Vec2")
                                                    && !a.equals("Field")
                                                    && !a.equals("Label")
                                                    && !a.equals("Range")))
                        throw new IllegalArgumentException(
                                "Vec2 cannot be combined with other field attributes");
                    vectors.put(
                            builder.key,
                            new Vector2Field(
                                    builder.legacyMin == null ? builder.min : builder.legacyMin,
                                    builder.max == null ? Integer.MAX_VALUE : builder.max,
                                    new Vector2(0, 0),
                                    builder.labels,
                                    builder.text));
                } else if (builder.bank != null) banks.put(builder.key, builder.finishReference());
                else if (builder.targetType != null)
                    references.put(builder.key, builder.finishReference());
                else fields.put(builder.key, builder.finish());
                keys.put(name, builder.key);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(
                        rom.name() + "." + name + ": " + invalid.getMessage(), invalid);
            }
        }
        return new PbsBehaviourFields(keys, fields, references, banks, vectors);
    }

    private static final class FieldBuilder {
        String key;
        Integer initial;
        Integer legacyMin;
        final Map<String, String> labels = new HashMap<>();
        final Set<String> seen = new HashSet<>();
        int min = Integer.MIN_VALUE;
        Integer max;
        String code;
        String text;
        String tipCode;
        String tipText;
        String targetType;
        BankRoute bank;
        boolean optional;

        FieldBuilder(String key, Integer initial) {
            this.key = key;
            this.initial = initial;
        }

        void add(PbsAst.Attribute attribute) {
            if (!seen.add(attribute.name()))
                throw new IllegalArgumentException("Duplicate " + attribute.name());
            var args = new LinkedHashMap<String, PbsAst.AttributeValue>();
            for (var arg : attribute.arguments())
                if (args.putIfAbsent(arg.name(), arg.value()) != null)
                    throw new IllegalArgumentException("Duplicate argument " + arg.name());
            switch (attribute.name()) {
                case "Bank" ->
                        bank =
                                EditorScene.BankRoute.require(
                                        bankArgument(args.remove("type"), "type"),
                                        bankArgument(args.remove("route"), "route"));
                case "BehaviourRef" -> {
                    targetType = string(args.remove("target"), "target");
                    if (!PbsLexer.isIdentifierLexeme(targetType))
                        throw new IllegalArgumentException("Expected a concrete behaviour type");
                    if (args.containsKey("allowMissing")) {
                        if (!(args.remove("allowMissing")
                                instanceof PbsAst.AttributeBoolValue flag))
                            throw new IllegalArgumentException("Expected boolean for allowMissing");
                        optional = flag.value();
                    }
                }
                case "Field" -> {
                    if (args.containsKey("name")) key = string(args.remove("name"), "name");
                    if (args.containsKey("initial")) {
                        if (initial != null)
                            throw new IllegalArgumentException("Two defaults for the same field");
                        initial = integer(args.remove("initial"), "initial");
                    }
                    if (args.containsKey("min")) legacyMin = integer(args.remove("min"), "min");
                    for (var it = args.entrySet().iterator(); it.hasNext(); ) {
                        var entry = it.next();
                        if (entry.getKey().startsWith("label_")) {
                            labels.put(
                                    entry.getKey().substring(6).replace('_', '-'),
                                    string(entry.getValue(), entry.getKey()));
                            it.remove();
                        }
                    }
                }
                case "Range" -> {
                    min = integer(args.remove("min"), "min");
                    max = integer(args.remove("max"), "max");
                }
                case "Stepper" -> {}
                case "Vec2" -> {}
                case "Label" -> {
                    if (args.containsKey("code")) code = string(args.remove("code"), "code");
                    if (args.containsKey("text")) text = string(args.remove("text"), "text");
                    if (code == null && text == null)
                        throw new IllegalArgumentException("Label needs code or text");
                }
                case "Tip" -> {
                    if (args.containsKey("code")) tipCode = string(args.remove("code"), "code");
                    if (args.containsKey("text")) tipText = string(args.remove("text"), "text");
                    if (tipCode == null && tipText == null)
                        throw new IllegalArgumentException("Tip needs code or text");
                }
                default ->
                        throw new IllegalArgumentException(
                                "Unknown field attribute " + attribute.name());
            }
            if (!args.isEmpty())
                throw new IllegalArgumentException(
                        "Unknown " + attribute.name() + " arguments " + args.keySet());
        }

        private static String bankArgument(PbsAst.AttributeValue value, String name) {
            if (value instanceof PbsAst.AttributeIdentifierValue id) return id.value();
            return string(value, name);
        }

        BehaviourReferenceField finishReference() {
            if (targetType != null && bank != null && bank != EditorScene.BankRoute.DATA)
                throw new IllegalArgumentException("Conflicting reference types");
            if (initial != null
                    || legacyMin != null
                    || seen.contains("Range")
                    || seen.contains("Stepper")
                    || !labels.isEmpty()
                    || code != null
                    || tipCode != null
                    || tipText != null)
                throw new IllegalArgumentException(
                        "BehaviourRef fields accept a serialized name and label text only");
            return new BehaviourReferenceField(targetType, optional, text, bank);
        }

        IntegerField finish() {
            if (legacyMin != null && seen.contains("Range"))
                throw new IllegalArgumentException("Conflicting minimum declarations");
            if (!labels.isEmpty() && seen.contains("Label"))
                throw new IllegalArgumentException("Conflicting label declarations");
            return new IntegerField(
                    labels,
                    code,
                    text,
                    legacyMin == null ? min : legacyMin,
                    max,
                    initial == null ? 0 : initial,
                    seen.contains("Stepper"),
                    Map.of(),
                    tipCode,
                    tipText);
        }

        private static int integer(PbsAst.AttributeValue value, String argument) {
            if (value instanceof PbsAst.AttributeIntValue n
                    && n.value() >= Integer.MIN_VALUE
                    && n.value() <= Integer.MAX_VALUE) return (int) n.value();
            throw new IllegalArgumentException("Expected i32 for " + argument);
        }

        private static String string(PbsAst.AttributeValue value, String argument) {
            if (value instanceof PbsAst.AttributeStringValue s) {
                var decoded = PbsSourceNames.decodeString(s.value());
                if (!decoded.isBlank()) return decoded;
            }
            throw new IllegalArgumentException("Expected nonblank string for " + argument);
        }
    }
}
