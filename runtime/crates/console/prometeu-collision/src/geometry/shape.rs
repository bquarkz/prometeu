use super::{Aabb, Circle, ConvexPolygon, Geometry, HCapsule, Segment, Triangle, VCapsule};
use prometeu_math::Vec2;

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Shape {
    Aabb(Aabb),
    VCapsule(VCapsule),
    HCapsule(HCapsule),
    Circle(Circle),
    Segment(Segment),
    Triangle(Triangle),
    ConvexPolygon(ConvexPolygon),
}

impl Geometry for Shape {
    fn bounds(&self) -> Aabb {
        match self {
            Self::Aabb(shape) => *shape,
            Self::VCapsule(shape) => shape.bounds(),
            Self::HCapsule(shape) => shape.bounds(),
            Self::Circle(shape) => shape.bounds(),
            Self::Segment(shape) => shape.bounds(),
            Self::Triangle(shape) => shape.bounds(),
            Self::ConvexPolygon(shape) => shape.bounds(),
        }
    }

    fn translated(&self, delta: Vec2) -> Self {
        match self {
            Self::Aabb(shape) => Self::Aabb(shape.translated(delta)),
            Self::VCapsule(shape) => Self::VCapsule(shape.translated(delta)),
            Self::HCapsule(shape) => Self::HCapsule(shape.translated(delta)),
            Self::Circle(shape) => Self::Circle(shape.translated(delta)),
            Self::Segment(shape) => Self::Segment(shape.translated(delta)),
            Self::Triangle(shape) => Self::Triangle(shape.translated(delta)),
            Self::ConvexPolygon(shape) => Self::ConvexPolygon(shape.translated(delta)),
        }
    }
}

impl From<Aabb> for Shape {
    fn from(value: Aabb) -> Self {
        Self::Aabb(value)
    }
}

impl From<VCapsule> for Shape {
    fn from(value: VCapsule) -> Self {
        Self::VCapsule(value)
    }
}

impl From<HCapsule> for Shape {
    fn from(value: HCapsule) -> Self {
        Self::HCapsule(value)
    }
}

impl From<Circle> for Shape {
    fn from(value: Circle) -> Self {
        Self::Circle(value)
    }
}

impl From<Segment> for Shape {
    fn from(value: Segment) -> Self {
        Self::Segment(value)
    }
}

impl From<Triangle> for Shape {
    fn from(value: Triangle) -> Self {
        Self::Triangle(value)
    }
}

impl From<ConvexPolygon> for Shape {
    fn from(value: ConvexPolygon) -> Self {
        Self::ConvexPolygon(value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn aabb() -> Aabb {
        Aabb::new(Vec2::new(-5.0, -10.0), Vec2::new(15.0, 20.0))
    }

    fn v_capsule() -> VCapsule {
        VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0)
    }

    fn h_capsule() -> HCapsule {
        HCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0)
    }

    fn circle() -> Circle {
        Circle::new(Vec2::new(10.0, 20.0), 5.0)
    }

    fn segment() -> Segment {
        Segment::new(Vec2::new(-5.0, 10.0), Vec2::new(20.0, -10.0))
    }

    fn triangle() -> Triangle {
        Triangle::new(Vec2::new(-10.0, 10.0), Vec2::new(20.0, -5.0), Vec2::new(20.0, 10.0))
    }

    fn convex_polygon() -> ConvexPolygon {
        ConvexPolygon::new(&[
            Vec2::new(-5.0, -10.0),
            Vec2::new(15.0, -10.0),
            Vec2::new(20.0, 5.0),
            Vec2::new(5.0, 20.0),
            Vec2::new(-5.0, 10.0),
        ])
    }

    fn shapes() -> [Shape; 7] {
        [
            aabb().into(),
            v_capsule().into(),
            h_capsule().into(),
            circle().into(),
            segment().into(),
            triangle().into(),
            convex_polygon().into(),
        ]
    }

    fn assert_conversion<G>(geometry: G, expected: Shape)
    where
        G: Into<Shape>,
    {
        assert_eq!(geometry.into(), expected);
    }

    #[test]
    fn conversions() {
        assert_conversion(aabb(), Shape::Aabb(aabb()));
        assert_conversion(v_capsule(), Shape::VCapsule(v_capsule()));
        assert_conversion(h_capsule(), Shape::HCapsule(h_capsule()));
        assert_conversion(circle(), Shape::Circle(circle()));
        assert_conversion(segment(), Shape::Segment(segment()));
        assert_conversion(triangle(), Shape::Triangle(triangle()));
        assert_conversion(convex_polygon(), Shape::ConvexPolygon(convex_polygon()));
    }

    #[test]
    fn bounds() {
        let expected = [
            // Aabb
            Aabb::new(Vec2::new(-5.0, -10.0), Vec2::new(15.0, 20.0)),
            // VCapsule
            Aabb::new(Vec2::new(5.0, 0.0), Vec2::new(15.0, 40.0)),
            // HCapsule
            Aabb::new(Vec2::new(-10.0, 15.0), Vec2::new(30.0, 25.0)),
            // Circle
            Aabb::new(Vec2::new(5.0, 15.0), Vec2::new(15.0, 25.0)),
            // Segment
            Aabb::new(Vec2::new(-5.0, -10.0), Vec2::new(20.0, 10.0)),
            // Triangle
            Aabb::new(Vec2::new(-10.0, -5.0), Vec2::new(20.0, 10.0)),
            // ConvexPolygon
            Aabb::new(Vec2::new(-5.0, -10.0), Vec2::new(20.0, 20.0)),
        ];

        let shapes = shapes();

        assert_eq!(shapes.len(), expected.len());

        for (shape, expected) in shapes.into_iter().zip(expected) {
            assert_eq!(shape.bounds(), expected, "Invalid bounds for {shape:?}",);
        }
    }

    #[test]
    fn translation_preserves_variant() {
        let delta = Vec2::new(5.0, -10.0);

        for shape in shapes() {
            let translated = shape.translated(delta);

            assert_eq!(
                std::mem::discriminant(&shape),
                std::mem::discriminant(&translated),
                "Translation changed variant: {shape:?}",
            );
        }
    }

    #[test]
    fn translation_moves_geometry() {
        let delta = Vec2::new(5.0, -10.0);

        for shape in shapes() {
            let expected: Shape = match shape {
                Shape::Aabb(value) => value.translated(delta).into(),
                Shape::VCapsule(value) => value.translated(delta).into(),
                Shape::HCapsule(value) => value.translated(delta).into(),
                Shape::Circle(value) => value.translated(delta).into(),
                Shape::Segment(value) => value.translated(delta).into(),
                Shape::Triangle(value) => value.translated(delta).into(),
                Shape::ConvexPolygon(value) => value.translated(delta).into(),
            };

            assert_eq!(shape.translated(delta), expected, "Invalid translation for {shape:?}",);
        }
    }

    #[test]
    fn translation_moves_bounds() {
        let deltas = [
            Vec2::new(20.0, 0.0),
            Vec2::new(-20.0, 0.0),
            Vec2::new(0.0, 20.0),
            Vec2::new(0.0, -20.0),
            Vec2::new(10.0, -15.0),
        ];

        for shape in shapes() {
            for delta in deltas {
                assert_eq!(
                    shape.translated(delta).bounds(),
                    shape.bounds().translated(delta),
                    "Shape: {shape:?}, delta: {delta:?}",
                );
            }
        }
    }

    #[test]
    fn translation_preserves_size() {
        let delta = Vec2::new(-20.0, 30.0);

        for shape in shapes() {
            assert_eq!(
                shape.translated(delta).bounds().size(),
                shape.bounds().size(),
                "Translation changed size: {shape:?}",
            );
        }
    }

    #[test]
    fn zero_translation_preserves_shape() {
        for shape in shapes() {
            assert_eq!(shape.translated(Vec2::ZERO), shape,);
        }
    }

    #[test]
    fn translation_is_reversible() {
        let delta = Vec2::new(20.0, -10.0);
        let inverse = delta * -1.0;

        for shape in shapes() {
            assert_eq!(shape.translated(delta).translated(inverse), shape,);
        }
    }

    #[test]
    fn translations_are_composable() {
        let first = Vec2::new(10.0, -5.0);
        let second = Vec2::new(-20.0, 15.0);

        for shape in shapes() {
            assert_eq!(
                shape.translated(first).translated(second),
                shape.translated(first + second),
            );
        }
    }

    #[test]
    fn swept_bounds() {
        let deltas = [
            Vec2::ZERO,
            Vec2::new(20.0, 0.0),
            Vec2::new(-20.0, 0.0),
            Vec2::new(0.0, 20.0),
            Vec2::new(0.0, -20.0),
            Vec2::new(20.0, -10.0),
            Vec2::new(-20.0, 10.0),
        ];

        for shape in shapes() {
            for delta in deltas {
                let expected = shape.bounds().union(&shape.translated(delta).bounds());

                assert_eq!(
                    shape.swept_bounds(delta),
                    expected,
                    "Shape: {shape:?}, delta: {delta:?}",
                );
            }
        }
    }

    #[test]
    fn swept_bounds_contains_entire_motion() {
        let delta = Vec2::new(20.0, -15.0);

        for shape in shapes() {
            let swept = shape.swept_bounds(delta);

            for step in 0..=20 {
                let t = f64::from(step) / 20.0;
                let current = shape.translated(delta * t).bounds();

                assert!(swept.contains(current.min()), "Missing min: {shape:?}, t: {t}",);

                assert!(swept.contains(current.max()), "Missing max: {shape:?}, t: {t}",);
            }
        }
    }

    #[test]
    fn zero_motion_preserves_bounds() {
        for shape in shapes() {
            assert_eq!(shape.swept_bounds(Vec2::ZERO), shape.bounds(),);
        }
    }

    #[test]
    fn translation_preserves_original() {
        let delta = Vec2::new(10.0, -20.0);

        for shape in shapes() {
            let original = shape;
            let translated = shape.translated(delta);

            assert_eq!(shape, original);
            assert_ne!(translated, original);
        }
    }
}
