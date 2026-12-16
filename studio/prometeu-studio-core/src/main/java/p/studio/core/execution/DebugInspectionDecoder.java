package p.studio.core.execution;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import p.studio.api.execution.DebugInspection;

/** Validates the bounded wire observations before presenting them to Studio. */
final class DebugInspectionDecoder {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static JsonNode object(byte[] data) {
        try {
            var value=JSON.readTree(data);
            if(value==null||!value.isObject())throw new IllegalStateException("Invalid inspection response");
            return value;
        } catch(IOException e){throw new IllegalStateException("Invalid inspection response",e);}
    }
    private static long integer(JsonNode node,String key,long maximum) {
        var value=node.path(key);
        if(!value.isIntegralNumber()||!value.canConvertToLong()||value.longValue()<0||value.longValue()>maximum)
            throw new IllegalStateException("Invalid inspection field: "+key);
        return value.longValue();
    }
    static DebugInspection.Frames frames(byte[] data,int start,int requested) {
        var object=object(data);long actualStart=integer(object,"start",Integer.MAX_VALUE);
        int limit=(int)integer(object,"limit",128);long total=integer(object,"total",Integer.MAX_VALUE);
        var array=object.path("frames");
        if(actualStart!=start||limit<1||start>total||!array.isArray()||array.size()>Math.min(limit,requested)
                ||array.size()>total-start)throw new IllegalStateException("Invalid frame page");
        var result=new ArrayList<DebugInspection.Frame>();
        for(var item:array){
            long index=integer(item,"index",Integer.MAX_VALUE),function=integer(item,"function",0xffff_ffffL);
            long pc=integer(item,"pc",0xffff_ffffL);int slots=(int)integer(item,"slots",131070);
            if(index!=start+result.size())throw new IllegalStateException("Invalid frame order");
            var rawName=item.path("name");
            if(!rawName.isNull()&&!rawName.isTextual())throw new IllegalStateException("Invalid function name");
            var nameTruncated=item.path("nameTruncated");
            if(!nameTruncated.isBoolean())throw new IllegalStateException("Invalid function name status");
            if((rawName.isNull()&&nameTruncated.booleanValue()) || (rawName.isTextual()
                    && rawName.textValue().codePointCount(0,rawName.textValue().length())>128))
                throw new IllegalStateException("Invalid function name length");
            var rawSpan=item.path("span");DebugInspection.Span span=null;
            if(!rawSpan.isNull()) {
                if(!rawSpan.isObject())throw new IllegalStateException("Invalid source span");
                span=new DebugInspection.Span(integer(rawSpan,"file",0xffff_ffffL),integer(rawSpan,"start",0xffff_ffffL),integer(rawSpan,"end",0xffff_ffffL));
            }
            result.add(new DebugInspection.Frame(index,function,rawName.isNull()?null:rawName.textValue(),nameTruncated.booleanValue(),pc,slots,span));
        }
        return new DebugInspection.Frames(start,requested,limit,total,result);
    }
    static DebugInspection.Memory memory(byte[] data,boolean globals,long frame,int start,int requested) {
        var object=object(data);long actualStart=integer(object,"start",Integer.MAX_VALUE);
        int limit=(int)integer(object,"limit",128),asked=(int)integer(object,"requested",128);
        var array=object.path("values");
        if(actualStart!=start||asked!=requested||limit<1||!array.isArray()||array.size()>Math.min(limit,requested)
                ||(!globals&&integer(object,"frame",0xffff_ffffL)!=frame))throw new IllegalStateException("Invalid memory page");
        var result=new ArrayList<DebugInspection.Value>();
        for(var item:array){
            var type=item.path("type");var value=item.path("value");var truncated=item.path("truncated");
            if(!type.isTextual()||type.textValue().length()>64||!value.isTextual()||value.textValue().length()>2048||!truncated.isBoolean())
                throw new IllegalStateException("Invalid memory value");
            result.add(new DebugInspection.Value(type.textValue(),value.textValue(),truncated.booleanValue()));
        }
        return new DebugInspection.Memory(globals?"globals":"locals",frame,start,requested,limit,result);
    }
    static void written(byte[] data, boolean local, long frame, int slot) {
        var object = object(data);
        if (!object.path("written").isBoolean() || !object.path("written").booleanValue()
                || !object.path("local").isBoolean() || object.path("local").booleanValue() != local
                || integer(object,"frame",0xffff_ffffL) != frame || integer(object,"slot",0xffff_ffffL) != slot)
            throw new IllegalStateException("Invalid debug write confirmation");
    }
}
