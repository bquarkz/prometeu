package p.studio.app.packer;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.packer.PackerWorkspaceService;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.core.assets.PackExecution;

/** Use the same installation selected for the installed-runtime test run. */
public final class InstalledNativePacker {
    private InstalledNativePacker() { }

    public static PackExecution create(PackerWorkspaceService workspace, ObjectMapper mapper) {
        RuntimeSettingsStore settings = new RuntimeSettingsStore() {
            @Override public String load() { return System.getProperty("studio.test.runtimeInstall", ""); }
            @Override public void save(String value) { throw new UnsupportedOperationException(); }
        };
        return new NativePackExecution(settings, mapper, workspace);
    }

    public static p.studio.core.shipper.ManifestExecution manifest() {
        return new p.studio.app.shipper.NativeManifestExecution(new RuntimeSettingsStore() {
            @Override public String load() { return System.getProperty("studio.test.runtimeInstall", ""); }
            @Override public void save(String value) { throw new UnsupportedOperationException(); }
        });
    }

    public static p.packer.messages.PackWorkspaceResult pack(PackerWorkspaceService workspace,
            p.packer.messages.PackWorkspaceRequest request) {
        return create(workspace, new ObjectMapper()).pack(request, null);
    }
}
