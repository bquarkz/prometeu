//! Independent experimental IRBackend wire admission. No PBX emission or runtime dependency.
pub mod cli;
pub mod wire {
    include!(concat!(env!("OUT_DIR"), "/wire/mod.rs"));
}
mod lower_registry;
pub mod lowering;
mod registry;
mod validate;

use protobuf::{
    reflect::{ReflectFieldRef, ReflectValueRef},
    Message, MessageDyn,
};
use sha2::{Digest, Sha256};
use wire::irbackend::{Backend, Envelope};

const MAX_WIRE_BYTES: usize = 64 * 1024 * 1024;
const INTRINSICS: &[u8] =
    include_bytes!(concat!(env!("CARGO_MANIFEST_DIR"), "/../../../../docs/specs/INTRINSICS.csv"));
const CONSTANTS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../../../docs/specs/BUILTIN_CONSTANTS.csv"
));

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AttributionKind {
    Source,
    SourceContext,
    Generated,
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiagnosticSpan {
    pub file_id: i32,
    pub start: i64,
    pub end: i64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct DiagnosticContext {
    pub attribution: AttributionKind,
    pub span: Option<DiagnosticSpan>,
    pub function_name: String,
    pub pc: Option<u32>,
    pub semantic_facts: wire::irbackend::ValueObject,
    pub parameters: std::collections::BTreeMap<String, u32>,
    pub function_index: Option<u32>,
    pub module_name: Option<String>,
    pub related_function_span: Option<DiagnosticSpan>,
    pub check_id: Option<&'static str>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct AdmissionError {
    pub code: &'static str,
    pub path: String,
    pub message: String,
    pub diagnostic: Option<Box<DiagnosticContext>>,
    pub resource: Option<Box<prometeu_bytecode::load_limits::LoadFailure>>,
}
impl std::fmt::Display for AdmissionError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{} at {}: {}", self.code, self.path, self.message)
    }
}
impl std::error::Error for AdmissionError {}

pub(crate) fn fail(
    code: &'static str,
    path: impl Into<String>,
    message: impl Into<String>,
) -> AdmissionError {
    AdmissionError {
        code,
        path: path.into(),
        message: message.into(),
        diagnostic: None,
        resource: None,
    }
}

/// A validated, immutable view of the decoded graph.
pub struct AdmittedGraph {
    backend: Backend,
    profile: String,
}
impl AdmittedGraph {
    pub fn profile(&self) -> &str {
        &self.profile
    }
    pub fn backend(&self) -> &Backend {
        &self.backend
    }
}

/// Decode and admit one envelope, preserving ordering and metadata.
pub fn admit(bytes: &[u8], expected_profile: &str) -> Result<AdmittedGraph, AdmissionError> {
    if bytes.len() > MAX_WIRE_BYTES {
        return Err(fail("size_limit", "envelope", "wire exceeds 64 MiB"));
    }
    if !matches!(expected_profile, "core-v1" | "experimental-v1") {
        return Err(fail("profile", "compatibility.vm_profile", "unsupported expected profile"));
    }
    let envelope =
        Envelope::parse_from_bytes(bytes).map_err(|e| fail("wire", "envelope", e.to_string()))?;
    reject_unknown(&envelope, "envelope")?;
    let compatibility = envelope
        .compatibility
        .as_ref()
        .ok_or_else(|| fail("missing", "compatibility", "required"))?;
    if compatibility.schema_version != Some(1)
        || compatibility.pbx_version != Some(0)
        || compatibility.vm_profile.as_deref() != Some(expected_profile)
    {
        return Err(fail("compatibility", "compatibility", "schema, PBX or profile mismatch"));
    }
    if compatibility.intrinsics_sha256.as_slice() != &Sha256::digest(INTRINSICS)[..]
        || compatibility.constants_sha256.as_slice() != &Sha256::digest(CONSTANTS)[..]
    {
        return Err(fail("catalog", "compatibility", "catalog fingerprint mismatch"));
    }
    let graph = envelope.backend.as_ref().ok_or_else(|| fail("missing", "backend", "required"))?;
    validate::graph(graph).map_err(|error| attribute_graph_error(graph, error))?;
    let backend =
        envelope.backend.into_option().ok_or_else(|| fail("missing", "backend", "required"))?;
    Ok(AdmittedGraph { backend, profile: expected_profile.to_owned() })
}

// Graph validation paths identify wire function and instruction indices. No
// byte offset exists until lowering, so admission diagnostics leave pc absent.
fn attribute_graph_error(graph: &Backend, mut error: AdmissionError) -> AdmissionError {
    let Some(rest) = error.path.strip_prefix("backend.functions[") else { return error };
    let Some((index, rest)) = rest.split_once(']') else { return error };
    let Some(function) = index.parse::<usize>().ok().and_then(|i| graph.functions.get(i)) else {
        return error;
    };
    let instruction_span = rest
        .strip_prefix(".instructions[")
        .and_then(|r| r.split_once(']'))
        .and_then(|(i, _)| i.parse::<usize>().ok())
        .and_then(|i| function.instructions.get(i))
        .and_then(|i| i.span.as_ref());
    let anchor = graph
        .synthetic_functions
        .iter()
        .find(|s| s.module_id == function.module_id && s.name == function.name)
        .and_then(|s| s.span.as_ref());
    let (attribution, span) = if let Some(anchor) = anchor {
        (AttributionKind::Generated, Some(anchor))
    } else {
        (AttributionKind::Source, instruction_span)
    };
    let span = span.and_then(|s| match (s.file_id, s.start, s.end) {
        (Some(file_id), Some(start), Some(end)) if file_id >= 0 && start >= 0 && end >= start => {
            Some(DiagnosticSpan { file_id, start, end })
        }
        _ => None,
    });
    let attribution = if span.is_none() && attribution == AttributionKind::Source {
        AttributionKind::Unknown
    } else {
        attribution
    };
    error.diagnostic = Some(Box::new(DiagnosticContext {
        attribution,
        span,
        function_name: function.name.clone(),
        pc: None,
        semantic_facts: function.semantic_facts.as_ref().cloned().unwrap_or_default(),
        parameters: Default::default(),
        function_index: None,
        module_name: None,
        related_function_span: diagnostic_span(function.span.as_ref()),
        check_id: None,
    }));
    error
}

pub(crate) fn diagnostic_span(span: Option<&wire::irbackend::Span>) -> Option<DiagnosticSpan> {
    span.and_then(|s| match (s.file_id, s.start, s.end) {
        (Some(file_id), Some(start), Some(end)) if file_id >= 0 && start >= 0 && end >= start => {
            Some(DiagnosticSpan { file_id, start, end })
        }
        _ => None,
    })
}

fn reject_unknown(message: &dyn MessageDyn, path: &str) -> Result<(), AdmissionError> {
    if message.unknown_fields_dyn().iter().next().is_some() {
        return Err(fail("unknown_field", path, "unknown protobuf field"));
    }
    for field in message.descriptor_dyn().fields() {
        let next = format!("{path}.{}", field.name());
        match field.get_reflect(message) {
            ReflectFieldRef::Optional(value) => {
                if let Some(ReflectValueRef::Message(child)) = value.value() {
                    reject_unknown(&*child, &next)?;
                }
            }
            ReflectFieldRef::Repeated(values) => {
                for (index, value) in values.into_iter().enumerate() {
                    if let ReflectValueRef::Message(child) = value {
                        reject_unknown(&*child, &format!("{next}[{index}]"))?;
                    }
                }
            }
            ReflectFieldRef::Map(_) => return Err(fail("wire", next, "unexpected map field")),
        }
    }
    Ok(())
}

#[cfg(test)]
mod admission_tests {
    use super::*;

    #[test]
    fn rejects_oversized_and_malformed_wire() {
        let too_large = vec![0; MAX_WIRE_BYTES + 1];
        assert_eq!(admit(&too_large, "core-v1").err().unwrap().code, "size_limit");
        assert_eq!(admit(&[0xff], "core-v1").err().unwrap().code, "wire");
        assert_eq!(admit(&[], "unsupported").err().unwrap().code, "profile");
    }

    #[test]
    fn rejects_unknown_nested_field_before_graph_validation() {
        let mut envelope = Envelope::new();
        let mut backend = Backend::new();
        let mut function = wire::irbackend::Function::new();
        function.special_fields.mut_unknown_fields().add_varint(99, 1);
        backend.functions.push(function);
        envelope.backend = protobuf::MessageField::some(backend);
        let error = admit(&envelope.write_to_bytes().unwrap(), "core-v1").err().unwrap();
        assert_eq!(error.code, "unknown_field");
        assert_eq!(error.path, "envelope.backend.functions[0]");
    }
}

mod emit;
mod emit_rom;

/// Admit a wire envelope, lower it, and emit a deterministic PBX module.
pub fn compile(bytes: &[u8], profile: &str) -> Result<Vec<u8>, AdmissionError> {
    let graph = admit(bytes, profile)?;
    let program = lowering::lower(&graph)?;
    emit::emit(&program)
}
