#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TaskState {
    Foreground,
    Background,
    Suspended,
    Closed,
    Crashed,
}
