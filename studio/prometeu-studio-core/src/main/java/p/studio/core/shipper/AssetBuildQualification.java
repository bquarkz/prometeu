package p.studio.core.shipper;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.packer.messages.PackCapacityContract;
import p.studio.api.assets.AssetBudgets;
import java.nio.file.*;
import java.util.*;

/** Capacity provenance records the actual packed bytes; managed launch verifies it again. */
final class AssetBuildQualification {
    static PackCapacityContract contract(AssetBudgets.Snapshot snapshot) {
        if(snapshot==null||snapshot.qualification().profile()==null)return null;
        var profile=snapshot.qualification().profile();var limits=new TreeMap<String,Integer>();
        profile.limits().forEach((type,count)->limits.put(type.runtimeTag(),count));
        return new PackCapacityContract(profile.profileId(),profile.executableSha256(),limits);
    }
    static Path write(ObjectMapper json,Path output,AssetBudgets.Snapshot snapshot)throws java.io.IOException {
        return write(json, output, snapshot, Optional.empty());
    }
    static Path write(ObjectMapper json,Path output,AssetBudgets.Snapshot snapshot,
            Optional<CompilerBuildGateway.NativeSceneTarget> nativeScene)throws java.io.IOException {
        var files=new TreeMap<String,String>();
        for(String name:List.of("manifest.json","program.pbx","assets.pa","asset_table.json","preload.json","asset_table_metadata.json")) {
            Path file=output.resolve(name);if(Files.isRegularFile(file))files.put(name,digest(Files.readAllBytes(file)));
        }
        var record=new LinkedHashMap<String,Object>();record.put("contractVersion",1);record.put("snapshot",snapshot);
        nativeScene.ifPresent(target -> record.put("nativeSceneTarget", target));
        record.put("qualification",snapshot==null?"unknown":snapshot.qualification().state().name());record.put("files",files);
        Path file=output.resolve("asset-capacity.json");json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(),record);return file;
    }
    static String digest(byte[] bytes){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
}
