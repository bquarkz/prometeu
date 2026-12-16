package p.studio.core.assets.bank;

import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.bank.AssetBankCompositionSession;
import p.studio.api.assets.bank.AssetBankCompositionSessionFactory;

import java.util.Objects;

public final class DefaultAssetBankCompositionSessionFactory implements AssetBankCompositionSessionFactory {
    private final AssetCapacityPolicy capacityPolicy;

    public DefaultAssetBankCompositionSessionFactory(AssetCapacityPolicy capacityPolicy) {
        this.capacityPolicy = Objects.requireNonNull(capacityPolicy, "capacityPolicy");
    }

    @Override
    public AssetBankCompositionSession createSession() {
        return new DefaultAssetBankCompositionSession(capacityPolicy);
    }
}
