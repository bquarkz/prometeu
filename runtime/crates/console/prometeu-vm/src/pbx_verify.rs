//! Offline PBX verification. This does not bind hosts or create a VM.
use prometeu_bytecode::{
    decode_next,
    isa::core::CoreOpCode,
    load_limits::{LoadBudget, LoadCode, LoadFailure, LoadReason, LoadResource},
    registry_codec::OwnedPbx,
};
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VerifyProfile {
    CoreV1,
    ExperimentalV1,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VerificationReport {
    pub functions: usize,
    pub imports: usize,
    pub profile: VerifyProfile,
}
pub(crate) fn host_abi_matches(
    host: &prometeu_bytecode::model::SyscallDecl,
    args: u16,
    results: u16,
) -> bool {
    host.arg_slots == args && host.ret_slots == results
}
/// Verify a preload PBX against symbolic host declarations with a caller-owned budget.
pub fn verify(
    bytes: &[u8],
    budget: &mut LoadBudget,
    profile: VerifyProfile,
) -> Result<VerificationReport, LoadFailure> {
    use LoadResource as Q;
    let domains = [
        Q::PbxBytes,
        Q::CodeBytes,
        Q::Types,
        Q::Functions,
        Q::Implementations,
        Q::NestedRecords,
        Q::NameBytes,
        Q::RegistryBytes,
        Q::TemporaryBytes,
        Q::ConstantEntries,
        Q::ConstantStringBytes,
    ];
    let before = domains.map(|x| budget.used(x));
    let result = (|| {
        let module = OwnedPbx::parse(bytes, budget)?;
        let functions = module.registry.declarations().functions.len();
        if functions == 0 {
            return Err(LoadFailure::new(LoadCode::InvalidEntrypoint, LoadReason::FunctionId)
                .in_function(0, None));
        }
        if !module.registry.declarations().functions[0].captures.is_empty() {
            return Err(LoadFailure::new(
                LoadCode::InvalidEntrypoint,
                LoadReason::CapturedDirectCall,
            )
            .in_function(0, None));
        }
        for host in &module.syscalls {
            for entry in prometeu_hal::syscalls::catalogue() {
                budget.work(1)?;
                if entry.meta.version == host.version
                    && crate::program_image::same_text(entry.meta.module, &host.module, budget)?
                    && crate::program_image::same_text(entry.meta.name, &host.name, budget)?
                    && !host_abi_matches(host, entry.meta.arg_slots as u16, entry.meta.ret_slots)
                {
                    return Err(LoadFailure::new(LoadCode::InvalidCode, LoadReason::Signature));
                }
            }
        }
        crate::registry_verifier::types::validate_registry_types_with_hosts(
            &module.code,
            &module.registry,
            &module.constants,
            Some(&module.syscalls),
            budget,
        )?;
        let mut used = crate::program_image::scratch::<bool>(module.syscalls.len(), budget)?;
        used.resize(module.syscalls.len(), false);
        for function in &module.registry.declarations().functions {
            let end = function.code_offset as usize + function.code_len as usize;
            let mut pc = function.code_offset as usize;
            while pc < end {
                budget.work(1)?;
                let instruction = decode_next(pc, &module.code[..end]).map_err(|_| {
                    LoadFailure::new(LoadCode::InvalidCode, LoadReason::UnknownOpcode)
                })?;
                if instruction.opcode == CoreOpCode::Hostcall {
                    used[instruction.imm_u32().unwrap() as usize] = true;
                }
                pc = instruction.next_pc;
            }
        }
        budget.work(used.len())?;
        if let Some(record) = used.iter().position(|used| !used) {
            return Err(LoadFailure::new(LoadCode::InvalidCode, LoadReason::UnusedSyscallDecl)
                .in_section(5)
                .record(record as u32));
        }
        Ok(VerificationReport { functions, imports: module.syscalls.len(), profile })
    })();
    for (resource, prior) in domains.into_iter().zip(before) {
        budget.refund(resource, budget.used(resource) - prior);
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_bytecode::{
        load_limits::{LoadCode, LoadLimits},
        model::SyscallDecl,
        registry::{FunctionDecl, Registry, RegistryDeclarations},
        registry_codec::PbxModule,
    };
    fn fixture(code: &[u8], hosts: &[SyscallDecl]) -> Vec<u8> {
        let registry = Registry::resolve(
            RegistryDeclarations {
                functions: vec![FunctionDecl {
                    code_len: code.len() as u32,
                    max_stack_slots: 1,
                    ..Default::default()
                }],
                ..Default::default()
            },
            code.len(),
            &mut LoadBudget::new(LoadLimits::default()),
        )
        .unwrap();
        PbxModule {
            registry: &registry,
            constants: &[],
            code,
            debug: None,
            exports: &[],
            syscalls: hosts,
        }
        .serialize(&mut LoadBudget::new(LoadLimits::default()))
        .unwrap()
    }
    fn host() -> SyscallDecl {
        SyscallDecl {
            module: "unknown".into(),
            name: "operation".into(),
            version: 1,
            arg_slots: 0,
            ret_slots: 0,
        }
    }
    #[test]
    fn symbolic_host_does_not_require_binding_and_bad_references_fail() {
        let bytes = fixture(&[0x71, 0, 0, 0, 0, 0, 1, 0], &[host()]);
        let result =
            verify(&bytes, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .unwrap();
        assert_eq!((result.functions, result.imports), (1, 1));
        let invalid = fixture(&[0x71, 0, 1, 0, 0, 0, 1, 0], &[host()]);
        assert!(
            verify(&invalid, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_err()
        );
        let unused = fixture(&[1, 0], &[host()]);
        assert!(
            verify(&unused, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_err()
        );
        let raw = fixture(&[0x70, 0, 0, 0, 0, 0, 1, 0], &[]);
        assert!(
            verify(&raw, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_err()
        );
    }
    #[test]
    fn unused_syscall_reports_first_unused_declaration() {
        let mut unused_first = host();
        unused_first.name = "unused_first".into();
        let mut unused_second = host();
        unused_second.name = "unused_second".into();
        let bytes = fixture(&[0x71, 0, 0, 0, 0, 0, 1, 0], &[host(), unused_first, unused_second]);
        let failure =
            verify(&bytes, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .unwrap_err();
        assert_eq!(failure.code, LoadCode::InvalidCode);
        assert_eq!(failure.reason, LoadReason::UnusedSyscallDecl);
        assert_eq!(failure.section, Some(5));
        assert_eq!(failure.record, Some(1));
    }
    #[test]
    fn symbolic_host_abi_and_stack_are_checked_without_runtime_binding() {
        let meta = &prometeu_hal::syscalls::catalogue().next().unwrap().meta;
        let mismatch = SyscallDecl {
            module: meta.module.into(),
            name: meta.name.into(),
            version: meta.version,
            arg_slots: (meta.arg_slots as u16).wrapping_add(1),
            ret_slots: meta.ret_slots,
        };
        let code = [0x71, 0, 0, 0, 0, 0, 1, 0];
        assert_eq!(
            verify(
                &fixture(&code, &[mismatch]),
                &mut LoadBudget::new(LoadLimits::default()),
                VerifyProfile::CoreV1
            )
            .unwrap_err()
            .reason,
            LoadReason::Signature
        );
        let mut needs_argument = host();
        needs_argument.arg_slots = 1;
        assert_eq!(
            verify(
                &fixture(&code, &[needs_argument]),
                &mut LoadBudget::new(LoadLimits::default()),
                VerifyProfile::ExperimentalV1
            )
            .unwrap_err()
            .reason,
            LoadReason::StackUnderflow
        );
        let valid = fixture(&code, &[host()]);
        assert!(
            crate::ValidatedProgramImage::load(
                &valid,
                &mut LoadBudget::new(LoadLimits::default()),
                0
            )
            .is_err()
        );
        assert!(
            verify(&valid, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_ok()
        );
    }
    #[test]
    fn malformed_and_budget_refusal_are_structured() {
        assert!(
            verify(&[0, 1], &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_err()
        );
        let bytes = fixture(&[1, 0], &[]);
        let limits = LoadLimits { work: 1, ..LoadLimits::default() };
        let failure =
            verify(&bytes, &mut LoadBudget::new(limits), VerifyProfile::CoreV1).unwrap_err();
        assert_eq!(failure.code, LoadCode::ResourceLimit);
        assert!(failure.resource.is_some());
    }
    #[test]
    fn audit_preserves_prior_budget_on_failure_and_rechecks_limits() {
        use prometeu_bytecode::load_limits::LoadResource as Q;
        let bytes = fixture(&[1, 0], &[]);
        let limits = LoadLimits { temporary_bytes: 8, ..LoadLimits::default() };
        let mut budget = LoadBudget::new(limits);
        budget.charge(Q::TemporaryBytes, 7).unwrap();
        let prior_work = budget.used(Q::Work);
        let first = verify(&bytes, &mut budget, VerifyProfile::CoreV1).unwrap_err();
        assert_eq!(first.code, LoadCode::ResourceLimit);
        assert_eq!(budget.used(Q::TemporaryBytes), 7);
        assert!(budget.used(Q::Work) >= prior_work);
        let second = verify(&bytes, &mut budget, VerifyProfile::CoreV1).unwrap_err();
        assert_eq!(second.code, LoadCode::ResourceLimit);
        assert_eq!(budget.used(Q::TemporaryBytes), 7);
    }
    #[test]
    fn rejects_bad_abi_even_after_halt_and_unsupported_version() {
        let meta = &prometeu_hal::syscalls::catalogue().next().unwrap().meta;
        let mismatch = SyscallDecl {
            module: meta.module.into(),
            name: meta.name.into(),
            version: meta.version,
            arg_slots: (meta.arg_slots as u16).wrapping_add(1),
            ret_slots: meta.ret_slots,
        };
        let bytes = fixture(&[1, 0, 0x71, 0, 0, 0, 0, 0], &[mismatch]);
        assert_eq!(
            verify(&bytes, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .unwrap_err()
                .reason,
            LoadReason::Signature
        );
        let mut bytes = fixture(&[1, 0], &[]);
        bytes[4] = 1;
        assert!(
            verify(&bytes, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_err()
        );
    }
    #[test]
    fn audit_does_not_grant_capabilities_to_runtime() {
        let meta = &prometeu_hal::syscalls::catalogue()
            .find(|e| e.meta.caps != 0 && e.meta.arg_slots <= 1 && e.meta.ret_slots <= 1)
            .unwrap()
            .meta;
        let declaration = SyscallDecl {
            module: meta.module.into(),
            name: meta.name.into(),
            version: meta.version,
            arg_slots: meta.arg_slots as u16,
            ret_slots: meta.ret_slots,
        };
        let mut code = Vec::new();
        if meta.arg_slots != 0 {
            code.extend_from_slice(&[0x17, 0, 0, 0, 0, 0]);
        }
        code.extend_from_slice(&[0x71, 0, 0, 0, 0, 0]);
        if meta.ret_slots != 0 {
            code.extend_from_slice(&[0x11, 0]);
        }
        code.extend_from_slice(&[1, 0]);
        let bytes = fixture(&code, &[declaration]);
        assert!(
            verify(&bytes, &mut LoadBudget::new(LoadLimits::default()), VerifyProfile::CoreV1)
                .is_ok()
        );
        assert!(
            crate::ValidatedProgramImage::load(
                &bytes,
                &mut LoadBudget::new(LoadLimits::default()),
                0
            )
            .is_err()
        );
    }
}
