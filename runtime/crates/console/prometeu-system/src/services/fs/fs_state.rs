use crate::fs::FsError;

#[derive(Debug, Clone, PartialEq)]
pub enum FsState {
    Unmounted,
    Mounted,
    Error(FsError),
}
