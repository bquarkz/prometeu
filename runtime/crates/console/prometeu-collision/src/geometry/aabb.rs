use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Aabb {
    min: Vec2,
    max: Vec2,
}

impl Aabb {
    pub(crate) fn from_raw(min: Vec2, max: Vec2) -> Self {
        Self { min, max }
    }
    pub fn from_position_size(position: Vec2, size: Vec2) -> Self {
        assert!(
            position.x.is_finite()
                && position.y.is_finite()
                && size.x.is_finite()
                && size.y.is_finite()
        );
        assert!(size.x >= 0.0 && size.y >= 0.0);
        Self::from_raw(position, position + size)
    }
    pub fn from_center(center: Vec2, half_extents: Vec2) -> Self {
        assert!(
            center.x.is_finite()
                && center.y.is_finite()
                && half_extents.x.is_finite()
                && half_extents.y.is_finite()
        );
        assert!(half_extents.x >= 0.0 && half_extents.y >= 0.0);
        Self::from_raw(center - half_extents, center + half_extents)
    }
    pub fn width(&self) -> f64 {
        self.max.x - self.min.x
    }
    pub fn height(&self) -> f64 {
        self.max.y - self.min.y
    }
    pub fn size(&self) -> Vec2 {
        self.max - self.min
    }
    pub fn half_extents(&self) -> Vec2 {
        self.size() * 0.5
    }
    pub fn translated(&self, delta: Vec2) -> Self {
        Self::from_raw(self.min + delta, self.max + delta)
    }
    pub fn swept_bounds(&self, delta: Vec2) -> Self {
        self.union(&self.translated(delta))
    }

    pub fn new(min: Vec2, max: Vec2) -> Self {
        assert!(min.x.is_finite() && min.y.is_finite());
        assert!(max.x.is_finite() && max.y.is_finite());
        assert!(min.x <= max.x);
        assert!(min.y <= max.y);

        Self { min, max }
    }

    pub fn checked_from_position_size(position: Vec2, size: Vec2) -> Result<Self> {
        numeric::check_inputs(&[position.x, position.y, size.x, size.y])?;
        if size.x < 0.0 || size.y < 0.0 {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
        }

        Ok(Self::new(position, position.checked_add(size)?))
    }

    pub fn checked_from_center(center: Vec2, half_extents: Vec2) -> Result<Self> {
        numeric::check_inputs(&[center.x, center.y, half_extents.x, half_extents.y])?;
        if half_extents.x < 0.0 || half_extents.y < 0.0 {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
        }

        Ok(Self::new(center.checked_sub(half_extents)?, center.checked_add(half_extents)?))
    }

    pub fn min(&self) -> Vec2 {
        self.min
    }

    pub fn max(&self) -> Vec2 {
        self.max
    }

    pub(crate) fn validate(&self) -> Result<()> {
        numeric::check_inputs(&[self.min.x, self.min.y, self.max.x, self.max.y])?;
        if self.min.x > self.max.x || self.min.y > self.max.y {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
        }
        Ok(())
    }

    pub fn checked_width(&self) -> Result<f64> {
        numeric::sub(self.max.x, self.min.x)
    }

    pub fn checked_height(&self) -> Result<f64> {
        numeric::sub(self.max.y, self.min.y)
    }

    pub fn checked_size(&self) -> Result<Vec2> {
        Ok(Vec2::new(self.checked_width()?, self.checked_height()?))
    }

    pub fn center(&self) -> Vec2 {
        Vec2::new(self.min.x.midpoint(self.max.x), self.min.y.midpoint(self.max.y))
    }

    pub fn checked_half_extents(&self) -> Result<Vec2> {
        self.checked_size()?.checked_scale(0.5)
    }

    pub fn contains(&self, point: Vec2) -> bool {
        point.x >= self.min.x
            && point.x <= self.max.x
            && point.y >= self.min.y
            && point.y <= self.max.y
    }

    pub fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        Ok(Self::new(self.min.checked_add(delta)?, self.max.checked_add(delta)?))
    }

    pub fn union(&self, other: &Self) -> Self {
        Self::from_raw(
            Vec2::new(self.min.x.min(other.min.x), self.min.y.min(other.min.y)),
            Vec2::new(self.max.x.max(other.max.x), self.max.y.max(other.max.y)),
        )
    }

    pub fn checked_swept_bounds(&self, delta: Vec2) -> Result<Self> {
        Ok(self.union(&self.checked_translated(delta)?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn properties() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(20.0, 10.0));

        assert_eq!(aabb.checked_width().unwrap(), 20.0);
        assert_eq!(aabb.checked_height().unwrap(), 10.0);
        assert_eq!(aabb.center(), Vec2::new(10.0, 5.0));
        assert_eq!(aabb.checked_half_extents().unwrap(), Vec2::new(10.0, 5.0));
    }

    #[test]
    fn contains_includes_boundary() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(10.0, 10.0));

        assert!(aabb.contains(Vec2::new(5.0, 5.0)));
        assert!(aabb.contains(Vec2::new(10.0, 10.0)));
        assert!(!aabb.contains(Vec2::new(11.0, 5.0)));
    }

    #[test]
    fn translation() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(10.0, 10.0));

        let result = aabb.checked_translated(Vec2::new(-5.0, 20.0)).unwrap();

        assert_eq!(result.min(), Vec2::new(-5.0, 20.0));
        assert_eq!(result.max(), Vec2::new(5.0, 30.0));
        assert_eq!(result.checked_size().unwrap(), aabb.checked_size().unwrap());
    }

    #[test]
    fn swept_bounds() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(10.0, 10.0));

        let result = aabb.checked_swept_bounds(Vec2::new(20.0, -5.0)).unwrap();

        assert_eq!(result.min(), Vec2::new(0.0, -5.0));
        assert_eq!(result.max(), Vec2::new(30.0, 10.0));
    }

    #[test]
    #[should_panic]
    fn rejects_inverted_bounds() {
        Aabb::new(Vec2::new(10.0, 0.0), Vec2::new(0.0, 10.0));
    }
}
