use std::fmt;

#[derive(Debug, Clone, PartialEq)]
pub enum FsError {
    NotFound,
    AlreadyExists,
    PermissionDenied,
    InvalidPath(String),
    NotMounted,
    IOError(String),
    Other(String),
}

impl fmt::Display for FsError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            FsError::NotFound => write!(f, "File or directory not found"),
            FsError::AlreadyExists => write!(f, "Already exists"),
            FsError::PermissionDenied => write!(f, "Permission denied"),
            FsError::InvalidPath(s) => write!(f, "Invalid path: {}", s),
            FsError::NotMounted => write!(f, "Filesystem not mounted"),
            FsError::IOError(s) => write!(f, "IO Error: {}", s),
            FsError::Other(s) => write!(f, "Error: {}", s),
        }
    }
}
