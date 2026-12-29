//! This module emits guest code. It never simulates particles or precomputes motion.
use prometeu_bytecode::{
    assemble,
    load_limits::LoadBudget,
    model::{ConstantPoolEntry, DebugInfo, Export, SyscallDecl},
    registry::{
        BuiltinId, FunctionDecl, NamedType, Registry, RegistryDeclarations, TypeDecl, TypeId,
        TypeKind,
    },
    registry_codec::PbxModule,
};

pub const PARTICLE_TRAVEL_SCALE: f64 = 1.5;
pub const DEFAULT_SEED: i64 = 0x5052_4f4d;
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Preset {
    Light,
    Normal,
    Heavy,
}
impl Preset {
    pub fn name(self) -> &'static str {
        match self {
            Self::Light => "light",
            Self::Normal => "normal",
            Self::Heavy => "heavy",
        }
    }
    pub fn particles(self) -> i32 {
        match self {
            Self::Light => 64,
            Self::Normal => 128,
            Self::Heavy => 384,
        }
    }
    pub fn substeps(self) -> i32 {
        match self {
            Self::Light => 1,
            Self::Normal => 2,
            Self::Heavy => 4,
        }
    }
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "light" => Some(Self::Light),
            "normal" => Some(Self::Normal),
            "heavy" => Some(Self::Heavy),
            _ => None,
        }
    }
}

// Registry: 0:Int32, 1:Int64, 2:Float, 3:Random, 4:Particle, 5:Array<Particle>.
// Particle: x,y,vx,vy:Float; life,palette:Int32. Global 2 roots RNG, 3 roots array.
// Main locals: i,particle,time,pass,x,y,vx,vy,radius,angle,phase,speed,px,py,ring,segment.
struct Code(Vec<u8>);
impl Code {
    fn emit(&mut self, s: &str) {
        self.0.extend(assemble(s).expect("guest assembly"));
    }
    fn float(&mut self, x: f64) {
        self.emit(&format!("PUSH_F64 f64:0x{:016x}", x.to_bits()));
    }
    fn intrinsic(&mut self, owner: &str, name: &str) {
        let meta =
            prometeu_vm::lookup_intrinsic(owner, name, 1).expect("runtime intrinsic catalog");
        self.emit(&format!("INTRINSIC {}", meta.id));
    }
    fn branch(&mut self, opcode: &str) -> usize {
        let at = self.0.len() + 2;
        self.emit(&format!("{opcode} 0"));
        at
    }
    fn patch(&mut self, at: usize, target: usize) {
        self.0[at..at + 4].copy_from_slice(&(target as u32).to_le_bytes());
    }
    fn here(&self) -> usize {
        self.0.len()
    }
    fn jump(&mut self, to: usize) {
        self.emit(&format!("JMP {to}"));
    }
    fn field(&mut self, n: u32) {
        self.emit(&format!("GET_LOCAL 1\nSTRUCT_GET type=4,field={n}"));
    }
    fn set_field_local(&mut self, n: u32, local: u32) {
        self.emit(&format!("GET_LOCAL 1\nGET_LOCAL {local}\nSTRUCT_SET type=4,field={n}"));
    }
    fn respawn(&mut self) {
        for (field, extent) in [(0, 270.0), (1, 130.0), (2, 0.8), (3, 0.8)] {
            self.emit("GET_LOCAL 1\nGET_GLOBAL 2");
            self.intrinsic("random", "nextf");
            self.float(2.0);
            self.emit("MUL");
            self.float(1.0);
            self.emit("SUB");
            self.float(extent);
            self.emit(&format!("MUL\nSTRUCT_SET type=4,field={field}"));
        }
        self.emit("GET_LOCAL 1\nGET_GLOBAL 2\nPUSH_I64 45\nPUSH_I64 225");
        self.intrinsic("random", "range");
        self.intrinsic("math.i64", "to_i32");
        self.emit("STRUCT_SET type=4,field=4\nGET_LOCAL 1\nGET_GLOBAL 2");
        self.intrinsic("random", "next");
        self.emit("PUSH_I64 7\nBIT_AND");
        self.intrinsic("math.i64", "to_i32");
        self.emit("PUSH_I32 8\nADD\nSTRUCT_SET type=4,field=5\nGET_GLOBAL 6\nPUSH_I32 1\nADD\nSET_GLOBAL 6");
    }
    fn submit(&mut self) {
        // The machine returns status; retain it and report failures instead of silently dropping.
        self.emit("HOSTCALL 4\nGET_GLOBAL 5\nADD\nSET_GLOBAL 5");
    }
}

pub fn program(preset: Preset, seed: i64) -> Vec<u8> {
    let mut c = Code(Vec::new());
    c.emit("GET_GLOBAL 1\nPUSH_I32 0\nEQ");
    let initialized = c.branch("JMP_IF_FALSE");
    c.emit(&format!("PUSH_I64 {seed}"));
    c.intrinsic("random", "new");
    c.emit(&format!(
        "SET_GLOBAL 2\nPUSH_I64 {}\nARRAY_NEW 5\nSET_GLOBAL 3\nPUSH_I32 0\nSET_LOCAL 0",
        preset.particles()
    ));
    let init = c.here();
    c.emit("STRUCT_NEW 4\nSET_LOCAL 1");
    c.respawn();
    c.emit("GET_GLOBAL 3\nGET_LOCAL 0");
    c.intrinsic("math.i32", "to_i64");
    c.emit(&format!("GET_LOCAL 1\nARRAY_SET 5\nGET_LOCAL 0\nPUSH_I32 1\nADD\nSET_LOCAL 0\nGET_LOCAL 0\nPUSH_I32 {}\nLT",preset.particles()));
    let done = c.branch("JMP_IF_FALSE");
    c.jump(init);
    c.patch(done, c.here());
    for layer in 0..4 {
        c.emit(&format!("PUSH_I32 {layer}\nPUSH_I32 {layer}\nPUSH_I32 0\nPUSH_I32 0\nHOSTCALL 2\nHOSTCALL 9\nPOP_N 1"));
    }
    c.emit("PUSH_I32 0\nPUSH_I32 180\nHOSTCALL 6\nPOP_N 1\nPUSH_I32 0\nPUSH_I32 0\nPUSH_I32 1\nHOSTCALL 5\nPOP_N 1");
    c.emit("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 167");
    c.float(0.22);
    c.float(0.18);
    c.float(1.0);
    c.emit("HOSTCALL 7\nPOP_N 1\nPUSH_I32 1\nSET_GLOBAL 1");
    c.patch(initialized, c.here());
    c.emit("GET_GLOBAL 0\nPUSH_I32 1\nADD\nSET_GLOBAL 0\nPUSH_I32 0\nSET_GLOBAL 5\nGET_GLOBAL 0");
    c.intrinsic("math.i32", "to_float");
    c.float(0.016666666666666666);
    c.emit("MUL\nSET_LOCAL 2");
    c.emit("GET_GLOBAL 0\nPUSH_I32 128\nMOD\nGET_GLOBAL 0\nPUSH_I32 2\nDIV\nPUSH_I32 152\nMOD\nHOSTCALL 3");
    c.emit("PUSH_I32 0\nSET_LOCAL 0");
    let particle = c.here();
    c.emit("GET_GLOBAL 3\nGET_LOCAL 0");
    c.intrinsic("math.i32", "to_i64");
    c.emit("ARRAY_GET 5\nSET_LOCAL 1");
    c.field(4);
    c.emit("PUSH_I32 1\nSUB\nSET_LOCAL 14");
    c.set_field_local(4, 14);
    c.emit("GET_LOCAL 14\nPUSH_I32 0\nGT");
    let alive = c.branch("JMP_IF_TRUE");
    c.respawn();
    c.patch(alive, c.here());
    for (field, local) in [(0, 4), (1, 5), (2, 6), (3, 7)] {
        c.field(field);
        c.emit(&format!("SET_LOCAL {local}"));
    }
    c.emit("PUSH_I32 0\nSET_LOCAL 3");
    let pass = c.here();
    c.emit("GET_LOCAL 4\nGET_LOCAL 5");
    c.intrinsic("vec2", "length");
    c.float(40.0);
    c.emit("ADD\nSET_LOCAL 8");
    c.emit("GET_LOCAL 5\nGET_LOCAL 4");
    c.float(0.00001);
    c.emit("ADD");
    c.intrinsic("mathf", "atan2");
    c.emit("SET_LOCAL 9");
    c.emit("GET_LOCAL 8");
    c.float(0.018);
    c.emit("MUL\nGET_LOCAL 2\nADD\nSET_LOCAL 10");
    // A softened tangential force, centre attraction and time-varying wave perturbation.
    for (v, radial, tangent, trig, sign) in [(6, 4, 5, "sin", -1.0), (7, 5, 4, "cos", 1.0)] {
        c.emit(&format!("GET_LOCAL {v}\nGET_LOCAL {radial}"));
        c.float(-0.002);
        c.emit("MUL");
        c.emit(&format!("GET_LOCAL {tangent}\nGET_LOCAL 8\nDIV"));
        c.float(sign * 0.45);
        c.emit("MUL\nADD\nGET_LOCAL 10\nGET_LOCAL 9\nADD");
        c.intrinsic("mathf", trig);
        c.float(0.1);
        c.emit("MUL\nADD");
        c.float(1.0 / f64::from(preset.substeps()));
        c.emit("MUL\nADD");
        c.float(0.995);
        c.emit("MUL");
        c.float(-3.5);
        c.float(3.5);
        c.intrinsic("mathf", "clamp");
        c.emit(&format!("SET_LOCAL {v}"));
    }
    c.emit("GET_LOCAL 6\nGET_LOCAL 7\nGET_LOCAL 6\nGET_LOCAL 7");
    c.intrinsic("vec2", "dot");
    c.intrinsic("mathf", "sqrt");
    c.emit("SET_LOCAL 11");
    for (position, velocity, extent) in [(4, 6, 300.0), (5, 7, 142.0)] {
        c.emit(&format!("GET_LOCAL {position}\nGET_LOCAL {velocity}"));
        c.float(PARTICLE_TRAVEL_SCALE / f64::from(preset.substeps()));
        c.emit("MUL\nADD");
        c.float(-extent);
        c.float(extent);
        c.intrinsic("mathf", "clamp");
        c.emit(&format!("SET_LOCAL {position}"));
    }
    c.emit(&format!("GET_GLOBAL 7\nPUSH_I32 1\nADD\nSET_GLOBAL 7\nGET_LOCAL 3\nPUSH_I32 1\nADD\nSET_LOCAL 3\nGET_LOCAL 3\nPUSH_I32 {}\nLT",preset.substeps()));
    let passes_done = c.branch("JMP_IF_FALSE");
    c.jump(pass);
    c.patch(passes_done, c.here());
    for (field, local) in [(0, 4), (1, 5), (2, 6), (3, 7)] {
        c.set_field_local(field, local);
    }
    c.emit("GET_LOCAL 11");
    c.float(0.35);
    c.emit("MUL");
    c.intrinsic("mathf", "to_i32");
    c.emit("PUSH_I32 0\nPUSH_I32 1");
    c.intrinsic("math.i32", "clamp");
    c.field(5);
    c.emit("GET_LOCAL 4");
    c.float(316.0);
    c.emit("ADD");
    c.intrinsic("mathf", "to_i32");
    c.emit("GET_LOCAL 5");
    c.float(176.0);
    c.emit("ADD");
    c.intrinsic("mathf", "to_i32");
    c.emit("PUSH_I32 3\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 3");
    c.submit();
    c.emit(&format!(
        "GET_LOCAL 0\nPUSH_I32 1\nADD\nSET_LOCAL 0\nGET_LOCAL 0\nPUSH_I32 {}\nLT",
        preset.particles()
    ));
    let particles_done = c.branch("JMP_IF_FALSE");
    c.jump(particle);
    c.patch(particles_done, c.here());
    // Eight rings, sixteen markers each, projected onto the native 2D compositor.
    c.emit("PUSH_I32 0\nSET_LOCAL 0");
    let tunnel = c.here();
    c.emit("GET_LOCAL 0\nPUSH_I32 16\nDIV\nSET_LOCAL 14\nGET_LOCAL 0\nPUSH_I32 16\nMOD");
    c.intrinsic("math.i32", "to_float");
    c.float(std::f64::consts::TAU / 16.0);
    c.emit("MUL\nGET_LOCAL 2");
    c.float(0.18);
    c.emit("MUL\nADD\nGET_LOCAL 14");
    c.intrinsic("math.i32", "to_float");
    c.float(0.10);
    c.emit("MUL\nADD\nSET_LOCAL 9");
    c.float(9000.0);
    c.emit("GET_LOCAL 14\nPUSH_I32 40\nMUL\nGET_GLOBAL 0\nPUSH_I32 2\nMUL\nADD\nPUSH_I32 320\nMOD\nPUSH_I32 32\nADD");
    c.intrinsic("math.i32", "to_float");
    c.emit("DIV\nSET_LOCAL 8");
    for (local, trig, scale, center) in [(12, "cos", 1.0, 316.0), (13, "sin", 0.58, 176.0)] {
        c.emit("GET_LOCAL 9");
        c.intrinsic("mathf", trig);
        c.emit("GET_LOCAL 8\nMUL");
        c.float(scale);
        c.emit("MUL");
        c.float(center);
        c.emit("ADD\nGET_LOCAL 2");
        c.float(0.6);
        c.emit("MUL");
        c.intrinsic("mathf", if local == 12 { "sin" } else { "cos" });
        c.float(if local == 12 { 30.0 } else { 18.0 });
        c.emit(&format!("MUL\nADD\nSET_LOCAL {local}"));
    }
    c.emit("PUSH_I32 2\nGET_LOCAL 14\nPUSH_I32 16\nADD\nGET_LOCAL 12");
    c.intrinsic("mathf", "to_i32");
    c.emit("GET_LOCAL 13");
    c.intrinsic("mathf", "to_i32");
    c.emit("PUSH_I32 2\nPUSH_I32 0\nPUSH_BOOL 0\nPUSH_BOOL 0\nPUSH_I32 1");
    c.submit();
    c.emit("GET_LOCAL 0\nPUSH_I32 1\nADD\nSET_LOCAL 0\nGET_LOCAL 0\nPUSH_I32 128\nLT");
    let tunnel_done = c.branch("JMP_IF_FALSE");
    c.jump(tunnel);
    c.patch(tunnel_done, c.here());
    // Opaque title/footer bands keep stars and particles from obscuring the text.
    c.emit("PUSH_I32 0\nPUSH_I32 0\nPUSH_I32 640\nPUSH_I32 40\nPUSH_I64 50795263\nHOSTCALL 8");
    c.emit("PUSH_I32 0\nPUSH_I32 312\nPUSH_I32 640\nPUSH_I32 48\nPUSH_I64 50795263\nHOSTCALL 8");
    for (i, y, color) in
        [(0, 14, 0xd4f4ffffu32), (1, 30, 0x729dbbff), (2, 320, 0x9de9d7ff), (3, 336, 0x729dbbff)]
    {
        c.emit(&format!("PUSH_I32 16\nPUSH_I32 {y}\nPUSH_CONST {i}\nPUSH_I64 {color}\nHOSTCALL 0"));
    }
    c.emit("GET_GLOBAL 5\nPUSH_I32 0\nNEQ");
    let no_errors = c.branch("JMP_IF_FALSE");
    c.emit("PUSH_I32 3\nPUSH_CONST 4\nHOSTCALL 1");
    c.patch(no_errors, c.here());
    c.emit("GET_GLOBAL 0\nPUSH_I32 60\nMOD\nPUSH_I32 0\nEQ");
    let no_log = c.branch("JMP_IF_FALSE");
    c.emit("PUSH_I32 2\nPUSH_CONST 2\nHOSTCALL 1");
    c.patch(no_log, c.here());
    c.emit("RET");
    let types = [BuiltinId::INT32, BuiltinId::INT64, BuiltinId::FLOAT, BuiltinId::RANDOM]
        .into_iter()
        .map(|b| TypeDecl { name: None, kind: TypeKind::Builtin(b) })
        .chain([
            TypeDecl {
                name: Some("Particle".into()),
                kind: TypeKind::Struct(
                    [2, 2, 2, 2, 0, 0]
                        .into_iter()
                        .map(|t| NamedType { type_id: TypeId(t), name: None })
                        .collect(),
                ),
            },
            TypeDecl { name: None, kind: TypeKind::Array(TypeId(4)) },
        ])
        .collect();
    let mut budget = LoadBudget::new(Default::default());
    let registry = Registry::resolve(
        RegistryDeclarations {
            types,
            functions: vec![FunctionDecl {
                code_len: c.0.len() as u32,
                local_slots: 16,
                max_stack_slots: 32,
                ..Default::default()
            }],
            implementations: vec![],
        },
        c.0.len(),
        &mut budget,
    )
    .expect("demo registry");
    let constants = vec![
        "PROMETEU // VORTEX FIELD".into(),
        "MATH + RANDOM + GUEST STATE + COMPOSER".into(),
        format!(
            "{} // {} PARTICLES x {} PASSES",
            preset.name().to_uppercase(),
            preset.particles(),
            preset.substeps()
        ),
        format!("STORM EAGLE // MUSIC A // SEED {seed}"),
        "DEMO: COMPOSER SUBMISSION FAILED".into(),
    ]
    .into_iter()
    .map(ConstantPoolEntry::String)
    .collect::<Vec<_>>();
    let syscalls = [
        ("gfx2d", "draw_text", 4, 0),
        ("log", "write", 2, 0),
        ("composer", "reserve_tilemap", 4, 1),
        ("composer", "set_camera", 2, 0),
        ("composer", "emit_screen_sprite", 9, 1),
        ("music", "play", 3, 1),
        ("music", "set_volume", 2, 1),
        ("audio", "set_effect", 6, 1),
        ("gfx2d", "fill_rect", 5, 0),
        ("composer", "enable_tilemap", 1, 1),
    ]
    .into_iter()
    .map(|(module, name, arg_slots, ret_slots)| SyscallDecl {
        module: module.into(),
        name: name.into(),
        version: 1,
        arg_slots,
        ret_slots,
    })
    .collect::<Vec<_>>();
    let debug = DebugInfo { pc_to_span: vec![], function_names: vec![(0, "main".into())] };
    PbxModule {
        registry: &registry,
        constants: &constants,
        code: &c.0,
        debug: Some(&debug),
        exports: &[Export { symbol: "main".into(), func_idx: 0 }],
        syscalls: &syscalls,
    }
    .serialize(&mut budget)
    .expect("demo PBX")
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::syscalls::caps;
    use prometeu_vm::ValidatedProgramImage;

    #[test]
    fn every_preset_emits_a_program_accepted_by_the_vm_loader() {
        for preset in [Preset::Light, Preset::Normal, Preset::Heavy] {
            for seed in [DEFAULT_SEED, i64::MIN, i64::MAX] {
                let bytes = program(preset, seed);
                ValidatedProgramImage::load(
                    &bytes,
                    &mut LoadBudget::new(Default::default()),
                    caps::ALL,
                )
                .expect("generated demo must satisfy the runtime bytecode contract");
            }
        }
    }

    #[test]
    fn generation_is_reproducible_and_preserves_preset_and_seed_selection() {
        let bytes = program(Preset::Normal, DEFAULT_SEED);
        assert_eq!(bytes, program(Preset::Normal, DEFAULT_SEED));
        assert_ne!(bytes, program(Preset::Normal, DEFAULT_SEED + 1));
        assert_ne!(bytes, program(Preset::Light, DEFAULT_SEED));
        assert_ne!(bytes, program(Preset::Heavy, DEFAULT_SEED));
    }

    #[test]
    fn preset_names_round_trip_and_unknown_names_are_rejected() {
        for preset in [Preset::Light, Preset::Normal, Preset::Heavy] {
            assert_eq!(Preset::parse(preset.name()), Some(preset));
        }
        for invalid in ["", "unknown", "Normal", " heavy "] {
            assert_eq!(Preset::parse(invalid), None);
        }
    }
}
