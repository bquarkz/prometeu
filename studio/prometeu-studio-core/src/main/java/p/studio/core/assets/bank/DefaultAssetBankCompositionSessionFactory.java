package p.studio.core.assets.bank;

import java.util.Objects;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.bank.AssetBankCompositionSession;
import p.studio.api.assets.bank.AssetBankCompositionSessionFactory;

public final class DefaultAssetBankCompositionSessionFactory
        implements AssetBankCompositionSessionFactory {
    private final AssetCapacityPolicy capacityPolicy;

    public DefaultAssetBankCompositionSessionFactory(AssetCapacityPolicy capacityPolicy) {
        this.capacityPolicy = Objects.requireNonNull(capacityPolicy, "capacityPolicy");
    }

    @Override
    public AssetBankCompositionSession createSession() {
        return new DefaultAssetBankCompositionSession(capacityPolicy);
    }
}
