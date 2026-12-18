package p.studio.app.packer;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackWorkspaceResult;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.app.shipper.NativeManifestExecution;
import p.studio.core.assets.PackExecution;
import p.studio.core.shipper.ManifestExecution;

/** Use the same installation selected for the installed-runtime test run. */
public final class InstalledNativePacker {
    private InstalledNativePacker() {}

    public static PackExecution create(PackerWorkspaceService workspace, ObjectMapper mapper) {
        RuntimeSettingsStore settings =
                new RuntimeSettingsStore() {
                    @Override
                    public String load() {
                        return System.getProperty("studio.test.runtimeInstall", "");
                    }

                    @Override
                    public void save(String value) {
                        throw new UnsupportedOperationException();
                    }
                };
        return new NativePackExecution(settings, mapper, workspace);
    }

    public static ManifestExecution manifest() {
        return new NativeManifestExecution(
                new RuntimeSettingsStore() {
                    @Override
                    public String load() {
                        return System.getProperty("studio.test.runtimeInstall", "");
                    }

                    @Override
                    public void save(String value) {
                        throw new UnsupportedOperationException();
                    }
                });
    }

    public static PackWorkspaceResult pack(
            PackerWorkspaceService workspace, PackWorkspaceRequest request) {
        return create(workspace, new ObjectMapper()).pack(request, null);
    }
}
