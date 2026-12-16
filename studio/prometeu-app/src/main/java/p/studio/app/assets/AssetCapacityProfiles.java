package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.api.assets.AssetBudgets.*;
import p.studio.api.project.ProjectLocalStudioSetup;
import java.nio.file.*;
import java.util.*;
import java.io.InputStream;
import java.util.function.Function;

/** Installed resource profiles only. Ordinary builds never inspect a sibling runtime checkout. */
public final class AssetCapacityProfiles {
    public record NativeSceneAbi(String version, String evidencePath, String evidenceSha256) {}
    public record Bundle(Profile profile,Map<String,String> executables,NativeSceneAbi nativeSceneAbi,boolean retainedAttestation){
        public Bundle(Profile profile, Map<String,String> executables) { this(profile, executables, null, false); }
        public Bundle(Profile profile, Map<String,String> executables, NativeSceneAbi nativeSceneAbi) { this(profile, executables, nativeSceneAbi, false); }
    }
    public record Catalog(int schemaVersion,List<Bundle> profiles){}
    private final ObjectMapper json;
    private static final Set<String> EXECUTABLES = Set.of("prometeu", "prometeu-headless", "prometeu-runtime");
    private final Function<String, InputStream> resources;
    public AssetCapacityProfiles(ObjectMapper json){this(json, name -> AssetCapacityProfiles.class.getClassLoader().getResourceAsStream(name));}
    AssetCapacityProfiles(ObjectMapper json, Function<String, InputStream> resources){this.json=json;this.resources=resources;}
    /** Capacity qualification alone does not certify the ScenePlay ABI. */
    public boolean supportsNativeScene(ProjectLocalStudioSetup setup) {
        return nativeSceneTarget(setup).isPresent();
    }
    public Optional<p.studio.core.shipper.CompilerBuildGateway.NativeSceneTarget> nativeSceneTarget(ProjectLocalStudioSetup setup) {
        Bundle[] matched = new Bundle[1];
        var selected = select(setup, bundle -> matched[0] = bundle);
        if (selected.state() != QualificationState.known || matched[0] == null) return Optional.empty();
        var abi = matched[0].nativeSceneAbi();
        if (abi == null || !"scene-arena-v1-generated-link".equals(abi.version())
                || abi.evidencePath() == null || abi.evidencePath().isBlank() || abi.evidenceSha256() == null
                || !abi.evidenceSha256().matches("[0-9a-f]{64}")) return Optional.empty();
        if (matched[0].retainedAttestation())
            return Optional.of(new p.studio.core.shipper.CompilerBuildGateway.NativeSceneTarget(selected.profile(), matched[0].executables()));
        try (var evidence = resources.apply(abi.evidencePath())) {
            if (evidence != null && AssetWorkspaceFiles.hash(evidence.readAllBytes()).equals(abi.evidenceSha256()))
                return Optional.of(new p.studio.core.shipper.CompilerBuildGateway.NativeSceneTarget(selected.profile(), matched[0].executables()));
        } catch (Exception invalid) {
            return Optional.empty();
        }
        return Optional.empty();
    }
    public ProfileSelection select(ProjectLocalStudioSetup setup) {
        return select(setup, ignored -> {});
    }
    private ProfileSelection select(ProjectLocalStudioSetup setup, java.util.function.Consumer<Bundle> matched) {
        if(setup==null||setup.prometeuRuntimePath()==null)return ProfileSelection.unknown(null,"No runtime installation selected");
        String selected=null;
        try {
            Path root=Path.of(setup.prometeuRuntimePath()).toRealPath();String dispatcher=executable("prometeu");
            selected=AssetWorkspaceFiles.hash(Files.readAllBytes(root.resolve(dispatcher)));
            var actual = new HashMap<String, String>();
            actual.put("prometeu", selected);
            String mismatch = null;
            try(var stream=resources.apply("asset-capacity/catalog.json")) {
                if(stream==null)return ProfileSelection.unknown(selected,"No distributed capacity profiles");
                var catalog=json.readValue(stream,Catalog.class);if(catalog.schemaVersion()!=1 && catalog.schemaVersion()!=2)throw new IllegalArgumentException("Unsupported profile catalog");
                for(var bundle:catalog.profiles())if(bundle.profile().executableSha256().equals(selected)) {
                    if(!bundle.executables().keySet().equals(EXECUTABLES))throw new IllegalArgumentException("Incomplete or unsupported executable identity");
                    String changed = null;
                    for(var entry:bundle.executables().entrySet()) {
                        String hash = actual.get(entry.getKey());
                        if(hash == null) {
                            hash = AssetWorkspaceFiles.hash(Files.readAllBytes(root.resolve(executable(entry.getKey()))));
                            actual.put(entry.getKey(), hash);
                        }
                        if(!hash.equals(entry.getValue())) { changed = entry.getKey(); break; }
                    }
                    // Several qualified releases may legitimately share an unchanged dispatcher.
                    // Never combine backend identities from separate catalog entries.
                    if(changed != null) { mismatch = "Runtime component changed: " + changed + "; no complete qualified bundle matched"; continue; }
                    if (bundle.retainedAttestation() && catalog.schemaVersion()!=2) throw new IllegalArgumentException("Invalid retained attestation");
                    if (!bundle.retainedAttestation()) for(var evidence:bundle.profile().evidence())try(var record=resources.apply(evidence.evidencePath())) {
                        if(record==null||!AssetWorkspaceFiles.hash(record.readAllBytes()).equals(evidence.evidenceSha256()))throw new IllegalArgumentException("Capacity evidence integrity mismatch");
                    }
                    matched.accept(bundle);
                    return new ProfileSelection(QualificationState.known,selected,bundle.profile(),"Exact qualified dispatcher and runtime components match");
                }
            }
            if(mismatch != null)return ProfileSelection.unknown(selected,mismatch);
            return ProfileSelection.unknown(selected,"Selected executable has no qualified capacity profile");
        }catch(Exception invalid){return ProfileSelection.unknown(selected,"Capacity profile unavailable or invalid: "+Objects.requireNonNullElse(invalid.getMessage(),invalid.getClass().getSimpleName()));}
    }
    private static String executable(String name) {
        return name + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : "");
    }
}
