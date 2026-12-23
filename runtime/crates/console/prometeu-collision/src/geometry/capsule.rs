use super::{Aabb, Geometry, Segment};
use prometeu_math::Vec2;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Capsule<const VERTICAL: bool> {
    center: Vec2,
    half_length: f64,
    radius: f64,
}

pub type VCapsule = Capsule<true>;
pub type HCapsule = Capsule<false>;

impl<const VERTICAL: bool> Capsule<VERTICAL> {
    pub fn new(center: Vec2, half_length: f64, radius: f64) -> Self {
        assert!(center.x.is_finite());
        assert!(center.y.is_finite());

        assert!(half_length.is_finite());
        assert!(half_length >= 0.0);

        assert!(radius.is_finite());
        assert!(radius > 0.0);

        Self { center, half_length, radius }
    }

    pub fn center(&self) -> Vec2 {
        self.center
    }

    pub fn half_length(&self) -> f64 {
        self.half_length
    }

    pub fn radius(&self) -> f64 {
        self.radius
    }

    pub fn axis(&self) -> Vec2 {
        if VERTICAL { Vec2::new(0.0, 1.0) } else { Vec2::new(1.0, 0.0) }
    }

    pub fn half_extents(&self) -> Vec2 {
        Vec2::new(self.radius, self.radius) + self.axis() * self.half_length
    }

    pub fn width(&self) -> f64 {
        self.half_extents().x * 2.0
    }

    pub fn height(&self) -> f64 {
        self.half_extents().y * 2.0
    }

    pub fn size(&self) -> Vec2 {
        self.half_extents() * 2.0
    }

    pub fn spine_start(&self) -> Vec2 {
        self.center - self.axis() * self.half_length
    }

    pub fn spine_end(&self) -> Vec2 {
        self.center + self.axis() * self.half_length
    }

    pub fn spine(&self) -> Option<Segment> {
        let start = self.spine_start();
        let end = self.spine_end();

        if start == end {
            return None;
        }

        Some(Segment::new(start, end))
    }

    pub fn closest_point_on_spine(&self, point: Vec2) -> Vec2 {
        let start = self.spine_start();
        let end = self.spine_end();

        if VERTICAL {
            Vec2::new(self.center.x, point.y.clamp(start.y, end.y))
        } else {
            Vec2::new(point.x.clamp(start.x, end.x), self.center.y)
        }
    }

    pub fn contains(&self, point: Vec2) -> bool {
        let closest = self.closest_point_on_spine(point);

        (point - closest).length_squared() <= self.radius * self.radius
    }
}

impl<const VERTICAL: bool> Geometry for Capsule<VERTICAL> {
    fn bounds(&self) -> Aabb {
        let extent = self.half_extents();

        Aabb::new(self.center - extent, self.center + extent)
    }

    fn translated(&self, delta: Vec2) -> Self {
        Self::new(self.center + delta, self.half_length, self.radius)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geometry::Circle;

    #[test]
    fn properties() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        assert_eq!(capsule.center(), Vec2::new(10.0, 20.0));
        assert_eq!(capsule.half_length(), 15.0);
        assert_eq!(capsule.radius(), 5.0);
        assert_eq!(capsule.width(), 10.0);
        assert_eq!(capsule.height(), 40.0);
        assert_eq!(capsule.size(), Vec2::new(10.0, 40.0));
    }

    #[test]
    #[should_panic]
    fn rejects_negative_half_length() {
        VCapsule::new(Vec2::ZERO, -1.0, 5.0);
    }

    #[test]
    #[should_panic]
    fn rejects_zero_radius() {
        VCapsule::new(Vec2::ZERO, 10.0, 0.0);
    }

    #[test]
    #[should_panic]
    fn rejects_negative_radius() {
        VCapsule::new(Vec2::ZERO, 10.0, -5.0);
    }

    #[test]
    #[should_panic]
    fn rejects_invalid_center() {
        VCapsule::new(Vec2::new(f64::NAN, 0.0), 10.0, 5.0);
    }

    #[test]
    #[should_panic]
    fn rejects_invalid_half_length() {
        VCapsule::new(Vec2::ZERO, f64::INFINITY, 5.0);
    }

    #[test]
    #[should_panic]
    fn rejects_invalid_radius() {
        VCapsule::new(Vec2::ZERO, 10.0, f64::NAN);
    }

    #[test]
    fn spine_endpoints() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        assert_eq!(capsule.spine_start(), Vec2::new(10.0, 5.0),);

        assert_eq!(capsule.spine_end(), Vec2::new(10.0, 35.0),);
    }

    #[test]
    fn spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        let expected = Segment::new(Vec2::new(0.0, -10.0), Vec2::new(0.0, 10.0));

        assert_eq!(capsule.spine(), Some(expected));
    }

    #[test]
    fn zero_half_length_has_no_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 0.0, 5.0);

        assert_eq!(capsule.spine(), None);
    }

    #[test]
    fn closest_point_inside_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(capsule.closest_point_on_spine(Vec2::new(8.0, 3.0),), Vec2::new(0.0, 3.0),);
    }

    #[test]
    fn closest_point_above_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(capsule.closest_point_on_spine(Vec2::new(8.0, -20.0),), capsule.spine_start(),);
    }

    #[test]
    fn closest_point_below_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(capsule.closest_point_on_spine(Vec2::new(8.0, 20.0),), capsule.spine_end(),);
    }

    #[test]
    fn contains_center() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.contains(Vec2::ZERO));
    }

    #[test]
    fn contains_central_region() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.contains(Vec2::new(4.0, 8.0)));
        assert!(capsule.contains(Vec2::new(-4.0, -8.0)));
    }

    #[test]
    fn contains_caps() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.contains(Vec2::new(0.0, -14.0)));
        assert!(capsule.contains(Vec2::new(0.0, 14.0)));
    }

    #[test]
    fn contains_boundary() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        let points = [
            Vec2::new(5.0, 0.0),
            Vec2::new(-5.0, 0.0),
            Vec2::new(0.0, -15.0),
            Vec2::new(0.0, 15.0),
            Vec2::new(3.0, -14.0),
            Vec2::new(3.0, 14.0),
        ];

        for point in points {
            assert!(capsule.contains(point));
        }
    }

    #[test]
    fn excludes_exterior_points() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        let points = [
            Vec2::new(6.0, 0.0),
            Vec2::new(0.0, -16.0),
            Vec2::new(0.0, 16.0),
            Vec2::new(5.0, -15.0),
            Vec2::new(5.0, 15.0),
        ];

        for point in points {
            assert!(!capsule.contains(point));
        }
    }

    #[test]
    fn bounds() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        let bounds = capsule.bounds();

        assert_eq!(bounds.min(), Vec2::new(5.0, 0.0));
        assert_eq!(bounds.max(), Vec2::new(15.0, 40.0));
        assert_eq!(bounds.size(), capsule.size());
    }

    #[test]
    fn translation() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        let translated = capsule.translated(Vec2::new(-20.0, 10.0));

        assert_eq!(translated.center(), Vec2::new(-10.0, 30.0),);

        assert_eq!(translated.radius(), capsule.radius());
        assert_eq!(translated.half_length(), capsule.half_length(),);
        assert_eq!(translated.size(), capsule.size());
    }

    #[test]
    fn zero_half_length_is_equivalent_to_circle() {
        let center = Vec2::new(10.0, 20.0);

        let capsule = VCapsule::new(center, 0.0, 5.0);
        let circle = Circle::new(center, 5.0);

        assert_eq!(capsule.bounds(), circle.bounds());

        for x in -6..=6 {
            for y in -6..=6 {
                let point = center + Vec2::new(f64::from(x), f64::from(y));

                assert_eq!(capsule.contains(point), circle.contains(point),);
            }
        }
    }
}
