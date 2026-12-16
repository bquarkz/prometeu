use anyhow::Result;
use prometeu_hal::asset::{AssetCodec, AssetEntry, AssetId, BankType};

pub const ASSET_ID: AssetId = 201;
const MUSIC: &[u8] = include_bytes!("../music/storm-eagle.mbnk");
const METRICS: &str = include_str!("../music/bank-metrics.json");

/// Only the asset entry; AudioBankPacker owns MusicBank serialization and codecs.
pub fn asset(offset: u64) -> Result<(AssetEntry, &'static [u8])> {
    let metrics: serde_json::Value = serde_json::from_str(METRICS)?;
    let entry = AssetEntry {
        asset_id: ASSET_ID,
        asset_name: "storm_eagle".into(),
        bank_type: BankType::MUSIC,
        offset,
        size: MUSIC.len() as u64,
        decoded_size: metrics["decoded_size"].as_u64().expect("packer decoded_size"),
        codec: AssetCodec::None,
        metadata: serde_json::json!({"version": 1}),
    };
    Ok((entry, MUSIC))
}
