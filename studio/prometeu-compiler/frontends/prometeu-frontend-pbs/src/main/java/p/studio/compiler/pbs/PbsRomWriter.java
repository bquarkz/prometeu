package p.studio.compiler.pbs;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.IRRomAsset;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsRomWriter {
    private static boolean supportsField(PbsAst.TypeRef type, PbsRomModels models) {
        return switch (type.kind()) {
            case ROM_ARRAY, ROM_MAP ->
                    "int".equals(type.inner().surface()) || models.resolve(type.inner()) != null;
            case ROM_TABLE -> true;
            case SIMPLE ->
                    "int".equals(type.surface())
                            || "str".equals(type.surface())
                            || models.resolve(type) != null;
            default -> false;
        };
    }

    static ReadOnlyList<IRRomAsset> encode(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> supplemental,
            FESurfaceContext surface,
            DiagnosticSink diagnostics) {
        var models = new PbsRomModels(ast, supplemental);
        var records = new TreeMap<Integer, IRRomAsset>();
        for (var declaration : ast.topDecls()) {
            if (!(declaration instanceof PbsAst.RomDecl model)) continue;
            PbsBehaviourFields form = null;
            if (model.attributes().stream()
                    .anyMatch(
                            a -> a.name().equals("Behaviour") || a.name().equals("BehaviourUI"))) {
                try {
                    form = PbsBehaviourFields.describe(model);
                } catch (IllegalArgumentException invalid) {
                    Diagnostics.error(
                            diagnostics, "E_ROM_FIELD_SCHEMA", invalid.getMessage(), model.span());
                    continue;
                }
            }
            for (var field : model.fields()) {
                var type = field.typeRef().surface();
                if (!supportsField(field.typeRef(), models)) {
                    Diagnostics.error(
                            diagnostics,
                            "E_ROM_FIELD_TYPE",
                            "Unsupported ROM field type "
                                    + type
                                    + " at "
                                    + model.name()
                                    + "."
                                    + field.name(),
                            field.span());
                }
            }
            for (var asset : surface.assets()) {
                if (!model.name().equals(asset.romModel())) continue;
                int headerSize = model.byteSize();
                long recordSize = headerSize;
                for (var field : model.fields()) {
                    if (field.typeRef().kind() == PbsAst.TypeRefKind.ROM_ARRAY
                            && asset.romValues().get(field.name()) instanceof List<?> elements) {
                        recordSize += (long) elements.size() * Integer.BYTES;
                    } else if ((field.typeRef().kind() == PbsAst.TypeRefKind.ROM_MAP
                                    || field.typeRef().kind() == PbsAst.TypeRefKind.ROM_TABLE)
                            && asset.romValues().get(field.name()) instanceof Map<?, ?> entries) {
                        recordSize += (long) entries.size() * 2 * Integer.BYTES;
                    }
                }
                if (recordSize > Integer.MAX_VALUE) {
                    Diagnostics.error(
                            diagnostics,
                            "E_ROM_ASSET_SIZE",
                            "ROM asset too large: " + asset.address(),
                            model.span());
                    continue;
                }
                var bytes = ByteBuffer.allocate((int) recordSize).order(ByteOrder.LITTLE_ENDIAN);
                bytes.position(headerSize);
                int offset = 0;
                int defaultsUsed = 0;
                var strings = new ArrayList<IRRomAsset.StringField>();
                for (var field : model.fields()) {
                    var type = field.typeRef().surface();
                    String storedKey =
                            form == null ? field.name() : form.keysByMember().get(field.name());
                    var value = asset.romValues().get(storedKey);
                    // Scene definitions predating HUD have an empty UI branch.
                    if (!asset.romValues().containsKey(storedKey)
                            && "SceneDef".equals(model.name())
                            && "ui".equals(field.name())
                            && field.typeRef().kind() == PbsAst.TypeRefKind.ROM_ARRAY) {
                        value = List.of();
                        defaultsUsed++;
                    }
                    if (!asset.romValues().containsKey(storedKey)
                            && model.fieldDefaults().containsKey(field.name())) {
                        value = model.fieldDefaults().get(field.name());
                        defaultsUsed++;
                    }
                    var referencedModel = models.resolve(field.typeRef());
                    if (referencedModel != null) {
                        var location = asset.address() + "." + field.name();
                        var target =
                                resolveTarget(
                                        value,
                                        referencedModel.name(),
                                        surface,
                                        location,
                                        field.span(),
                                        diagnostics);
                        if (target != null) bytes.putInt(offset, target.assetId());
                    } else if ("int".equals(type) && value instanceof Integer number) {
                        if (form != null) {
                            var spec = form.bySerializedKey().get(storedKey);
                            var reference = form.references().get(storedKey);
                            boolean outside =
                                    spec != null
                                            ? number < spec.minimum() || number > spec.maximum()
                                            : number < (reference.optional() ? -1 : 0);
                            if (outside)
                                Diagnostics.error(
                                        diagnostics,
                                        "E_ROM_ASSET_FIELD",
                                        "Out of range at " + asset.address() + "." + storedKey,
                                        field.span());
                        }
                        bytes.putInt(offset, number);
                    } else if ("str".equals(type) && value instanceof String text) {
                        strings.add(new IRRomAsset.StringField(offset, text));
                    } else if ((field.typeRef().kind() == PbsAst.TypeRefKind.ROM_MAP
                                    || field.typeRef().kind() == PbsAst.TypeRefKind.ROM_TABLE)
                            && value instanceof Map<?, ?> entries) {
                        String location = asset.address() + "." + field.name();
                        record Entry(String key, byte[] utf8, int value) {}
                        var sorted = new ArrayList<Entry>(entries.size());
                        var encoder = StandardCharsets.UTF_8.newEncoder();
                        var valueModel = models.resolve(field.typeRef().inner());
                        for (var pair : entries.entrySet()) {
                            if (!(pair.getKey() instanceof String key) || !encoder.canEncode(key)) {
                                Diagnostics.error(
                                        diagnostics,
                                        "E_ROM_ASSET_FIELD",
                                        "Invalid string key at " + location,
                                        field.span());
                            } else if (field.typeRef().kind() == PbsAst.TypeRefKind.ROM_TABLE
                                    || valueModel != null) {
                                String modelName = valueModel == null ? key : valueModel.name();
                                var target =
                                        resolveTarget(
                                                pair.getValue(),
                                                modelName,
                                                surface,
                                                location + "[" + key + "]",
                                                field.span(),
                                                diagnostics);
                                if (target != null)
                                    sorted.add(
                                            new Entry(
                                                    key,
                                                    key.getBytes(StandardCharsets.UTF_8),
                                                    target.assetId()));
                            } else if (!(pair.getValue() instanceof Integer number)) {
                                Diagnostics.error(
                                        diagnostics,
                                        "E_ROM_ASSET_FIELD",
                                        "Expected int at " + location + "[" + key + "]",
                                        field.span());
                            } else {
                                sorted.add(
                                        new Entry(
                                                key, key.getBytes(StandardCharsets.UTF_8), number));
                            }
                        }
                        sorted.sort(Comparator.comparing(Entry::utf8, Arrays::compareUnsigned));
                        bytes.putInt(offset, bytes.position());
                        bytes.putInt(offset + Integer.BYTES, sorted.size());
                        for (var entry : sorted) {
                            strings.add(new IRRomAsset.StringField(bytes.position(), entry.key()));
                            bytes.putInt(0);
                            bytes.putInt(entry.value());
                        }
                    } else if (field.typeRef().kind() == PbsAst.TypeRefKind.ROM_ARRAY
                            && value instanceof List<?> elements) {
                        bytes.putInt(offset, bytes.position());
                        bytes.putInt(offset + Integer.BYTES, elements.size());
                        var elementModel = models.resolve(field.typeRef().inner());
                        for (int index = 0; index < elements.size(); index++) {
                            if (elementModel != null) {
                                var location =
                                        asset.address() + "." + field.name() + "[" + index + "]";
                                var target =
                                        resolveTarget(
                                                elements.get(index),
                                                elementModel.name(),
                                                surface,
                                                location,
                                                field.span(),
                                                diagnostics);
                                bytes.putInt(target == null ? 0 : target.assetId());
                            } else if (elements.get(index) instanceof Integer number) {
                                bytes.putInt(number);
                            } else {
                                Diagnostics.error(
                                        diagnostics,
                                        "E_ROM_ASSET_FIELD",
                                        "Expected int at "
                                                + asset.address()
                                                + "."
                                                + field.name()
                                                + "["
                                                + index
                                                + "]",
                                        field.span());
                            }
                        }
                    } else {
                        Diagnostics.error(
                                diagnostics,
                                "E_ROM_ASSET_FIELD",
                                "Expected " + type + " at " + asset.address() + "." + field.name(),
                                field.span());
                    }
                    offset += PbsAst.RomDecl.fieldWidth(field);
                }
                if (asset.romValues().size() + defaultsUsed != model.fields().size()) {
                    Diagnostics.error(
                            diagnostics,
                            "E_ROM_ASSET_FIELD",
                            "Field list differs from " + model.name() + " for " + asset.address(),
                            model.span());
                }
                strings.sort(Comparator.comparingInt(IRRomAsset.StringField::offset));
                if (records.putIfAbsent(
                                asset.assetId(),
                                new IRRomAsset(
                                        asset.assetId(), bytes.array(), ReadOnlyList.wrap(strings)))
                        != null) {
                    Diagnostics.error(
                            diagnostics,
                            "E_ROM_ASSET_ID",
                            "Ambiguous ROM asset ID " + asset.assetId() + " for " + asset.address(),
                            model.span());
                }
            }
        }
        return ReadOnlyList.wrap(records.values());
    }

    private static FESurfaceContext.AssetTarget resolveTarget(
            Object value,
            String model,
            FESurfaceContext surface,
            String location,
            Span span,
            DiagnosticSink diagnostics) {
        if (value instanceof FESurfaceContext.AssetTarget local) {
            if (model.equals(local.romModel())) return local;
            Diagnostics.error(
                    diagnostics,
                    "E_ROM_ASSET_REF",
                    location + ": expected " + model + ", found " + local.romModel(),
                    span);
            return null;
        }
        if (!(value instanceof Map<?, ?> object)
                || object.size() != 1
                || !(object.get("asset_uuid") instanceof String uuid)) {
            Diagnostics.error(
                    diagnostics,
                    "E_ROM_ASSET_REF",
                    location + " requires an object containing asset_uuid",
                    span);
            return null;
        }
        String reason;
        if (!validUuid(uuid)) {
            reason = "invalid UUID";
        } else {
            var candidates =
                    surface.targetsByUuid().getOrDefault(uuid.toLowerCase(Locale.ROOT), List.of());
            if (candidates.isEmpty()) reason = "unknown target";
            else if (candidates.size() > 1) reason = "ambiguous target";
            else {
                var target = candidates.getFirst();
                if (!target.included()) reason = "target excluded from build";
                else if (!model.equals(target.romModel()))
                    reason =
                            "expected ROM "
                                    + model
                                    + ", found "
                                    + (target.romModel() == null
                                            ? "non-ROM asset"
                                            : target.romModel());
                else return target;
            }
        }
        Diagnostics.error(
                diagnostics, "E_ROM_ASSET_REF", location + " (" + uuid + "): " + reason, span);
        return null;
    }

    private static boolean validUuid(String text) {
        try {
            return UUID.fromString(text).toString().equalsIgnoreCase(text);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
