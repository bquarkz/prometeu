use super::{Aabb, Geometry};
use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Segment {
    start: Vec2,
    end: Vec2,
}

impl Segment {
    pub fn direction(&self) -> Vec2 {
        self.end - self.start
    }
    pub fn length_squared(&self) -> f64 {
        self.direction().length_squared()
    }
    pub fn length(&self) -> f64 {
        self.direction().length()
    }
    pub fn tangent(&self) -> Vec2 {
        self.direction().normalized()
    }
    pub fn normal(&self) -> Vec2 {
        let tangent = self.tangent();
        Vec2::new(tangent.y, -tangent.x)
    }
    pub fn point_at(&self, t: f64) -> Vec2 {
        self.start + self.direction() * t
    }
    pub fn project_parameter(&self, point: Vec2) -> f64 {
        let direction = self.direction();
        (point - self.start).dot(direction) / direction.length_squared()
    }
    pub fn closest_point(&self, point: Vec2) -> Vec2 {
        self.point_at(self.project_parameter(point).clamp(0.0, 1.0))
    }

    pub(crate) fn from_raw(start: Vec2, end: Vec2) -> Self {
        Self { start, end }
    }
    pub fn new(start: Vec2, end: Vec2) -> Self {
        assert!(start.x.is_finite());
        assert!(start.y.is_finite());
        assert!(end.x.is_finite());
        assert!(end.y.is_finite());
        assert_ne!(start, end);

        Self { start, end }
    }

    pub fn start(&self) -> Vec2 {
        self.start
    }

    pub fn end(&self) -> Vec2 {
        self.end
    }

    pub fn checked_direction(&self) -> Result<Vec2> {
        self.end.checked_sub(self.start)
    }

    pub fn checked_length_squared(&self) -> Result<f64> {
        self.checked_direction()?.checked_length_squared()
    }

    pub fn checked_length(&self) -> Result<f64> {
        self.checked_direction()?.checked_length()
    }

    pub fn checked_tangent(&self) -> Result<Vec2> {
        self.checked_direction()?.checked_normalized()
    }

    pub fn checked_normal(&self) -> Result<Vec2> {
        let tangent = self.checked_tangent()?;
        Ok(Vec2::new(tangent.y, -tangent.x))
    }

    pub fn checked_point_at(&self, t: f64) -> Result<Vec2> {
        self.start.checked_add(self.checked_direction()?.checked_scale(t)?)
    }

    pub fn checked_project_parameter(&self, point: Vec2) -> Result<f64> {
        let direction = self.checked_direction()?;
        numeric::div(
            point.checked_sub(self.start)?.checked_dot(direction)?,
            direction.checked_length_squared()?,
        )
    }

    pub fn checked_closest_point(&self, point: Vec2) -> Result<Vec2> {
        let t = self.checked_project_parameter(point)?;
        self.checked_point_at(t.clamp(0.0, 1.0))
    }
}

impl Geometry for Segment {
    fn bounds(&self) -> Aabb {
        Aabb::from_raw(
            Vec2::new(self.start.x.min(self.end.x), self.start.y.min(self.end.y)),
            Vec2::new(self.start.x.max(self.end.x), self.start.y.max(self.end.y)),
        )
    }
    fn translated(&self, delta: Vec2) -> Self {
        Self { start: self.start + delta, end: self.end + delta }
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        numeric::check_inputs(&[self.start.x, self.start.y, self.end.x, self.end.y])?;
        Ok(Aabb::new(
            Vec2::new(self.start.x.min(self.end.x), self.start.y.min(self.end.y)),
            Vec2::new(self.start.x.max(self.end.x), self.start.y.max(self.end.y)),
        ))
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        let start = self.start.checked_add(delta)?;
        let end = self.end.checked_add(delta)?;
        if start == end {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
        }
        Ok(Self::new(start, end))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const EPSILON: f64 = 1e-10;

    fn assert_scalar_eq(actual: f64, expected: f64) {
        assert!((actual - expected).abs() <= EPSILON, "Expected {expected}, got {actual}");
    }

    fn assert_vec2_eq(actual: Vec2, expected: Vec2) {
        assert_scalar_eq(actual.x, expected.x);
        assert_scalar_eq(actual.y, expected.y);
    }

    #[test]
    fn direct_geometry_and_checked_overflow() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(3.0, 4.0));
        assert_eq!(segment.length(), 5.0);
        assert_eq!(segment.length_squared(), 25.0);
        assert_eq!(segment.point_at(0.5), Vec2::new(1.5, 2.0));
        assert_eq!(segment.bounds().max(), Vec2::new(3.0, 4.0));
        let huge = Segment::new(Vec2::new(-f64::MAX, 0.0), Vec2::new(f64::MAX, 0.0));
        assert_eq!(huge.length(), f64::INFINITY);
        assert_eq!(huge.checked_length().unwrap_err().kind, numeric::NumericErrorKind::Range);
    }

    #[test]
    fn arithmetic_faults_are_propagated() {
        use prometeu_math::numeric::NumericErrorKind;
        let segment = Segment::new(Vec2::new(-f64::MAX, 0.0), Vec2::new(f64::MAX, 0.0));
        assert_eq!(segment.checked_length().unwrap_err().kind, NumericErrorKind::Range);
        assert_eq!(
            segment.checked_translated(Vec2::new(f64::NAN, 0.0)).unwrap_err().kind,
            NumericErrorKind::NonFinite
        );
    }

    #[test]
    fn creates_segment() {
        let start = Vec2::new(1.0, 2.0);
        let end = Vec2::new(5.0, 8.0);

        let segment = Segment::new(start, end);

        assert_eq!(segment.start(), start);
        assert_eq!(segment.end(), end);
    }

    #[test]
    #[should_panic]
    fn rejects_degenerate_segment() {
        Segment::new(Vec2::new(2.0, 2.0), Vec2::new(2.0, 2.0));
    }

    #[test]
    #[should_panic]
    fn rejects_nan_coordinates() {
        Segment::new(Vec2::new(f64::NAN, 0.0), Vec2::new(10.0, 10.0));
    }

    #[test]
    #[should_panic]
    fn rejects_infinite_coordinates() {
        Segment::new(Vec2::ZERO, Vec2::new(f64::INFINITY, 10.0));
    }

    #[test]
    fn direction() {
        let segment = Segment::new(Vec2::new(2.0, 3.0), Vec2::new(6.0, 6.0));

        assert_eq!(segment.checked_direction().unwrap(), Vec2::new(4.0, 3.0));
    }

    #[test]
    fn horizontal_length() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_scalar_eq(segment.checked_length().unwrap(), 10.0);
    }

    #[test]
    fn vertical_length() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(0.0, -10.0));

        assert_scalar_eq(segment.checked_length().unwrap(), 10.0);
    }

    #[test]
    fn diagonal_length() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(4.0, 3.0));

        assert_scalar_eq(segment.checked_length_squared().unwrap(), 25.0);
        assert_scalar_eq(segment.checked_length().unwrap(), 5.0);
    }

    #[test]
    fn tangent_is_normalized() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(4.0, 3.0));

        let tangent = segment.checked_tangent().unwrap();

        assert_vec2_eq(tangent, Vec2::new(0.8, 0.6));
        assert_scalar_eq(tangent.length(), 1.0);
    }

    #[test]
    fn cardinal_normals() {
        let cases = [
            (Vec2::new(10.0, 0.0), Vec2::new(0.0, -1.0)),
            (Vec2::new(-10.0, 0.0), Vec2::new(0.0, 1.0)),
            (Vec2::new(0.0, 10.0), Vec2::new(1.0, 0.0)),
            (Vec2::new(0.0, -10.0), Vec2::new(-1.0, 0.0)),
        ];

        for (end, expected) in cases {
            let segment = Segment::new(Vec2::ZERO, end);

            assert_vec2_eq(segment.checked_normal().unwrap(), expected);
        }
    }

    #[test]
    fn diagonal_normal() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(4.0, 3.0));

        assert_vec2_eq(segment.checked_normal().unwrap(), Vec2::new(0.6, -0.8));
    }

    #[test]
    fn normal_is_perpendicular_to_tangent() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(4.0, 3.0));

        let normal = segment.checked_normal().unwrap();
        let tangent = segment.checked_tangent().unwrap();

        assert_scalar_eq(normal.dot(tangent), 0.0);
        assert_scalar_eq(normal.length(), 1.0);
    }

    #[test]
    fn reversing_segment_reverses_normal() {
        let start = Vec2::new(2.0, 3.0);
        let end = Vec2::new(6.0, 6.0);

        let forward = Segment::new(start, end);
        let reversed = Segment::new(end, start);

        assert_vec2_eq(
            reversed.checked_normal().unwrap(),
            forward.checked_normal().unwrap().checked_scale(-1.0).unwrap(),
        );
    }

    #[test]
    fn point_at_endpoints() {
        let start = Vec2::new(2.0, 4.0);
        let end = Vec2::new(10.0, 8.0);

        let segment = Segment::new(start, end);

        assert_vec2_eq(segment.checked_point_at(0.0).unwrap(), start);
        assert_vec2_eq(segment.checked_point_at(1.0).unwrap(), end);
    }

    #[test]
    fn point_at_interpolates() {
        let segment = Segment::new(Vec2::new(2.0, 4.0), Vec2::new(10.0, 8.0));

        assert_vec2_eq(segment.checked_point_at(0.25).unwrap(), Vec2::new(4.0, 5.0));

        assert_vec2_eq(segment.checked_point_at(0.5).unwrap(), Vec2::new(6.0, 6.0));
    }

    #[test]
    fn point_at_extrapolates() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_vec2_eq(segment.checked_point_at(-0.5).unwrap(), Vec2::new(-5.0, 0.0));

        assert_vec2_eq(segment.checked_point_at(1.5).unwrap(), Vec2::new(15.0, 0.0));
    }

    #[test]
    fn project_parameter_inside_segment() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_scalar_eq(segment.checked_project_parameter(Vec2::new(4.0, 5.0)).unwrap(), 0.4);
    }

    #[test]
    fn project_parameter_outside_segment() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_scalar_eq(segment.checked_project_parameter(Vec2::new(-5.0, 3.0)).unwrap(), -0.5);

        assert_scalar_eq(segment.checked_project_parameter(Vec2::new(15.0, 3.0)).unwrap(), 1.5);
    }

    #[test]
    fn closest_point_inside_segment() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_vec2_eq(
            segment.checked_closest_point(Vec2::new(4.0, 5.0)).unwrap(),
            Vec2::new(4.0, 0.0),
        );
    }

    #[test]
    fn closest_point_before_start() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_vec2_eq(
            segment.checked_closest_point(Vec2::new(-5.0, 3.0)).unwrap(),
            segment.start(),
        );
    }

    #[test]
    fn closest_point_after_end() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 0.0));

        assert_vec2_eq(segment.checked_closest_point(Vec2::new(15.0, 3.0)).unwrap(), segment.end());
    }

    #[test]
    fn closest_point_on_diagonal() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 10.0));

        assert_vec2_eq(
            segment.checked_closest_point(Vec2::new(8.0, 2.0)).unwrap(),
            Vec2::new(5.0, 5.0),
        );
    }

    #[test]
    fn closest_point_already_on_segment() {
        let segment = Segment::new(Vec2::ZERO, Vec2::new(10.0, 10.0));

        let point = Vec2::new(4.0, 4.0);

        assert_vec2_eq(segment.checked_closest_point(point).unwrap(), point);
    }

    #[test]
    fn horizontal_bounds() {
        let segment = Segment::new(Vec2::new(10.0, 5.0), Vec2::new(0.0, 5.0));

        let bounds = segment.checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::new(0.0, 5.0));
        assert_eq!(bounds.max(), Vec2::new(10.0, 5.0));
        assert_eq!(bounds.checked_height().unwrap(), 0.0);
    }

    #[test]
    fn vertical_bounds() {
        let segment = Segment::new(Vec2::new(5.0, 10.0), Vec2::new(5.0, 0.0));

        let bounds = segment.checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::new(5.0, 0.0));
        assert_eq!(bounds.max(), Vec2::new(5.0, 10.0));
        assert_eq!(bounds.checked_width().unwrap(), 0.0);
    }

    #[test]
    fn diagonal_bounds() {
        let segment = Segment::new(Vec2::new(10.0, -5.0), Vec2::new(-5.0, 10.0));

        let bounds = segment.checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::new(-5.0, -5.0));
        assert_eq!(bounds.max(), Vec2::new(10.0, 10.0));
    }

    #[test]
    fn reversing_segment_preserves_bounds() {
        let start = Vec2::new(2.0, -3.0);
        let end = Vec2::new(-5.0, 8.0);

        let forward = Segment::new(start, end);
        let reversed = Segment::new(end, start);

        assert_eq!(forward.checked_bounds().unwrap(), reversed.checked_bounds().unwrap());
    }

    #[test]
    fn translation() {
        let segment = Segment::new(Vec2::new(2.0, 3.0), Vec2::new(6.0, 6.0));

        let translated = segment.checked_translated(Vec2::new(-10.0, 20.0)).unwrap();

        assert_eq!(translated.start(), Vec2::new(-8.0, 23.0),);

        assert_eq!(translated.end(), Vec2::new(-4.0, 26.0),);
    }

    #[test]
    fn translation_preserves_geometry() {
        let segment = Segment::new(Vec2::new(2.0, 3.0), Vec2::new(6.0, 6.0));

        let translated = segment.checked_translated(Vec2::new(-10.0, 20.0)).unwrap();

        assert_scalar_eq(translated.checked_length().unwrap(), segment.checked_length().unwrap());

        assert_vec2_eq(
            translated.checked_direction().unwrap(),
            segment.checked_direction().unwrap(),
        );

        assert_vec2_eq(translated.checked_tangent().unwrap(), segment.checked_tangent().unwrap());

        assert_vec2_eq(translated.checked_normal().unwrap(), segment.checked_normal().unwrap());
    }
}
