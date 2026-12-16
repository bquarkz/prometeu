use crate::color::Color;
use crate::sprite::Sprite;
use crate::tilemap_viewport_cache::TilemapViewportCache;
use crate::tilemap_viewport_resolver::ResolverUpdate;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BlendMode {
    None,
    Half,
    HalfPlus,
    HalfMinus,
    Full,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum GfxOpStatus {
    Ok = 0,
    AssetNotFound = 1,
    InvalidSpriteIndex = 2,
    ArgRangeInvalid = 3,
    BankInvalid = 4,
}

pub trait GfxBridge {
    fn size(&self) -> (usize, usize);
    fn front_buffer(&self) -> &[u32];
    fn clear(&mut self, color: Color);
    fn fill_rect_blend(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color, mode: BlendMode);
    fn fill_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color);
    fn draw_pixel(&mut self, x: i32, y: i32, color: Color);
    fn draw_line(&mut self, x0: i32, y0: i32, x1: i32, y1: i32, color: Color);
    fn draw_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color);
    fn draw_circle_points(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color);
    fn fill_circle(&mut self, xc: i32, yc: i32, r: i32, color: Color);
    fn draw_circle_lines(&mut self, xc: i32, yc: i32, x: i32, y: i32, color: Color);
    fn draw_disc(&mut self, x: i32, y: i32, r: i32, border_color: Color, fill_color: Color);
    fn draw_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: Color);
    fn draw_square(
        &mut self,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
        border_color: Color,
        fill_color: Color,
    );
    fn draw_horizontal_line(&mut self, x0: i32, x1: i32, y: i32, color: Color);
    fn draw_vertical_line(&mut self, x: i32, y0: i32, y1: i32, color: Color);
    fn present(&mut self);
    /// Render the canonical game frame with no bound tilemap.
    ///
    /// Deferred `gfx.*` overlay/debug primitives are intentionally outside this
    /// contract and are drained by a separate final overlay stage.
    fn render_without_tilemap_bank_frame(&mut self);
    /// Render the canonical tilemap-backed game frame from cache/resolver state.
    ///
    /// Deferred `gfx.*` overlay/debug primitives are intentionally outside this
    /// contract and are drained by a separate final overlay stage.
    fn render_from_tilemap_cache(
        &mut self,
        cache: &TilemapViewportCache,
        update: &ResolverUpdate,
        resolved_glyph_slots: &[usize; 4],
    );
    fn load_frame_sprites(&mut self, sprites: &[Sprite]);
    /// Submit text into the `gfx.*` primitive path.
    ///
    /// Under the accepted runtime contract this is not the canonical game
    /// composition path; it belongs to the deferred final overlay/debug family.
    fn draw_text(&mut self, x: i32, y: i32, text: &str, color: Color);
    fn draw_char(&mut self, x: i32, y: i32, c: char, color: Color);

    fn sprite(&self, index: usize) -> &Sprite;
    fn sprite_mut(&mut self, index: usize) -> &mut Sprite;
}
