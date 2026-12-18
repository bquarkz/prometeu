package p.studio.core.assets.schema;

import p.studio.api.assets.palette.AssetPaletteSession;
import p.studio.api.assets.schema.AssetColorSchemaFactory;
import p.studio.api.assets.schema.AssetColorSchemaRules;
import p.studio.api.assets.schema.AssetColorSchemaSession;
import p.studio.core.assets.palette.DefaultAssetPaletteSession;

public final class DefaultAssetColorSchemaFactory implements AssetColorSchemaFactory {
    private final AssetColorSchemaRules rules = new DefaultAssetColorSchemaRules();

    @Override
    public AssetColorSchemaSession createSession() {
        return new DefaultAssetColorSchemaSession(rules);
    }

    @Override
    public AssetColorSchemaRules rules() {
        return rules;
    }

    @Override
    public AssetPaletteSession createPaletteSession() {
        return new DefaultAssetPaletteSession(rules);
    }
}
