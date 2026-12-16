//! CLI audit tests use an independently specified PBX, without a compiler or VM execution.
use serde_json::Value;
use std::{
    fs,
    path::PathBuf,
    process::Command,
    sync::atomic::{AtomicU64, Ordering},
};

static NEXT: AtomicU64 = AtomicU64::new(0);
fn fixture() -> Vec<u8> {
    // Normative minimal PBX v0, also independently checked by bytecode registry tests.
    let hex = "50 42 58 00 00 00 00 00 08 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
    00 00 00 00 80 00 00 00 04 00 00 00 01 00 00 00 84 00 00 00 1e 00 00 00 02 00 00 00 a2 00 00 00 02 00 00 00
    04 00 00 00 a4 00 00 00 04 00 00 00 05 00 00 00 a8 00 00 00 04 00 00 00 06 00 00 00 ac 00 00 00 0a 00 00 00
    07 00 00 00 b6 00 00 00 04 00 00 00 08 00 00 00 ba 00 00 00 08 00 00 00 00 00 00 00
    01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00 00 00 00 00 01 00
    00 00 00 00 00 00 00 00 01 00 00 00 00 00 13 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00";
    hex.split_whitespace().map(|x| u8::from_str_radix(x, 16).unwrap()).collect()
}
struct Artifact(PathBuf);
impl Artifact {
    fn new(bytes: &[u8]) -> Self {
        let path = std::env::temp_dir().join(format!(
            "prometeu-verify-{}-{}.pbx",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        fs::write(&path, bytes).unwrap();
        Self(path)
    }
    fn invoke(&self, args: &[&str]) -> std::process::Output {
        Command::new(env!("CARGO_BIN_EXE_prometeu"))
            .arg("verify")
            .arg(&self.0)
            .args(args)
            .output()
            .unwrap()
    }
}
impl Drop for Artifact {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}
fn json(bytes: &[u8]) -> Value {
    serde_json::from_slice(bytes).unwrap()
}

#[test]
fn verifies_independent_artifact_under_both_supported_profiles() {
    let artifact = Artifact::new(&fixture());
    for profile in ["core-v1", "experimental-v1"] {
        let output = artifact.invoke(&["--profile", profile]);
        assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
        let report = json(&output.stdout);
        assert_eq!(report["status"], "verified");
        assert_eq!(report["profile"], profile);
        assert!(report["work_used"].as_u64().unwrap() > 0);
    }
}
#[test]
fn malformed_artifact_and_exhausted_budget_fail_with_structured_diagnostics() {
    let mut invalid = fixture();
    invalid[0] = 0;
    let output = Artifact::new(&invalid).invoke(&[]);
    assert_eq!(output.status.code(), Some(4));
    assert_eq!(json(&output.stderr)["code"], "verification_failed");
    let output = Artifact::new(&fixture()).invoke(&["--work-limit", "0"]);
    assert_eq!(output.status.code(), Some(4));
    let failure = json(&output.stderr);
    assert_eq!(failure["failure_kind"], "verification-limit");
    assert_eq!(failure["failure"]["code"], "LOAD_RESOURCE_LIMIT");
    assert_eq!(failure["failure"]["limit"], 0);
    let output = Artifact::new(&fixture()).invoke(&["--memory-limit", "0"]);
    assert_eq!(output.status.code(), Some(4));
    assert_eq!(json(&output.stderr)["failure_kind"], "verification-limit");
}
#[test]
fn unsupported_profile_and_excessive_budget_are_rejected() {
    let artifact = Artifact::new(&fixture());
    assert_eq!(artifact.invoke(&["--profile", "future-v1"]).status.code(), Some(2));
    let output = artifact.invoke(&["--memory-limit", "18446744073709551615"]);
    assert_eq!(output.status.code(), Some(2));
    assert_eq!(json(&output.stderr)["code"], "arguments");
}

#[test]
fn missing_artifact_reports_input_failure() {
    let artifact = Artifact::new(&fixture());
    fs::remove_file(&artifact.0).unwrap();
    let output = artifact.invoke(&[]);
    assert_eq!(output.status.code(), Some(3));
    assert_eq!(json(&output.stderr)["code"], "input_io");
}

#[test]
fn symbolic_host_does_not_require_an_installed_runtime_service() {
    use prometeu_bytecode::{
        load_limits::{LoadBudget, LoadLimits},
        model::SyscallDecl,
        registry::{FunctionDecl, Registry, RegistryDeclarations},
        registry_codec::PbxModule,
    };
    let code = [0x71, 0, 0, 0, 0, 0, 1, 0]; // HOSTCALL 0; HALT
    let registry = Registry::resolve(
        RegistryDeclarations {
            functions: vec![FunctionDecl { code_len: code.len() as u32, ..Default::default() }],
            ..Default::default()
        },
        code.len(),
        &mut LoadBudget::new(LoadLimits::default()),
    )
    .unwrap();
    let host = SyscallDecl {
        module: "uninstalled-fixture".into(),
        name: "operation".into(),
        version: 1,
        arg_slots: 0,
        ret_slots: 0,
    };
    let bytes = PbxModule {
        registry: &registry,
        constants: &[],
        code: &code,
        debug: None,
        exports: &[],
        syscalls: std::slice::from_ref(&host),
    }
    .serialize(&mut LoadBudget::new(LoadLimits::default()))
    .unwrap();
    let output = Artifact::new(&bytes).invoke(&[]);
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    let report = json(&output.stdout);
    assert_eq!(report["imports"], 1);
    assert!(report["host_binding"].as_str().unwrap().contains("symbolic"));

    let short_code = [1, 0]; // HALT; the declared host is never referenced.
    let registry = Registry::resolve(
        RegistryDeclarations {
            functions: vec![FunctionDecl {
                code_len: short_code.len() as u32,
                ..Default::default()
            }],
            ..Default::default()
        },
        short_code.len(),
        &mut LoadBudget::new(LoadLimits::default()),
    )
    .unwrap();
    let unused = PbxModule {
        registry: &registry,
        constants: &[],
        code: &short_code,
        debug: None,
        exports: &[],
        syscalls: &[host],
    }
    .serialize(&mut LoadBudget::new(LoadLimits::default()))
    .unwrap();
    let output = Artifact::new(&unused).invoke(&[]);
    assert_eq!(output.status.code(), Some(4));
    let failure = json(&output.stderr);
    assert_eq!(failure["failure"]["reason"], "UnusedSyscallDecl");
    assert_eq!(failure["failure"]["section"], 5);
    assert_eq!(failure["failure"]["record"], 0);
}
