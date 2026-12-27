use super::{Aabb, Geometry, Segment};
use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Capsule<const VERTICAL: bool> {
    center: Vec2,
    half_length: f64,
    radius: f64,
}

pub type VCapsule = Capsule<true>;
pub type HCapsule = Capsule<false>;

impl<const VERTICAL: bool> Capsule<VERTICAL> {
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
    /// Returns no spine only for a zero half-length. As with other direct
    /// geometry operations, endpoints may overflow or collapse by rounding;
    /// use `checked_spine` to detect those cases.
    pub fn spine(&self) -> Option<Segment> {
        if self.half_length == 0.0 {
            None
        } else {
            Some(Segment::from_raw(self.spine_start(), self.spine_end()))
        }
    }
    pub fn closest_point_on_spine(&self, point: Vec2) -> Vec2 {
        if !point.x.is_finite() || !point.y.is_finite() {
            return Vec2::new(f64::NAN, f64::NAN);
        }
        let start = self.spine_start();
        let end = self.spine_end();
        if VERTICAL {
            Vec2::new(self.center.x, point.y.max(start.y).min(end.y))
        } else {
            Vec2::new(point.x.max(start.x).min(end.x), self.center.y)
        }
    }
    pub fn contains(&self, point: Vec2) -> bool {
        (point - self.closest_point_on_spine(point)).length() <= self.radius
    }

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

    pub fn checked_half_extents(&self) -> Result<Vec2> {
        Vec2::new(self.radius, self.radius)
            .checked_add(self.axis().checked_scale(self.half_length)?)
    }

    pub fn checked_width(&self) -> Result<f64> {
        numeric::mul(self.checked_half_extents()?.x, 2.0)
    }

    pub fn checked_height(&self) -> Result<f64> {
        numeric::mul(self.checked_half_extents()?.y, 2.0)
    }

    pub fn checked_size(&self) -> Result<Vec2> {
        self.checked_half_extents()?.checked_scale(2.0)
    }

    pub fn checked_spine_start(&self) -> Result<Vec2> {
        self.center.checked_sub(self.axis().checked_scale(self.half_length)?)
    }

    pub fn checked_spine_end(&self) -> Result<Vec2> {
        self.center.checked_add(self.axis().checked_scale(self.half_length)?)
    }

    pub fn checked_spine(&self) -> Result<Option<Segment>> {
        let start = self.checked_spine_start()?;
        let end = self.checked_spine_end()?;

        if self.half_length == 0.0 {
            return Ok(None);
        }
        if start == end {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Range));
        }

        Ok(Some(Segment::new(start, end)))
    }

    pub fn checked_closest_point_on_spine(&self, point: Vec2) -> Result<Vec2> {
        numeric::check_inputs(&[point.x, point.y])?;
        let start = self.checked_spine_start()?;
        let end = self.checked_spine_end()?;

        Ok(if VERTICAL {
            Vec2::new(self.center.x, point.y.clamp(start.y, end.y))
        } else {
            Vec2::new(point.x.clamp(start.x, end.x), self.center.y)
        })
    }

    pub fn checked_contains(&self, point: Vec2) -> Result<bool> {
        let closest = self.checked_closest_point_on_spine(point)?;
        Ok(point.checked_sub(closest)?.checked_length_squared()?
            <= numeric::mul(self.radius, self.radius)?)
    }
}

impl<const VERTICAL: bool> Geometry for Capsule<VERTICAL> {
    fn bounds(&self) -> Aabb {
        let extent = self.half_extents();
        Aabb::from_raw(self.center - extent, self.center + extent)
    }
    fn translated(&self, delta: Vec2) -> Self {
        Self { center: self.center + delta, ..*self }
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        let extent = self.checked_half_extents()?;

        Ok(Aabb::new(self.center.checked_sub(extent)?, self.center.checked_add(extent)?))
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        Ok(Self::new(self.center.checked_add(delta)?, self.half_length, self.radius))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geometry::Circle;

    #[test]
    fn spine_distinguishes_zero_length_from_unrepresentable_endpoints() {
        use numeric::NumericErrorKind;
        let zero = VCapsule::new(Vec2::ZERO, 0.0, 1.0);
        assert_eq!(zero.spine(), None);
        assert_eq!(zero.checked_spine(), Ok(None));
        let overflow = VCapsule::new(Vec2::new(0.0, f64::MAX), f64::MAX, 1.0);
        assert!(overflow.spine().unwrap().end().y.is_infinite());
        assert_eq!(overflow.checked_spine().unwrap_err().kind, NumericErrorKind::Range);
        let collapsed = VCapsule::new(Vec2::new(0.0, f64::MAX), 1.0, 1.0);
        let spine = collapsed.spine().unwrap();
        assert_eq!(spine.start(), spine.end());
        assert_eq!(collapsed.checked_spine().unwrap_err().kind, NumericErrorKind::Range);
    }

    #[test]
    fn direct_contains_rejects_nonfinite_points() {
        let capsule = VCapsule::new(Vec2::ZERO, 2.0, 1.0);
        assert!(!capsule.contains(Vec2::new(0.0, f64::NAN)));
        assert!(capsule.checked_contains(Vec2::new(0.0, f64::NAN)).is_err());
    }

    #[test]
    fn properties() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        assert_eq!(capsule.center(), Vec2::new(10.0, 20.0));
        assert_eq!(capsule.half_length(), 15.0);
        assert_eq!(capsule.radius(), 5.0);
        assert_eq!(capsule.checked_width().unwrap(), 10.0);
        assert_eq!(capsule.checked_height().unwrap(), 40.0);
        assert_eq!(capsule.checked_size().unwrap(), Vec2::new(10.0, 40.0));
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

        assert_eq!(capsule.checked_spine_start().unwrap(), Vec2::new(10.0, 5.0),);

        assert_eq!(capsule.checked_spine_end().unwrap(), Vec2::new(10.0, 35.0),);
    }

    #[test]
    fn spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        let expected = Segment::new(Vec2::new(0.0, -10.0), Vec2::new(0.0, 10.0));

        assert_eq!(capsule.checked_spine().unwrap(), Some(expected));
    }

    #[test]
    fn zero_half_length_has_no_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 0.0, 5.0);

        assert_eq!(capsule.checked_spine().unwrap(), None);
    }

    #[test]
    fn closest_point_inside_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(
            capsule.checked_closest_point_on_spine(Vec2::new(8.0, 3.0),).unwrap(),
            Vec2::new(0.0, 3.0),
        );
    }

    #[test]
    fn closest_point_above_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(
            capsule.checked_closest_point_on_spine(Vec2::new(8.0, -20.0),).unwrap(),
            capsule.checked_spine_start().unwrap(),
        );
    }

    #[test]
    fn closest_point_below_spine() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert_eq!(
            capsule.checked_closest_point_on_spine(Vec2::new(8.0, 20.0),).unwrap(),
            capsule.checked_spine_end().unwrap(),
        );
    }

    #[test]
    fn contains_center() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.checked_contains(Vec2::ZERO).unwrap());
    }

    #[test]
    fn contains_central_region() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.checked_contains(Vec2::new(4.0, 8.0)).unwrap());
        assert!(capsule.checked_contains(Vec2::new(-4.0, -8.0)).unwrap());
    }

    #[test]
    fn contains_caps() {
        let capsule = VCapsule::new(Vec2::ZERO, 10.0, 5.0);

        assert!(capsule.checked_contains(Vec2::new(0.0, -14.0)).unwrap());
        assert!(capsule.checked_contains(Vec2::new(0.0, 14.0)).unwrap());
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
            assert!(capsule.checked_contains(point).unwrap());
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
            assert!(!capsule.checked_contains(point).unwrap());
        }
    }

    #[test]
    fn bounds() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        let bounds = capsule.checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::new(5.0, 0.0));
        assert_eq!(bounds.max(), Vec2::new(15.0, 40.0));
        assert_eq!(bounds.checked_size().unwrap(), capsule.checked_size().unwrap());
    }

    #[test]
    fn translation() {
        let capsule = VCapsule::new(Vec2::new(10.0, 20.0), 15.0, 5.0);

        let translated = capsule.checked_translated(Vec2::new(-20.0, 10.0)).unwrap();

        assert_eq!(translated.center(), Vec2::new(-10.0, 30.0),);

        assert_eq!(translated.radius(), capsule.radius());
        assert_eq!(translated.half_length(), capsule.half_length(),);
        assert_eq!(translated.checked_size().unwrap(), capsule.checked_size().unwrap());
    }

    #[test]
    fn zero_half_length_is_equivalent_to_circle() {
        let center = Vec2::new(10.0, 20.0);

        let capsule = VCapsule::new(center, 0.0, 5.0);
        let circle = Circle::new(center, 5.0);

        assert_eq!(capsule.checked_bounds().unwrap(), circle.checked_bounds().unwrap());

        for x in -6..=6 {
            for y in -6..=6 {
                let point = center.checked_add(Vec2::new(f64::from(x), f64::from(y))).unwrap();

                assert_eq!(
                    capsule.checked_contains(point).unwrap(),
                    circle.checked_contains(point).unwrap(),
                );
            }
        }
    }
}
