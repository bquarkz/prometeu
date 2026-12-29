#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum ComposerOpStatus {
    Ok = 0,
    TilemapBankUnavailable = 1,
    ArgRangeInvalid = 2,
    BankInvalid = 3,
    LayerInvalid = 4,
    SpriteOverflow = 5,
    HudBankMismatch = 6,
    HudOverflow = 7,
    CandidateOverflow = 8,
    TilemapLayerOccupied = 9,
    TilemapBindingInvalid = 10,
    TilemapBindingExhausted = 11,
}
