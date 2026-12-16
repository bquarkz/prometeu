package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.AssetBudgets.*;
import p.studio.api.project.ProjectLocalStudioSetup;

import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AssetCapacityProfilesTest {
    @TempDir Path installation;
    private final ObjectMapper json = new ObjectMapper();
    private final byte[] evidence = "native qualification evidence".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Test void findsCompleteBundleAfterAnOlderProfileWithTheSameDispatcher() throws Exception {
        var old = bundle("old", "old-headless", "old-runtime");
        var current = bundle("current", "new-headless", "new-runtime");
        install("new-headless", "new-runtime");
        for (var order : List.of(List.of(old, current), List.of(current, old))) {
            var selection = select(order, evidence);
            assertEquals(QualificationState.known, selection.state(), selection.reason());
            assertEquals("current", selection.profile().profileId());
        }
    }

    @Test void rejectsComponentsStitchedFromDifferentQualifiedBundles() throws Exception {
        install("old-headless", "new-runtime");
        var selection = select(List.of(bundle("old", "old-headless", "old-runtime"),
                bundle("new", "new-headless", "new-runtime")), evidence);
        assertEquals(QualificationState.unknown, selection.state());
        assertNull(selection.profile());
        assertTrue(selection.reason().contains("component changed"), selection.reason());
    }

    @Test void rejectsChangedComponentAndCorruptOrMissingEvidence() throws Exception {
        var current = bundle("current", "new-headless", "new-runtime");
        install("modified-headless", "new-runtime");
        assertEquals(QualificationState.unknown, select(List.of(current), evidence).state());
        install("new-headless", "new-runtime");
        for (byte[] resource : Arrays.asList("corrupt".getBytes(), null)) {
            var selection = select(List.of(current), resource);
            assertEquals(QualificationState.unknown, selection.state());
            assertTrue(selection.reason().contains("evidence integrity"), selection.reason());
        }
    }

    @Test void rejectsUnqualifiedDispatcherAndIncompleteIdentity() throws Exception {
        var current = bundle("current", "new-headless", "new-runtime");
        install("new-headless", "new-runtime");
        Files.writeString(installation.resolve(executable("prometeu")), "unqualified-cli");
        assertEquals(QualificationState.unknown, select(List.of(current), evidence).state());
        install("new-headless", "new-runtime");
        var incomplete = new AssetCapacityProfiles.Bundle(current.profile(), Map.of("prometeu", hash("cli")));
        assertEquals(QualificationState.unknown, select(List.of(incomplete), evidence).state());
    }

    @Test void missingInstallationOrCatalogRemainsUnknown() throws Exception {
        var service = new AssetCapacityProfiles(json, name -> null);
        assertEquals(QualificationState.unknown, service.select(null).state());
        assertEquals(QualificationState.unknown, service.select(ProjectLocalStudioSetup.defaults()).state());
        install("headless", "runtime");
        assertEquals(QualificationState.unknown, service.select(setup()).state());
    }

    @Test void nativeSceneRequiresExplicitEvidenceAndExactQualifiedBundle() throws Exception {
        install("headless", "runtime");
        var plain = bundle("current", "headless", "runtime");
        var abi = new AssetCapacityProfiles.NativeSceneAbi("scene-arena-v1-generated-link", "scene-evidence.json", AssetWorkspaceFiles.hash(evidence));
        var marked = new AssetCapacityProfiles.Bundle(plain.profile(), plain.executables(), abi);
        assertFalse(service(List.of(plain), evidence).supportsNativeScene(setup()));
        assertTrue(service(List.of(marked), evidence).supportsNativeScene(setup()));
        var badVersion = new AssetCapacityProfiles.Bundle(plain.profile(), plain.executables(),
                new AssetCapacityProfiles.NativeSceneAbi("other", "scene-evidence.json", AssetWorkspaceFiles.hash(evidence)));
        assertFalse(service(List.of(badVersion), evidence).supportsNativeScene(setup()));
        assertFalse(service(List.of(marked), "corrupt".getBytes()).supportsNativeScene(setup()));
        Files.writeString(installation.resolve(executable("prometeu-runtime")), "changed");
        assertFalse(service(List.of(marked), evidence).supportsNativeScene(setup()));
    }

    @Test void switchingToAnotherQualifiedBundleDoesNotInheritSceneAbi() throws Exception {
        var a = bundle("a", "headless-a", "runtime-a");
        var b = bundle("b", "headless-b", "runtime-b");
        var marked = new AssetCapacityProfiles.Bundle(a.profile(), a.executables(),
                new AssetCapacityProfiles.NativeSceneAbi("scene-arena-v1-generated-link", "scene-evidence.json", AssetWorkspaceFiles.hash(evidence)));
        var profiles = service(List.of(marked, b), evidence);
        install("headless-a", "runtime-a");
        assertEquals("a", profiles.nativeSceneTarget(setup()).orElseThrow().profile().profileId());
        install("headless-b", "runtime-b");
        assertEquals("b", profiles.select(setup()).profile().profileId());
        assertTrue(profiles.nativeSceneTarget(setup()).isEmpty());
    }

    @Test void retainedAttestationStillRequiresTheExactCompleteBundle() throws Exception {
        install("headless", "runtime");
        var original = bundle("retained", "headless", "runtime");
        var abi = new AssetCapacityProfiles.NativeSceneAbi("scene-arena-v1-generated-link", "scene.json", AssetWorkspaceFiles.hash(evidence));
        var retained = new AssetCapacityProfiles.Bundle(original.profile(), original.executables(), abi, true);
        var catalog = json.writeValueAsBytes(new AssetCapacityProfiles.Catalog(2, List.of(retained)));
        var profiles = new AssetCapacityProfiles(json, name -> name.equals("asset-capacity/catalog.json") ? new ByteArrayInputStream(catalog) : null);
        assertEquals(QualificationState.known, profiles.select(setup()).state());
        assertTrue(profiles.supportsNativeScene(setup()));
        Files.writeString(installation.resolve(executable("prometeu-runtime")), "changed");
        assertEquals(QualificationState.unknown, profiles.select(setup()).state());
        assertFalse(profiles.supportsNativeScene(setup()));
        var legacy = json.writeValueAsBytes(new AssetCapacityProfiles.Catalog(1, List.of(retained)));
        var invalid = new AssetCapacityProfiles(json, name -> name.equals("asset-capacity/catalog.json") ? new ByteArrayInputStream(legacy) : null);
        install("headless", "runtime");
        assertEquals(QualificationState.unknown, invalid.select(setup()).state());
    }

    private AssetCapacityProfiles.Bundle bundle(String id, String headless, String runtime) {
        var profile = new Profile(1, id, "test", hash("cli"), Map.of(BankType.glyph, 16),
                List.of(new BoundaryEvidence(BankType.glyph, 16, 17, "evidence.json", AssetWorkspaceFiles.hash(evidence))));
        return new AssetCapacityProfiles.Bundle(profile, Map.of("prometeu", hash("cli"),
                "prometeu-headless", hash(headless), "prometeu-runtime", hash(runtime)));
    }

    private ProfileSelection select(List<AssetCapacityProfiles.Bundle> bundles, byte[] record) throws Exception {
        return service(bundles, record).select(setup());
    }
    private AssetCapacityProfiles service(List<AssetCapacityProfiles.Bundle> bundles, byte[] record) throws Exception {
        byte[] catalog = json.writeValueAsBytes(new AssetCapacityProfiles.Catalog(1, bundles));
        return new AssetCapacityProfiles(json, name -> {
            byte[] bytes = name.equals("asset-capacity/catalog.json") ? catalog : record;
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        });
    }

    private ProjectLocalStudioSetup setup() { return new ProjectLocalStudioSetup(installation.toString(), null); }
    private void install(String headless, String runtime) throws Exception {
        Files.writeString(installation.resolve(executable("prometeu")), "cli");
        Files.writeString(installation.resolve(executable("prometeu-headless")), headless);
        Files.writeString(installation.resolve(executable("prometeu-runtime")), runtime);
    }
    private static String executable(String name) { return name + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : ""); }
    private static String hash(String text) { return AssetWorkspaceFiles.hash(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
}
