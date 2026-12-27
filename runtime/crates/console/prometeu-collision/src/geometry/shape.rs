use super::{Aabb, Circle, ConvexPolygon, Geometry, HCapsule, Segment, Triangle, VCapsule};
use prometeu_math::{Vec2, numeric::Result};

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
            Self::Aabb(s) => *s,
            Self::VCapsule(s) => s.bounds(),
            Self::HCapsule(s) => s.bounds(),
            Self::Circle(s) => s.bounds(),
            Self::Segment(s) => s.bounds(),
            Self::Triangle(s) => s.bounds(),
            Self::ConvexPolygon(s) => s.bounds(),
        }
    }
    fn translated(&self, delta: Vec2) -> Self {
        match self {
            Self::Aabb(s) => Self::Aabb(s.translated(delta)),
            Self::VCapsule(s) => Self::VCapsule(s.translated(delta)),
            Self::HCapsule(s) => Self::HCapsule(s.translated(delta)),
            Self::Circle(s) => Self::Circle(s.translated(delta)),
            Self::Segment(s) => Self::Segment(s.translated(delta)),
            Self::Triangle(s) => Self::Triangle(s.translated(delta)),
            Self::ConvexPolygon(s) => Self::ConvexPolygon(s.translated(delta)),
        }
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        match self {
            Self::Aabb(shape) => {
                shape.validate()?;
                Ok(*shape)
            }
            Self::VCapsule(shape) => shape.checked_bounds(),
            Self::HCapsule(shape) => shape.checked_bounds(),
            Self::Circle(shape) => shape.checked_bounds(),
            Self::Segment(shape) => shape.checked_bounds(),
            Self::Triangle(shape) => shape.checked_bounds(),
            Self::ConvexPolygon(shape) => shape.checked_bounds(),
        }
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        Ok(match self {
            Self::Aabb(shape) => Self::Aabb(shape.checked_translated(delta)?),
            Self::VCapsule(shape) => Self::VCapsule(shape.checked_translated(delta)?),
            Self::HCapsule(shape) => Self::HCapsule(shape.checked_translated(delta)?),
            Self::Circle(shape) => Self::Circle(shape.checked_translated(delta)?),
            Self::Segment(shape) => Self::Segment(shape.checked_translated(delta)?),
            Self::Triangle(shape) => Self::Triangle(shape.checked_translated(delta)?),
            Self::ConvexPolygon(shape) => Self::ConvexPolygon(shape.checked_translated(delta)?),
        })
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
        Triangle::new(Vec2::new(-10.0, 10.0), Vec2::new(20.0, -5.0), Vec2::new(20.0, 10.0)).unwrap()
    }

    fn convex_polygon() -> ConvexPolygon {
        ConvexPolygon::new(&[
            Vec2::new(-5.0, -10.0),
            Vec2::new(15.0, -10.0),
            Vec2::new(20.0, 5.0),
            Vec2::new(5.0, 20.0),
            Vec2::new(-5.0, 10.0),
        ])
        .unwrap()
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
    fn direct_and_checked_geometry_agree_on_finite_inputs() {
        let delta = Vec2::new(4.0, -2.0);
        for shape in shapes() {
            assert_eq!(shape.bounds(), shape.checked_bounds().unwrap());
            assert_eq!(shape.translated(delta), shape.checked_translated(delta).unwrap());
            assert_eq!(shape.swept_bounds(delta), shape.checked_swept_bounds(delta).unwrap());
        }
    }

    #[test]
    fn checked_bounds_reject_nonfinite_direct_aabb() {
        let bounds = Aabb::from_position_size(Vec2::new(f64::MAX, 0.0), Vec2::new(f64::MAX, 0.0));
        let shape = Shape::Aabb(bounds);
        assert_eq!(
            shape.checked_bounds().unwrap_err().kind,
            prometeu_math::numeric::NumericErrorKind::NonFinite
        );
        assert!(shape.checked_swept_bounds(Vec2::ZERO).is_err());
        assert_eq!(Shape::Aabb(aabb()).checked_bounds(), Ok(aabb()));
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
            assert_eq!(shape.checked_bounds().unwrap(), expected, "Invalid bounds for {shape:?}",);
        }
    }

    #[test]
    fn translation_preserves_variant() {
        let delta = Vec2::new(5.0, -10.0);

        for shape in shapes() {
            let translated = shape.checked_translated(delta).unwrap();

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
                Shape::Aabb(value) => value.checked_translated(delta).unwrap().into(),
                Shape::VCapsule(value) => value.checked_translated(delta).unwrap().into(),
                Shape::HCapsule(value) => value.checked_translated(delta).unwrap().into(),
                Shape::Circle(value) => value.checked_translated(delta).unwrap().into(),
                Shape::Segment(value) => value.checked_translated(delta).unwrap().into(),
                Shape::Triangle(value) => value.checked_translated(delta).unwrap().into(),
                Shape::ConvexPolygon(value) => value.checked_translated(delta).unwrap().into(),
            };

            assert_eq!(
                shape.checked_translated(delta).unwrap(),
                expected,
                "Invalid translation for {shape:?}",
            );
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
                    shape.checked_translated(delta).unwrap().checked_bounds().unwrap(),
                    shape.checked_bounds().unwrap().checked_translated(delta).unwrap(),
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
                shape
                    .checked_translated(delta)
                    .unwrap()
                    .checked_bounds()
                    .unwrap()
                    .checked_size()
                    .unwrap(),
                shape.checked_bounds().unwrap().checked_size().unwrap(),
                "Translation changed size: {shape:?}",
            );
        }
    }

    #[test]
    fn zero_translation_preserves_shape() {
        for shape in shapes() {
            assert_eq!(shape.checked_translated(Vec2::ZERO).unwrap(), shape,);
        }
    }

    #[test]
    fn translation_is_reversible() {
        let delta = Vec2::new(20.0, -10.0);
        let inverse = delta.checked_scale(-1.0).unwrap();

        for shape in shapes() {
            assert_eq!(
                shape.checked_translated(delta).unwrap().checked_translated(inverse).unwrap(),
                shape,
            );
        }
    }

    #[test]
    fn translations_are_composable() {
        let first = Vec2::new(10.0, -5.0);
        let second = Vec2::new(-20.0, 15.0);

        for shape in shapes() {
            assert_eq!(
                shape.checked_translated(first).unwrap().checked_translated(second).unwrap(),
                shape.checked_translated(first.checked_add(second).unwrap()).unwrap(),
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
                let expected = shape
                    .checked_bounds()
                    .unwrap()
                    .union(&shape.checked_translated(delta).unwrap().checked_bounds().unwrap());

                assert_eq!(
                    shape.checked_swept_bounds(delta).unwrap(),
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
            let swept = shape.checked_swept_bounds(delta).unwrap();

            for step in 0..=20 {
                let t = f64::from(step) / 20.0;
                let current = shape
                    .checked_translated(delta.checked_scale(t).unwrap())
                    .unwrap()
                    .checked_bounds()
                    .unwrap();

                assert!(swept.contains(current.min()), "Missing min: {shape:?}, t: {t}",);

                assert!(swept.contains(current.max()), "Missing max: {shape:?}, t: {t}",);
            }
        }
    }

    #[test]
    fn zero_motion_preserves_bounds() {
        for shape in shapes() {
            assert_eq!(
                shape.checked_swept_bounds(Vec2::ZERO).unwrap(),
                shape.checked_bounds().unwrap(),
            );
        }
    }

    #[test]
    fn translation_preserves_original() {
        let delta = Vec2::new(10.0, -20.0);

        for shape in shapes() {
            let original = shape;
            let translated = shape.checked_translated(delta).unwrap();

            assert_eq!(shape, original);
            assert_ne!(translated, original);
        }
    }
}
