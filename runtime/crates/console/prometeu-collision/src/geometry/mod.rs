mod aabb;
mod capsule;
mod circle;
mod polygon;
mod segment;
mod shape;

use prometeu_math::{Vec2, numeric::Result};

pub use aabb::Aabb;
pub use capsule::{HCapsule, VCapsule};
pub use circle::Circle;
pub use polygon::{Convex, ConvexPolygon, MAX_POLYGON_VERTICES, Polygon, Triangle};
pub use segment::Segment;

pub use shape::Shape;

/// Geometry queries and transformations. Direct methods may produce non-finite
/// coordinates for extreme inputs; `checked_*` methods report numerical errors.
pub trait Geometry: Sized {
    fn bounds(&self) -> Aabb;
    fn translated(&self, delta: Vec2) -> Self;
    fn swept_bounds(&self, delta: Vec2) -> Aabb {
        self.bounds().swept_bounds(delta)
    }

    fn checked_bounds(&self) -> Result<Aabb>;

    fn checked_translated(&self, delta: Vec2) -> Result<Self>;

    fn checked_swept_bounds(&self, delta: Vec2) -> Result<Aabb> {
        self.checked_bounds()?.checked_swept_bounds(delta)
    }
}
