package p.packer.services;

import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.messages.PackCapacityContract;
import p.packer.messages.diagnostics.*;
import java.util.*;

final class PackerCapacityValidation {
    static List<PackerDiagnosticDTO> validate(PackCapacityContract profile,List<Map<String,Object>> table,
            List<Map<String,Object>> preload,Map<Integer,String> paths) {
        if(profile==null)return List.of();
        var types=new HashMap<Integer,String>();table.forEach(a->types.put(((Number)a.get("asset_id")).intValue(),a.get("bank_type").toString()));
        var byType=new TreeMap<String,List<Map<String,Object>>>();preload.forEach(p->byType.computeIfAbsent(types.get(((Number)p.get("asset_id")).intValue()),ignored->new ArrayList<>()).add(p));
        var diagnostics=new ArrayList<PackerDiagnosticDTO>();
        byType.forEach((type,entries)->{
            Integer limit=profile.limits().get(type);int required=entries.stream().mapToInt(p->((Number)p.get("slot")).intValue()+1).max().orElse(0);
            if(limit==null||required>limit) {
                var context=new LinkedHashMap<String,Object>();context.put("profileId",profile.profileId());context.put("executableSha256",profile.executableSha256());context.put("bankType",type);
                context.put("used",entries.size());context.put("required",required);if(limit!=null)context.put("limit",limit);
                context.put("slots",entries.stream().map(p->p.get("slot")).toList());
                var ids=entries.stream().map(p->((Number)p.get("asset_id")).intValue()).toList();context.put("assetIds",ids);context.put("paths",ids.stream().map(paths::get).filter(Objects::nonNull).toList());
                diagnostics.add(new PackerDiagnosticDTO(PackerDiagnosticSeverity.ERROR,PackerDiagnosticCategory.STRUCTURAL,
                    limit==null?"No qualified capacity for preload bank type "+type:"Preload requires "+required+" "+type+" slots; qualified limit is "+limit,
                    null,true,limit==null?"PRELOAD_CAPACITY_UNKNOWN":"PRELOAD_CAPACITY_EXCEEDED",context));
            }
        });return diagnostics;
    }
}
