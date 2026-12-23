use prometeu_math::Vec2;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Aabb {
    min: Vec2,
    max: Vec2,
}

impl Aabb {
    pub fn new(min: Vec2, max: Vec2) -> Self {
        assert!(min.x.is_finite() && min.y.is_finite());
        assert!(max.x.is_finite() && max.y.is_finite());
        assert!(min.x <= max.x);
        assert!(min.y <= max.y);

        Self { min, max }
    }

    pub fn from_position_size(position: Vec2, size: Vec2) -> Self {
        assert!(size.x >= 0.0 && size.y >= 0.0);

        Self::new(position, Vec2::new(position.x + size.x, position.y + size.y))
    }

    pub fn from_center(center: Vec2, half_extents: Vec2) -> Self {
        assert!(half_extents.x >= 0.0);
        assert!(half_extents.y >= 0.0);

        Self::new(
            Vec2::new(center.x - half_extents.x, center.y - half_extents.y),
            Vec2::new(center.x + half_extents.x, center.y + half_extents.y),
        )
    }

    pub fn min(&self) -> Vec2 {
        self.min
    }

    pub fn max(&self) -> Vec2 {
        self.max
    }

    pub fn width(&self) -> f64 {
        self.max.x - self.min.x
    }

    pub fn height(&self) -> f64 {
        self.max.y - self.min.y
    }

    pub fn size(&self) -> Vec2 {
        Vec2::new(self.width(), self.height())
    }

    pub fn center(&self) -> Vec2 {
        Vec2::new(self.min.x.midpoint(self.max.x), self.min.y.midpoint(self.max.y))
    }

    pub fn half_extents(&self) -> Vec2 {
        Vec2::new(self.width() * 0.5, self.height() * 0.5)
    }

    pub fn contains(&self, point: Vec2) -> bool {
        point.x >= self.min.x
            && point.x <= self.max.x
            && point.y >= self.min.y
            && point.y <= self.max.y
    }

    pub fn translated(&self, delta: Vec2) -> Self {
        Self::new(
            Vec2::new(self.min.x + delta.x, self.min.y + delta.y),
            Vec2::new(self.max.x + delta.x, self.max.y + delta.y),
        )
    }

    pub fn union(&self, other: &Self) -> Self {
        Self::new(
            Vec2::new(self.min.x.min(other.min.x), self.min.y.min(other.min.y)),
            Vec2::new(self.max.x.max(other.max.x), self.max.y.max(other.max.y)),
        )
    }

    pub fn swept_bounds(&self, delta: Vec2) -> Self {
        self.union(&self.translated(delta))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn properties() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(20.0, 10.0));

        assert_eq!(aabb.width(), 20.0);
        assert_eq!(aabb.height(), 10.0);
        assert_eq!(aabb.center(), Vec2::new(10.0, 5.0));
        assert_eq!(aabb.half_extents(), Vec2::new(10.0, 5.0));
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

        let result = aabb.translated(Vec2::new(-5.0, 20.0));

        assert_eq!(result.min(), Vec2::new(-5.0, 20.0));
        assert_eq!(result.max(), Vec2::new(5.0, 30.0));
        assert_eq!(result.size(), aabb.size());
    }

    #[test]
    fn swept_bounds() {
        let aabb = Aabb::new(Vec2::new(0.0, 0.0), Vec2::new(10.0, 10.0));

        let result = aabb.swept_bounds(Vec2::new(20.0, -5.0));

        assert_eq!(result.min(), Vec2::new(0.0, -5.0));
        assert_eq!(result.max(), Vec2::new(30.0, 10.0));
    }

    #[test]
    #[should_panic]
    fn rejects_inverted_bounds() {
        Aabb::new(Vec2::new(10.0, 0.0), Vec2::new(0.0, 10.0));
    }
}
