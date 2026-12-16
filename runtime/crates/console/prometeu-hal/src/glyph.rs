use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize)]
pub struct Glyph {
    pub glyph_id: u16,
    pub palette_id: u8,
}
