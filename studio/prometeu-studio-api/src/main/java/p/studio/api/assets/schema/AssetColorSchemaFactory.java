package p.studio.api.assets.schema;

import p.studio.api.assets.palette.AssetPaletteSession;

public interface AssetColorSchemaFactory {
    AssetColorSchemaSession createSession();

    AssetColorSchemaRules rules();

    AssetPaletteSession createPaletteSession();
}
