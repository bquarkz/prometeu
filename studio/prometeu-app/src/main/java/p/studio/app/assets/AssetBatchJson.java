package p.studio.app.assets;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.api.assets.AssetBatches;

/** Persistence/transport tagging belongs to the adapter, not the neutral asset API. */
public final class AssetBatchJson {
    private AssetBatchJson(){}
    @JsonTypeInfo(use=JsonTypeInfo.Id.NAME,property="kind")
    @JsonSubTypes({@JsonSubTypes.Type(value=AssetBatches.EditGlyphProperties.class,name="edit_glyph_properties"),@JsonSubTypes.Type(value=AssetBatches.EditGlyphGroup.class,name="edit_glyph_group"),@JsonSubTypes.Type(value=AssetBatches.DeleteGlyphPalette.class,name="delete_glyph_palette"),@JsonSubTypes.Type(value=AssetBatches.MoveGlyphBank.class,name="move_glyph_bank"),@JsonSubTypes.Type(value=AssetBatches.EditGlyphPalette.class,name="edit_glyph_palette"),@JsonSubTypes.Type(value=AssetBatches.LibraryGlyphs.class,name="library_glyphs"),
        @JsonSubTypes.Type(value=AssetBatches.RefreshLibraryGlyphs.class,name="refresh_library_glyphs"),
        @JsonSubTypes.Type(value=AssetBatches.OrganizeGlyphs.class,name="organize_glyphs"),@JsonSubTypes.Type(value=AssetBatches.CreateBank.class,name="create_bank"),@JsonSubTypes.Type(value=AssetBatches.DeleteGlyphBank.class,name="delete_glyph_bank"),@JsonSubTypes.Type(value=AssetBatches.EditGlyphAtlas.class,name="edit_glyph_atlas"),
        @JsonSubTypes.Type(value=AssetBatches.DeleteSoundBank.class,name="delete_sound_bank"),
        @JsonSubTypes.Type(value=AssetBatches.RegisterBank.class,name="register_bank"),
        @JsonSubTypes.Type(value=AssetBatches.ImportPng.class,name="import_png"),
        @JsonSubTypes.Type(value=AssetBatches.ComposeBank.class,name="compose_bank"),
        // Stored previews may still carry the previous discriminator.
        @JsonSubTypes.Type(value=AssetBatches.ComposeTilemap.class,name="compose_tilemap",names={"compose_scene"}),
        @JsonSubTypes.Type(value=AssetBatches.ComposePalettes.class,name="compose_palettes"),
        @JsonSubTypes.Type(value=AssetBatches.UpdateContract.class,name="update_contract"),
        @JsonSubTypes.Type(value=AssetBatches.BuildParticipation.class,name="build_participation")})
    private interface Mutation {}
    private interface SceneTile {
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer paletteId();
        @JsonInclude(JsonInclude.Include.NON_NULL) String paletteRef();
    }
    private interface Reference {
        @JsonIgnore boolean isAssetIdReference();
        @JsonIgnore boolean isAssetRootReference();
        @JsonIgnore boolean isAssetUuidReference();
    }
    public static ObjectMapper mapper(ObjectMapper source){
        var module=new com.fasterxml.jackson.databind.module.SimpleModule();
        module.addSerializer(p.studio.api.assets.AssetReference.class,new com.fasterxml.jackson.databind.JsonSerializer<>(){
            @Override public void serialize(p.studio.api.assets.AssetReference value,com.fasterxml.jackson.core.JsonGenerator out,com.fasterxml.jackson.databind.SerializerProvider provider)throws java.io.IOException{out.writeString(value.value());}
        });
        module.addDeserializer(p.studio.api.assets.AssetReference.class,new com.fasterxml.jackson.databind.JsonDeserializer<>(){
            @Override public p.studio.api.assets.AssetReference deserialize(com.fasterxml.jackson.core.JsonParser parser,com.fasterxml.jackson.databind.DeserializationContext context)throws java.io.IOException {
                com.fasterxml.jackson.databind.JsonNode node=parser.readValueAsTree();return p.studio.api.assets.AssetReference.of(node.isTextual()?node.textValue():node.path("value").asText());
            }
        });
        return source.copy().addMixIn(AssetBatches.SceneTile.class,SceneTile.class).addMixIn(AssetBatches.Mutation.class,Mutation.class).addMixIn(p.studio.api.assets.AssetReference.class,Reference.class).registerModule(module);
    }
}
