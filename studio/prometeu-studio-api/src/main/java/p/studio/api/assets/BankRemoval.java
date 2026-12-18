package p.studio.api.assets;

import java.util.List;

public interface BankRemoval {
    default List<String> dependencies(AssetReference bank) {
        throw new UnsupportedOperationException("Dependency inspection is unavailable");
    }

    default void deleteBank(AssetReference bank) {
        throw new UnsupportedOperationException("Bank deletion is unavailable");
    }
}
