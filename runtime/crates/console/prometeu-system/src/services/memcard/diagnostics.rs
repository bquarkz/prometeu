//! Read-only native observations. These do not consume the guest request entry.
use super::{
    image::Error,
    session::{Mode, RequestResult},
};
use prometeu_hal::title_identity::AppId;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RequestDiagnostics {
    pub result: RequestResult,
    pub storage_error: Option<Error>,
    pub slot: Option<usize>,
    pub operation: &'static str,
    pub retained: bool,
    pub io_active: bool,
    pub deferred: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SessionDiagnostics {
    pub app_id: Option<AppId>,
    pub card_id: Option<[u8; 16]>,
    pub epoch: u64,
    pub mode: Option<Mode>,
    pub health: (bool, bool, bool),
    pub dirty_slots: Vec<usize>,
    pub request: Option<RequestDiagnostics>,
    pub io_active: bool,
    pub removal_pending: bool,
    pub reconciliation_required: bool,
    pub restart_required: bool,
}
