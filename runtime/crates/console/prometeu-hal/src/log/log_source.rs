use crate::title_identity::AppId;
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LogSource {
    Pos,
    Hub,
    Vm,
    Fs,
    App { app_id: AppId },
}

impl LogSource {
    pub fn wire(self) -> (&'static str, Option<AppId>) {
        match self {
            Self::Pos => ("pos", None),
            Self::Hub => ("hub", None),
            Self::Vm => ("vm", None),
            Self::Fs => ("fs", None),
            Self::App { app_id } => ("app", Some(app_id)),
        }
    }
}
