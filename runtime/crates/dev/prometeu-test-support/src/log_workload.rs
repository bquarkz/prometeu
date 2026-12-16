//! A bounded log producer shared by Play and headless qualification tests.

use crate::program::{TestProgram, int64_signature};
use prometeu_bytecode::assembler::assemble;
use prometeu_bytecode::model::{ConstantPoolEntry, Export, SyscallDecl};
use std::path::{Path, PathBuf};

const PACKET: &str = r#"{"name":"qualification.sample","category":"test","template":"Log: {detail} ({index})","properties":{"detail":{"type":"string","value":"Studio \"café\"\nlog delivery"},"index":{"type":"int32","value":42}}}"#;

pub struct LogCartridge(PathBuf);

impl LogCartridge {
    pub fn new(fault: bool) -> Self {
        let nonce =
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
        let path = std::env::temp_dir()
            .join(format!("prometeu-log-workload-{}-{nonce}", std::process::id()));
        std::fs::create_dir(&path).unwrap();
        let mut code = assemble("PUSH_I32 2\nHOSTCALL 0\nJMP_IF_FALSE 0").unwrap();
        let destination = code.len() - 4;
        code.extend(assemble(&"PUSH_I32 2\nPUSH_CONST 0\nHOSTCALL 1\nPOP\n".repeat(10)).unwrap());
        let return_pc = u32::try_from(code.len()).unwrap();
        code[destination..][..4].copy_from_slice(&return_pc.to_le_bytes());
        code.extend(assemble(if fault { "TRAP\n" } else { "RET\n" }).unwrap());
        let mut program = TestProgram::single(code, int64_signature(0, 0), 0, 2);
        program.const_pool = vec![ConstantPoolEntry::String(PACKET.into())];
        program.exports = vec![Export { symbol: "main".into(), func_idx: 0 }];
        program.syscalls = [("enabled", 1), ("emit", 2)]
            .into_iter()
            .map(|(name, arg_slots)| SyscallDecl {
                module: "log".into(),
                name: name.into(),
                version: 1,
                arg_slots,
                ret_slots: 1,
            })
            .collect();
        std::fs::write(path.join("program.pbx"), program.serialize()).unwrap();
        std::fs::write(
            path.join("manifest.json"),
            br#"{
            "magic":"PMTU","cartridge_version": 2,"app_id": "00000000-0000-4000-8000-000000000029", "identity_sha256": "0000000000000000000000000000000000000000000000000000000000000000","title":"Log qualification",
            "app_version":"0.1.0","app_mode":"Game","capabilities":["log"]
        }"#,
        )
        .unwrap();
        Self(path)
    }

    pub fn path(&self) -> &Path {
        &self.0
    }

    pub fn packet_bytes() -> usize {
        PACKET.len()
    }
}

impl Drop for LogCartridge {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}
