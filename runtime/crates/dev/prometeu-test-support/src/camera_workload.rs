//! Minimal native virtual camera producer for host protocol tests.
use crate::program::{TestProgram, int64_signature};
use prometeu_bytecode::assembler::assemble;
use prometeu_bytecode::model::{ConstantPoolEntry, Export, SyscallDecl};
use std::path::{Path, PathBuf};

pub struct CameraCartridge(PathBuf);

impl Default for CameraCartridge {
    fn default() -> Self {
        Self::new()
    }
}

impl CameraCartridge {
    pub fn from_pbx(pbx: &Path) -> Self {
        let value = Self::new();
        std::fs::copy(pbx, value.0.join("program.pbx")).unwrap();
        std::fs::copy(
            Path::new(env!("CARGO_MANIFEST_DIR"))
                .join("../../../test-cartridges/stress-console/assets.pa"),
            value.0.join("assets.pa"),
        )
        .unwrap();
        std::fs::write(value.0.join("manifest.json"), br#"{"magic":"PMTU","cartridge_version":2,"app_id":"00000000-0000-4000-8000-000000000030","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","title":"Camera qualification","app_version":"0.1.0","app_mode":"Game","capabilities":["system","scene","composer","asset","bank","log","gfx2d","gfxui"]}"#).unwrap();
        value
    }
    pub fn new() -> Self {
        let nonce =
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
        let path = std::env::temp_dir()
            .join(format!("prometeu-camera-workload-{}-{nonce}", std::process::id()));
        std::fs::create_dir(&path).unwrap();
        let mut code = assemble("HOSTCALL 0\nSET_LOCAL 0\nPOP\nGET_LOCAL 0\nPUSH_I32 0\nPUSH_F64 f64:0x0000000000000000\nPUSH_F64 f64:0x0000000000000000\nHOSTCALL 1\nSET_LOCAL 1\nPOP\nGET_LOCAL 1\nPUSH_I32 42\nPUSH_CONST 0\nPUSH_CONST 1\nPUSH_I32 7\nHOSTCALL 2\nPOP_N 2\n").unwrap();
        let frame_pc = code.len();
        code.extend(assemble(&format!("FRAME_SYNC\nJMP {frame_pc}")).unwrap());
        let mut program = TestProgram::single(code, int64_signature(0, 0), 2, 8);
        program.const_pool = vec![
            ConstantPoolEntry::String("Room".into()),
            ConstantPoolEntry::String("Follow".into()),
        ];
        program.exports = vec![Export { symbol: "main".into(), func_idx: 0 }];
        program.syscalls = [
            ("scene_arena", "open", 0, 2),
            ("scene_arena", "entity_create_root", 4, 2),
            ("camera_queue", "register", 5, 2),
        ]
        .into_iter()
        .map(|(module, name, arg_slots, ret_slots)| SyscallDecl {
            module: module.into(),
            name: name.into(),
            version: 1,
            arg_slots,
            ret_slots,
        })
        .collect();
        std::fs::write(path.join("program.pbx"), program.serialize()).unwrap();
        std::fs::write(path.join("manifest.json"), br#"{"magic":"PMTU","cartridge_version":2,"app_id":"00000000-0000-4000-8000-000000000030","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","title":"Camera qualification","app_version":"0.1.0","app_mode":"Game","capabilities":["scene"]}"#).unwrap();
        Self(path)
    }
    pub fn path(&self) -> &Path {
        &self.0
    }
}
impl Drop for CameraCartridge {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}
