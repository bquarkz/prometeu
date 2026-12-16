package p.studio.api.assets;

public record AssetPackDiagnostic(String severity,String message,boolean blocking,String producer,String code,
        java.nio.file.Path evidencePath,java.util.Map<String,Object> context) {
    public AssetPackDiagnostic(String severity,String message,boolean blocking){this(severity,message,blocking,"packer",null,null,java.util.Map.of());}
    public AssetPackDiagnostic {context=p.studio.api.values.ValueMaps.object(context);}
}
