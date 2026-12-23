mod aabb;
mod capsule;
mod circle;
mod polygon;
mod segment;
mod shape;

use prometeu_math::Vec2;

pub use aabb::Aabb;
pub use capsule::{HCapsule, VCapsule};
pub use circle::Circle;
pub use polygon::{Convex, ConvexPolygon, MAX_POLYGON_VERTICES, Polygon, Triangle};
pub use segment::Segment;

pub use shape::Shape;

pub trait Geometry: Sized {
    fn bounds(&self) -> Aabb;

    fn translated(&self, delta: Vec2) -> Self;

    fn swept_bounds(&self, delta: Vec2) -> Aabb {
        self.bounds().swept_bounds(delta)
    }
}
