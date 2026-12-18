package p.studio.api.assets.bank;

import java.util.List;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public interface AssetBankCompositionSession {
    void replaceDetails(AssetWorkspaceAssetDetails details);

    boolean ready();

    void beginEdit();

    void apply();

    void reset();

    void cancel();

    void moveToSelected(List<AssetWorkspaceBankCompositionFile> files);

    void moveToAvailable(List<AssetWorkspaceBankCompositionFile> files);

    void moveUp(int selectedIndex);

    void moveDown(int selectedIndex);

    AssetBankCompositionState state();
}
