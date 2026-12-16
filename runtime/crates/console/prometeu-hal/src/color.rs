/// Represents a canonical RGBA8888 color in RGBA channel order.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Color(pub u32);

impl Color {
    pub const BLACK: Self = Self::rgb(0, 0, 0);
    pub const WHITE: Self = Self::rgb(255, 255, 255);
    pub const RED: Self = Self::rgb(255, 0, 0);
    pub const GREEN: Self = Self::rgb(0, 255, 0);
    pub const BLUE: Self = Self::rgb(0, 0, 255);
    pub const YELLOW: Self = Self::rgb(255, 255, 0);
    pub const ORANGE: Self = Self::rgb(255, 128, 0);
    pub const INDIGO: Self = Self::rgb(75, 0, 130);
    pub const GRAY: Self = Self::rgb(128, 128, 128);
    pub const CYAN: Self = Self::rgb(0, 255, 255);
    pub const MAGENTA: Self = Self::rgb(255, 0, 255);
    pub const TRANSPARENT: Self = Self::rgba(0, 0, 0, 0);
    #[deprecated(note = "Use RGBA alpha transparency; COLOR_KEY is temporary migration residue.")]
    pub const COLOR_KEY: Self = Self::TRANSPARENT;

    /// Extracts RGBA8888 channels from canonical RGBA raw order.
    #[inline(always)]
    pub const fn unpack_to_native(px: u32) -> (u8, u8, u8, u8) {
        let r = ((px >> 24) & 0xFF) as u8;
        let g = ((px >> 16) & 0xFF) as u8;
        let b = ((px >> 8) & 0xFF) as u8;
        let a = (px & 0xFF) as u8;
        (r, g, b, a)
    }

    /// Packs RGBA8888 channels into canonical RGBA raw order.
    #[inline(always)]
    pub const fn pack_from_native(r: u8, g: u8, b: u8, a: u8) -> u32 {
        ((r as u32) << 24) | ((g as u32) << 16) | ((b as u32) << 8) | a as u32
    }

    /// Creates an opaque RGBA8888 color from 8-bit RGB components.
    pub const fn rgb(r: u8, g: u8, b: u8) -> Self {
        Self::rgba(r, g, b, 255)
    }

    pub const fn rgba(r: u8, g: u8, b: u8, a: u8) -> Self {
        Self(Self::pack_from_native(r, g, b, a))
    }

    pub const fn gray_scale(c: u8) -> Self {
        Self::rgb(c, c, c)
    }

    pub const fn from_raw(raw: u32) -> Self {
        Self(raw)
    }

    pub const fn raw(self) -> u32 {
        self.0
    }

    pub const fn hex(self) -> i32 {
        let (r, g, b, _) = Self::unpack_to_native(self.0);
        let hex = (r as u32) << 16 | (g as u32) << 8 | b as u32;
        hex as i32
    }

    pub const fn alpha(self) -> u8 {
        (self.0 & 0xFF) as u8
    }
}
