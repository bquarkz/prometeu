use super::{Aabb, Geometry};
use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Circle {
    center: Vec2,
    radius: f64,
}

impl Circle {
    pub fn diameter(&self) -> f64 {
        self.radius * 2.0
    }
    pub fn contains(&self, point: Vec2) -> bool {
        (point - self.center).length() <= self.radius
    }

    pub fn new(center: Vec2, radius: f64) -> Self {
        assert!(center.x.is_finite());
        assert!(center.y.is_finite());
        assert!(radius.is_finite());
        assert!(radius > 0.0);

        Self { center, radius }
    }

    pub fn center(&self) -> Vec2 {
        self.center
    }

    pub fn radius(&self) -> f64 {
        self.radius
    }

    pub fn checked_diameter(&self) -> Result<f64> {
        numeric::mul(self.radius, 2.0)
    }

    pub fn checked_contains(&self, point: Vec2) -> Result<bool> {
        Ok(point.checked_sub(self.center)?.checked_length_squared()?
            <= numeric::mul(self.radius, self.radius)?)
    }
}

impl Geometry for Circle {
    fn bounds(&self) -> Aabb {
        let extent = Vec2::new(self.radius, self.radius);
        Aabb::from_raw(self.center - extent, self.center + extent)
    }
    fn translated(&self, delta: Vec2) -> Self {
        Self { center: self.center + delta, ..*self }
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        let extent = Vec2::new(self.radius, self.radius);
        Ok(Aabb::new(self.center.checked_sub(extent)?, self.center.checked_add(extent)?))
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        Ok(Self::new(self.center.checked_add(delta)?, self.radius))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn direct_queries_are_values_and_checked_queries_remain_available() {
        let circle = Circle::new(Vec2::ZERO, 5.0);
        assert!(circle.contains(Vec2::new(3.0, 4.0)));
        assert_eq!(circle.diameter(), 10.0);
        assert_eq!(circle.bounds().max(), Vec2::new(5.0, 5.0));
        assert!(circle.checked_contains(Vec2::new(f64::NAN, 0.0)).is_err());
    }

    #[test]
    fn properties() {
        let circle = Circle::new(Vec2::new(10.0, 20.0), 5.0);

        assert_eq!(circle.center(), Vec2::new(10.0, 20.0));
        assert_eq!(circle.radius(), 5.0);
        assert_eq!(circle.checked_diameter().unwrap(), 10.0);
    }

    #[test]
    #[should_panic]
    fn rejects_negative_radius() {
        Circle::new(Vec2::ZERO, -1.0);
    }

    #[test]
    #[should_panic]
    fn rejects_zero_radius() {
        Circle::new(Vec2::ZERO, 0.0);
    }

    #[test]
    #[should_panic]
    fn rejects_nan_radius() {
        Circle::new(Vec2::ZERO, f64::NAN);
    }

    #[test]
    #[should_panic]
    fn rejects_infinite_radius() {
        Circle::new(Vec2::ZERO, f64::INFINITY);
    }

    #[test]
    #[should_panic]
    fn rejects_invalid_center() {
        Circle::new(Vec2::new(f64::NAN, 0.0), 5.0);
    }

    #[test]
    fn contains_center() {
        let circle = Circle::new(Vec2::ZERO, 5.0);

        assert!(circle.checked_contains(Vec2::ZERO).unwrap());
    }

    #[test]
    fn contains_interior_point() {
        let circle = Circle::new(Vec2::ZERO, 5.0);

        assert!(circle.checked_contains(Vec2::new(2.0, 3.0)).unwrap());
    }

    #[test]
    fn contains_boundary() {
        let circle = Circle::new(Vec2::ZERO, 5.0);

        assert!(circle.checked_contains(Vec2::new(5.0, 0.0)).unwrap());
        assert!(circle.checked_contains(Vec2::new(3.0, 4.0)).unwrap());
    }

    #[test]
    fn excludes_exterior_point() {
        let circle = Circle::new(Vec2::ZERO, 5.0);

        assert!(!circle.checked_contains(Vec2::new(4.0, 4.0)).unwrap());
    }

    #[test]
    fn contains_with_offset_center() {
        let circle = Circle::new(Vec2::new(-10.0, 20.0), 5.0);

        assert!(circle.checked_contains(Vec2::new(-7.0, 24.0)).unwrap());
        assert!(!circle.checked_contains(Vec2::ZERO).unwrap());
    }

    #[test]
    fn bounds() {
        let circle = Circle::new(Vec2::new(10.0, 20.0), 5.0);

        let bounds = circle.checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::new(5.0, 15.0));
        assert_eq!(bounds.max(), Vec2::new(15.0, 25.0));
        assert_eq!(bounds.checked_width().unwrap(), 10.0);
        assert_eq!(bounds.checked_height().unwrap(), 10.0);
    }

    #[test]
    fn translation() {
        let circle = Circle::new(Vec2::new(10.0, 20.0), 5.0);

        let translated = circle.checked_translated(Vec2::new(-15.0, 10.0)).unwrap();

        assert_eq!(translated.center(), Vec2::new(-5.0, 30.0));
        assert_eq!(translated.radius(), circle.radius());
    }
}
