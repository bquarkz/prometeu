use crate as prometeu_irbackend;
use crate::{AdmissionError, AttributionKind};
use serde_json::{json, Value};
use std::{
    fs::{self, OpenOptions},
    io::{Read, Write},
    path::Path,
    process,
};

const LIMIT: u64 = 64 * 1024 * 1024;

pub struct Failure {
    pub exit: i32,
    pub body: Value,
}
fn failure(exit: i32, code: &str, message: &str, path: &str) -> Failure {
    Failure {
        exit,
        body: json!({"version":1,"code":code,"message":message,"path":path,"diagnostic":null}),
    }
}
fn facts(object: &prometeu_irbackend::wire::irbackend::ValueObject) -> Value {
    json!(object
        .entries
        .iter()
        .map(|e| json!({"key":e.key,"value":e.value.as_ref().map(fact)}))
        .collect::<Vec<_>>())
}
fn fact(value: &prometeu_irbackend::wire::irbackend::Value) -> Value {
    use prometeu_irbackend::wire::irbackend::value::Kind;
    let (kind, value) = match &value.kind {
        None => ("unset", Value::Null),
        Some(Kind::NullValue(v)) => ("null", json!(v)),
        Some(Kind::Boolean(v)) => ("boolean", json!(v)),
        Some(Kind::StringValue(v)) => ("string", json!(v)),
        Some(Kind::ByteValue(v)) => ("byte", json!(v)),
        Some(Kind::ShortValue(v)) => ("short", json!(v)),
        Some(Kind::IntValue(v)) => ("int", json!(v)),
        Some(Kind::LongValue(v)) => ("long", json!(v.to_string())),
        Some(Kind::FloatBits(v)) => ("float_bits", json!(v)),
        Some(Kind::DoubleBits(v)) => ("double_bits", json!(v.to_string())),
        Some(Kind::BigInteger(v)) => ("big_integer", json!(v)),
        Some(Kind::BigDecimal(v)) => {
            ("big_decimal", json!({"unscaled":v.unscaled,"scale":v.scale}))
        }
        Some(Kind::List(v)) => ("list", json!(v.values.iter().map(fact).collect::<Vec<_>>())),
        Some(Kind::Object(v)) => ("object", facts(v)),
    };
    json!({"kind":kind,"value":value})
}
fn compile_error(e: AdmissionError) -> Failure {
    let diagnostic = e.diagnostic.map(|d| json!({
        "attribution": match d.attribution { AttributionKind::Source => "source", AttributionKind::SourceContext => "source-context", AttributionKind::Generated => "generated", AttributionKind::Unknown => "unknown" },
        "span": d.span.map(|s| json!({"file_id":s.file_id,"start":s.start,"end":s.end})),
        "function_name": d.function_name, "pc": d.pc, "semantic_facts": facts(&d.semantic_facts), "parameters": d.parameters, "function_index": d.function_index, "module_name": d.module_name, "check_id": d.check_id, "related_function_span": d.related_function_span.map(|s| json!({"file_id":s.file_id,"start":s.start,"end":s.end}))
    }));
    Failure {
        exit: 4,
        body: json!({"version":1,"code":e.code,"message":e.message,"path":e.path,"diagnostic":diagnostic,"resource":e.resource}),
    }
}
pub fn compile_file(input: &Path, output: &Path, profile: &str) -> Result<(), Failure> {
    if input == output
        || (fs::canonicalize(input)
            .ok()
            .zip(fs::canonicalize(output).ok())
            .is_some_and(|(a, b)| a == b))
    {
        return Err(failure(2, "arguments", "input and output must differ", ""));
    }
    let file =
        fs::File::open(input).map_err(|e| failure(3, "input_io", &e.to_string(), "input"))?;
    let mut bytes = Vec::new();
    file.take(LIMIT + 1)
        .read_to_end(&mut bytes)
        .map_err(|e| failure(3, "input_io", &e.to_string(), "input"))?;
    if bytes.len() as u64 > LIMIT {
        return Err(failure(4, "size_limit", "wire exceeds 64 MiB", "envelope"));
    }
    let result = prometeu_irbackend::compile(&bytes, profile).map_err(compile_error)?;
    write_atomic(output, &result).map_err(|e| failure(3, "output_io", &e.to_string(), "output"))?;
    Ok(())
}
fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let parent = path.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    for attempt in 0..1000 {
        let tmp = parent.join(format!(".prometeu-compiler-{}-{attempt}.tmp", process::id()));
        let mut file = match OpenOptions::new().write(true).create_new(true).open(&tmp) {
            Ok(f) => f,
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        };
        let result = file.write_all(bytes).and_then(|()| {
            drop(file);
            fs::rename(&tmp, path)
        });
        if result.is_err() {
            let _ = fs::remove_file(&tmp);
        }
        return result;
    }
    Err(std::io::Error::new(std::io::ErrorKind::AlreadyExists, "cannot create temporary output"))
}
