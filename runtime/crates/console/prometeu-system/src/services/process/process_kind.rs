#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProcessKind {
    /// VM-backed fullscreen game cartridge.
    VmGame,

    /// VM-backed app hosted by the Prometeu Shell.
    VmShell,

    /// Native Rust app/component hosted by the Prometeu Shell.
    NativeShell,
}
