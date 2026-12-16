//! Diagnostic-only projection for Java/Rust unoptimized lowering qualification.
use prometeu_irbackend::{
    admit,
    lowering::{lower, Constant, ImageSignature, ImageTypeBody},
    wire::irbackend::{self as w, value},
};
use serde_json::{json, Map, Value};
use std::{env, fs, io};

fn span(s: Option<&w::Span>) -> Value {
    match s {
        Some(s) if s.file_id.unwrap_or(-1) >= 0 => {
            json!({"file":s.file_id,"start":s.start,"end":s.end})
        }
        _ => Value::Null,
    }
}

fn attribution(s: Option<&w::Span>, generated: bool, function: bool) -> Value {
    let location = span(s);
    if location.is_null() {
        if generated {
            json!({"origin":"generated","location":"none","role":"context","absenceReason":"generated-without-anchor","span":null})
        } else {
            json!({"origin":"unknown","location":"none","role":"detection","absenceReason":"no-source-span","span":null})
        }
    } else if generated {
        json!({"origin":"generated","location":"instruction","role":"context","absenceReason":null,"span":location})
    } else if function {
        json!({"origin":"source","location":"function","role":"context","absenceReason":null,"span":location})
    } else {
        json!({"origin":"source","location":"instruction","role":"detection","absenceReason":null,"span":location})
    }
}

fn fact(v: &w::Value) -> Result<Value, String> {
    Ok(match v.kind.as_ref().ok_or("missing fact")? {
        value::Kind::NullValue(_) => json!({"kind":"null"}),
        value::Kind::Boolean(x) => json!({"kind":"bool","value":x}),
        value::Kind::StringValue(x) => json!({"kind":"string","value":x}),
        value::Kind::ByteValue(x) => json!({"kind":"byte","value":x}),
        value::Kind::ShortValue(x) => json!({"kind":"short","value":x}),
        value::Kind::IntValue(x) => json!({"kind":"int","value":x}),
        value::Kind::LongValue(x) => json!({"kind":"long","value":x.to_string()}),
        value::Kind::FloatBits(x) => json!({"kind":"float","bits":format!("{x:08x}")}),
        value::Kind::DoubleBits(x) => json!({"kind":"double","bits":format!("{x:016x}")}),
        value::Kind::List(x) => {
            json!({"kind":"list","value":x.values.iter().map(fact).collect::<Result<Vec<_>, _>>()?})
        }
        value::Kind::Object(x) => facts(x)?,
        value::Kind::BigInteger(x) => {
            json!({"kind":"bigint","bytes":x.iter().map(|b|format!("{b:02x}")).collect::<String>()})
        }
        value::Kind::BigDecimal(x) => {
            json!({"kind":"decimal","bytes":x.unscaled.iter().map(|b|format!("{b:02x}")).collect::<String>(),"scale":x.scale})
        }
        _ => return Err("unknown diagnostic fact kind".into()),
    })
}

fn facts(object: &w::ValueObject) -> Result<Value, String> {
    let mut map = Map::new();
    for entry in &object.entries {
        map.insert(
            entry.key.clone().ok_or("missing fact key")?,
            fact(entry.value.as_ref().ok_or("missing fact value")?)?,
        );
    }
    Ok(json!({"kind":"object","value":map}))
}

fn signature(s: &w::Signature) -> Value {
    json!({"parameters":s.parameters.iter().map(|p|json!({"type":p.type_,"name":p.name})).collect::<Vec<_>>(),"results":s.results})
}

fn metadata(m: &w::FunctionMetadata) -> Result<Value, String> {
    Ok(
        json!({"signature":signature(m.signature.as_ref().ok_or("missing signature")?),"captures":m.captures,"role":m.role,"name":m.name}),
    )
}

fn image_signature(s: &ImageSignature) -> Value {
    json!({"parameters":s.parameters.iter().map(|p|json!({"type":p.type_id,"name":p.name})).collect::<Vec<_>>(),"results":s.results})
}

pub fn project(p: &prometeu_irbackend::lowering::LoweredProgram) -> Result<Value, String> {
    let constants: Vec<_> = p
        .constants
        .iter()
        .map(|c| match c {
            Constant::Null => json!({"kind":"null","value":null}),
            Constant::String(x) => json!({"kind":"string","value":x}),
            Constant::Int64(x) => json!({"kind":"i64","value":x.to_string()}),
            Constant::Float64(x) => json!({"kind":"f64","bits":format!("{x:016x}")}),
        })
        .collect();
    let mut functions = Vec::new();
    for f in &p.functions {
        let module = p
            .source
            .modules
            .get(f.module_id as usize)
            .map(|m| format!("{}:{}", m.project, m.path_segments.join("/")))
            .filter(|s| !s.trim().is_empty());
        let generated = f.generated_anchor.is_some();
        let function_attribution = attribution(
            if generated { f.generated_anchor.as_ref() } else { f.span.as_ref() },
            generated,
            true,
        );
        let mut instructions = Vec::new();
        for op in &f.operations {
            let host = op.host.as_ref().map(|h| json!({"module":h.module,"name":h.name,"version":h.version,"argSlots":h.arg_slots,"retSlots":h.ret_slots}));
            let call_widths = matches!(op.name, "HOSTCALL" | "INTRINSIC");
            instructions.push(json!({"op":op.name,"pc":op.pc,
                "immediate":op.immediate.map(|x| x as i32),"second":op.second_immediate.map(|x| x as i32),
                "host":host,"expectedArgSlots":if call_widths { Some(op.pops) } else { None },
                "expectedRetSlots":if call_widths { Some(op.pushes) } else { None },
                "span":span(op.span.as_ref()),"attribution":attribution(if generated { op.generated_anchor.as_ref() } else { op.span.as_ref() },generated,false)}));
        }
        functions.push(json!({"name":f.name,"paramSlots":f.param_slots,"localSlots":f.local_slots,"returnSlots":f.return_slots,"maxStackSlots":f.max_stack_slots,
            "module":module,"attribution":function_attribution,"metadata":metadata(&f.metadata)?,"semanticFacts":facts(&f.semantic_facts)?,"instructions":instructions}));
    }
    let types: Vec<_> = p.registry.types.iter().map(|t| {
        let body = match &t.body {
            ImageTypeBody::Builtin(id) => json!({"kind":"builtin","id":id}),
            ImageTypeBody::Struct(fields) => json!({"kind":"struct","fields":fields.iter().map(|f|json!({"type":f.type_id,"name":f.name})).collect::<Vec<_>>()}),
            ImageTypeBody::Array(element) => json!({"kind":"array","element":element}),
            ImageTypeBody::Trait(methods) => json!({"kind":"trait","methods":methods.iter().map(|m|json!({"name":m.name,"signature":image_signature(&m.signature)})).collect::<Vec<_>>()}),
            ImageTypeBody::Function(s) => json!({"kind":"function","signature":image_signature(s)}),
        };
        json!({"name":t.name,"body":body})
    }).collect();
    let implementations: Vec<_> = p.registry.implementations.iter().map(|i|json!({"key":i.declaration_key,"owner":i.owner,"trait":i.trait_id,"methods":i.methods})).collect();
    Ok(
        json!({"profile":p.profile,"constants":constants,"functions":functions,"registry":{"types":types,"implementations":implementations}}),
    )
}

#[allow(dead_code)]
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args_os().skip(1);
    let path = args.next().ok_or("expected an IRBackend protobuf file")?;
    if args.next().is_some() {
        return Err("expected one file".into());
    }
    let bytes = fs::read(path)?;
    let graph = admit(&bytes, "core-v1")?;
    let program = lower(&graph)?;
    let projection = project(&program).map_err(io::Error::other)?;
    println!("{}", serde_json::to_string(&projection)?);
    Ok(())
}
