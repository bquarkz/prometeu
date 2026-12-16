package p.studio.api.assets;

import java.nio.file.Path;

public record AssetDiagnostic(
        String severity,
        String category,
        String message,
        Path evidencePath,
        boolean blocking, String producer, String code, java.util.Map<String,Object> context) {
    public AssetDiagnostic(String severity,String category,String message,Path evidencePath,boolean blocking){this(severity,category,message,evidencePath,blocking,"packer",null,java.util.Map.of());}
    public AssetDiagnostic {context=p.studio.api.values.ValueMaps.object(context);}
}
