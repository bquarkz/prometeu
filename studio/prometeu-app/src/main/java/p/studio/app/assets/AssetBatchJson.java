package p.studio.app.assets;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import p.studio.api.assets.AssetBatches;
import p.studio.api.assets.AssetReference;

/** Persistence/transport tagging belongs to the adapter, not the neutral asset API. */
public final class AssetBatchJson {
    private AssetBatchJson() {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(
                value = AssetBatches.EditGlyphProperties.class,
                name = "edit_glyph_properties"),
        @JsonSubTypes.Type(value = AssetBatches.EditGlyphGroup.class, name = "edit_glyph_group"),
        @JsonSubTypes.Type(
                value = AssetBatches.DeleteGlyphPalette.class,
                name = "delete_glyph_palette"),
        @JsonSubTypes.Type(value = AssetBatches.MoveGlyphBank.class, name = "move_glyph_bank"),
        @JsonSubTypes.Type(
                value = AssetBatches.EditGlyphPalette.class,
                name = "edit_glyph_palette"),
        @JsonSubTypes.Type(value = AssetBatches.LibraryGlyphs.class, name = "library_glyphs"),
        @JsonSubTypes.Type(
                value = AssetBatches.RefreshLibraryGlyphs.class,
                name = "refresh_library_glyphs"),
        @JsonSubTypes.Type(value = AssetBatches.OrganizeGlyphs.class, name = "organize_glyphs"),
        @JsonSubTypes.Type(value = AssetBatches.CreateBank.class, name = "create_bank"),
        @JsonSubTypes.Type(value = AssetBatches.DeleteGlyphBank.class, name = "delete_glyph_bank"),
        @JsonSubTypes.Type(value = AssetBatches.EditGlyphAtlas.class, name = "edit_glyph_atlas"),
        @JsonSubTypes.Type(value = AssetBatches.DeleteSoundBank.class, name = "delete_sound_bank"),
        @JsonSubTypes.Type(value = AssetBatches.RegisterBank.class, name = "register_bank"),
        @JsonSubTypes.Type(value = AssetBatches.ImportPng.class, name = "import_png"),
        @JsonSubTypes.Type(value = AssetBatches.ComposeBank.class, name = "compose_bank"),
        // Stored previews may still carry the previous discriminator.
        @JsonSubTypes.Type(
                value = AssetBatches.ComposeTilemap.class,
                name = "compose_tilemap",
                names = {"compose_scene"}),
        @JsonSubTypes.Type(value = AssetBatches.ComposePalettes.class, name = "compose_palettes"),
        @JsonSubTypes.Type(value = AssetBatches.UpdateContract.class, name = "update_contract"),
        @JsonSubTypes.Type(
                value = AssetBatches.BuildParticipation.class,
                name = "build_participation")
    })
    private interface Mutation {}

    private interface SceneTile {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Integer paletteId();

        @JsonInclude(JsonInclude.Include.NON_NULL)
        String paletteRef();
    }

    private interface Reference {
        @JsonIgnore
        boolean isAssetIdReference();

        @JsonIgnore
        boolean isAssetRootReference();

        @JsonIgnore
        boolean isAssetUuidReference();
    }

    public static ObjectMapper mapper(ObjectMapper source) {
        var module = new SimpleModule();
        module.addSerializer(
                AssetReference.class,
                new JsonSerializer<>() {
                    @Override
                    public void serialize(
                            AssetReference value, JsonGenerator out, SerializerProvider provider)
                            throws IOException {
                        out.writeString(value.value());
                    }
                });
        module.addDeserializer(
                AssetReference.class,
                new JsonDeserializer<>() {
                    @Override
                    public AssetReference deserialize(
                            JsonParser parser, DeserializationContext context) throws IOException {
                        JsonNode node = parser.readValueAsTree();
                        return AssetReference.of(
                                node.isTextual() ? node.textValue() : node.path("value").asText());
                    }
                });
        return source.copy()
                .addMixIn(AssetBatches.SceneTile.class, SceneTile.class)
                .addMixIn(AssetBatches.Mutation.class, Mutation.class)
                .addMixIn(AssetReference.class, Reference.class)
                .registerModule(module);
    }
}
