use crate::windows::WindowOwner;
use prometeu_hal::color::Color;
use prometeu_hal::primitives::Rect;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct WindowId(pub u32);

#[derive(Debug, Clone)]
pub struct Window {
    pub id: WindowId,
    pub owner: WindowOwner,
    pub viewport: Rect,
    pub has_focus: bool,
    pub title: String,
    pub color: Color,
}
