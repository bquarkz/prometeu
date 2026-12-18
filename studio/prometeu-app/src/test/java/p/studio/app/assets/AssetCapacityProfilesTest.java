package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.AssetBudgets.*;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.runtime.ProductVersion;

@DisabledOnOs(OS.WINDOWS)
class AssetCapacityProfilesTest {
    @TempDir Path installation;
    private final AssetCapacityProfiles profiles = new AssetCapacityProfiles(new ObjectMapper());

    @Test
    void matchingProductsDeclareLimitsWithoutQualificationEvidence() throws Exception {
        install(ProductVersion.studio());
        var selected = profiles.select(setup());
        assertEquals(QualificationState.declared, selected.state(), selected.reason());
        assertEquals(
                Map.of(BankType.glyph, 16, BankType.sound, 16, BankType.scene, 16),
                selected.profile().limits());
        assertNull(selected.selectedExecutableSha256());
        assertNull(selected.profile().executableSha256());
        assertTrue(selected.profile().evidence().isEmpty());
        assertTrue(profiles.supportsNativeScene(setup()));
    }

    @Test
    void missingInstallationOrAnyMismatchedComponentIsRejected() throws Exception {
        assertEquals(QualificationState.unknown, profiles.select(null).state());
        assertEquals(
                QualificationState.unknown,
                profiles.select(ProjectLocalStudioSetup.defaults()).state());
        install(ProductVersion.studio());
        executable("prometeu-headless", "different-version");
        assertEquals(QualificationState.unknown, profiles.select(setup()).state());
        assertFalse(profiles.supportsNativeScene(setup()));
        Files.delete(installation.resolve("prometeu-runtime"));
        assertEquals(QualificationState.unknown, profiles.select(setup()).state());
    }

    private ProjectLocalStudioSetup setup() {
        return new ProjectLocalStudioSetup(installation.toString(), null);
    }

    private void install(String version) throws Exception {
        for (String name : new String[] {"prometeu", "prometeu-runtime", "prometeu-headless"})
            executable(name, version);
    }

    private void executable(String name, String version) throws Exception {
        var path = installation.resolve(name);
        Files.writeString(path, "#!/bin/sh\nprintf '%s\\n' '" + name + " " + version + "'\n");
        assertTrue(path.toFile().setExecutable(true));
    }
}
