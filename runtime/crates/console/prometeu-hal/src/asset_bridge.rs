use crate::asset::{
    AssetBacklogInfo, AssetBacklogPosition, AssetEntry, AssetId, AssetLeaseId, AssetLoadError,
    AssetOpStatus, AssetTargetStatus, BankTelemetry, BankType, HandleId, LoadStatus, PreloadEntry,
    SlotRef, SlotStats,
};
use crate::cartridge::AssetsPayloadSource;

pub trait AssetBridge {
    fn unload_audio(&self, _music: bool, _slot: usize) -> AssetOpStatus {
        AssetOpStatus::InvalidState
    }
    /// Bind before cartridge preload/loading. Hosts supporting memcard must use
    /// this same lane for assets; an unsupported bridge refuses the fast profile.
    fn bind_background_work(
        &mut self,
        _lane: std::sync::Arc<dyn crate::background_work::BackgroundWork>,
    ) -> bool {
        false
    }

    fn initialize_for_cartridge(
        &self,
        assets: Vec<AssetEntry>,
        preload: Vec<PreloadEntry>,
        assets_data: AssetsPayloadSource,
    );
    /// Admission waits until all preloads are installed. Failure blocks guest boot.
    fn preloads_ready(&self) -> Result<bool, AssetLoadError> {
        Ok(true)
    }
    fn load(&self, asset_id: AssetId, slot_index: usize) -> Result<HandleId, AssetLoadError>;
    fn acquire(&self, _asset_id: AssetId, _slot: usize) -> Result<AssetLeaseId, AssetLoadError> {
        Err(AssetLoadError::BackendError)
    }
    fn lease_status(&self, _lease: AssetLeaseId) -> AssetBacklogPosition {
        AssetBacklogPosition {
            status: AssetOpStatus::InvalidState,
            state: LoadStatus::BackendUnavailable,
            position: 0,
            progress: 0,
        }
    }
    fn lease_commit(&self, _lease: AssetLeaseId) -> AssetOpStatus {
        AssetOpStatus::InvalidState
    }
    fn release_lease(&self, _lease: AssetLeaseId) -> AssetOpStatus {
        AssetOpStatus::InvalidState
    }
    fn status(&self, handle: HandleId) -> LoadStatus;
    fn commit(&self, handle: HandleId) -> AssetOpStatus;
    fn cancel(&self, handle: HandleId) -> AssetOpStatus;
    fn backlog_info(&self) -> AssetBacklogInfo;
    fn backlog_position(&self, handle: HandleId) -> AssetBacklogPosition;
    fn backlog_move(&self, handle: HandleId, new_position: usize) -> AssetOpStatus;
    fn backlog_promote(&self, handle: HandleId) -> AssetOpStatus;
    fn backlog_demote(&self, handle: HandleId) -> AssetOpStatus;
    fn target_status(&self, bank_type: BankType, slot: usize) -> AssetTargetStatus;
    fn apply_commits(&self);
    fn bank_telemetry(&self) -> Vec<BankTelemetry>;
    fn slot_info(&self, slot: SlotRef) -> SlotStats;
    fn shutdown(&self);
}
