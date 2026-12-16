//! Standalone PBX audit. Runtime admission remains mandatory and separately binds hosts.
use prometeu_bytecode::load_limits::{LoadBudget, LoadCode, LoadLimits, LoadResource};
use serde_json::{Value, json};
use std::{fs::File, io::Read, path::Path};

pub(crate) fn run(
    input: &Path,
    profile: &str,
    work_limit: Option<u64>,
    memory_limit: Option<u64>,
) -> Result<(), (i32, Value)> {
    let mut limits = LoadLimits::default();
    if work_limit.is_some_and(|n| n > limits.work)
        || memory_limit.is_some_and(|n| n > limits.temporary_bytes)
    {
        return Err((
            2,
            json!({"version":1,"code":"arguments","message":"requested budget exceeds the supported ceiling"}),
        ));
    }
    if let Some(n) = work_limit {
        limits.work = n;
    }
    if let Some(n) = memory_limit {
        limits.temporary_bytes = n;
    }
    let mut bytes = Vec::new();
    let file = File::open(input)
        .map_err(|e| (3, json!({"version":1,"code":"input_io","message":e.to_string()})))?;
    file.take(limits.pbx_bytes + 1)
        .read_to_end(&mut bytes)
        .map_err(|e| (3, json!({"version":1,"code":"input_io","message":e.to_string()})))?;
    if bytes.len() as u64 > limits.pbx_bytes {
        return Err((
            4,
            json!({"version":1,"code":"size_limit","resource":"PbxBytes","actual":bytes.len(),"limit":limits.pbx_bytes}),
        ));
    }
    let mut budget = LoadBudget::new(limits);
    let target = match profile {
        "core-v1" => prometeu_vm::pbx_verify::VerifyProfile::CoreV1,
        "experimental-v1" => prometeu_vm::pbx_verify::VerifyProfile::ExperimentalV1,
        _ => {
            return Err((
                2,
                json!({"version":1,"code":"arguments","message":"unsupported profile"}),
            ));
        }
    };
    match prometeu_vm::pbx_verify::verify(&bytes, &mut budget, target) {
        Ok(report) => {
            println!(
                "{}",
                json!({"version":1,"status":"verified","input":input,"pbx_version":0,"profile":profile,
                "profile_origin":"selected; PBX v0 does not identify the producer profile",
                "host_binding":"symbolic; runtime capabilities and availability are not checked",
                "functions":report.functions,"imports":report.imports,
                "work_limit":budget.limit(LoadResource::Work),
                "memory_limit":budget.limit(LoadResource::TemporaryBytes),
                "work_used":budget.used(LoadResource::Work),
                "memory_peak":budget.peak_usage(LoadResource::TemporaryBytes)})
            );
            Ok(())
        }
        Err(error) => Err((
            4,
            json!({"version":1,"code":"verification_failed","profile":profile,
            "failure_kind":if error.code == LoadCode::ResourceLimit { "verification-limit" } else { "invalid-artifact" },"failure":error,
            "work_limit":budget.limit(LoadResource::Work),"memory_limit":budget.limit(LoadResource::TemporaryBytes),
            "work_used":budget.used(LoadResource::Work),"memory_peak":budget.peak_usage(LoadResource::TemporaryBytes)}),
        )),
    }
}
