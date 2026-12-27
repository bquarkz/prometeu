//! Shared deterministic two-dimensional vector operations.
use crate::numeric::{self, NumericError, NumericErrorKind, Result};

#[repr(C)]
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct Vec2 {
    pub x: f64,
    pub y: f64,
}

impl Vec2 {
    pub const ZERO: Self = Self::new(0.0, 0.0);
    pub const fn new(x: f64, y: f64) -> Self {
        Self { x, y }
    }
    pub fn scale(self, factor: f64) -> Self {
        self.checked_scale(factor).unwrap_or_else(|_| Self::new(self.x * factor, self.y * factor))
    }
    pub fn cross(self, other: Self) -> f64 {
        match self.checked_cross(other) {
            Ok(value) => value,
            Err(_) => self.x * other.y - self.y * other.x,
        }
    }
    pub fn length_squared(self) -> f64 {
        self.dot(self)
    }
    pub fn distance(self, other: Self) -> f64 {
        (self - other).length()
    }
    /// Returns zero for a zero or non-finite vector. Finite vectors are scaled
    /// before normalization when their length cannot be represented.
    pub fn normalized(self) -> Self {
        if !self.x.is_finite() || !self.y.is_finite() {
            return Self::ZERO;
        }
        if self.x == 0.0 && self.y == 0.0 {
            return Self::ZERO;
        }
        match self.checked_normalized() {
            Ok(value) => value,
            Err(_) => {
                let m = self.x.abs().max(self.y.abs());
                let scaled = Self::new(self.x / m, self.y / m);
                scaled / scaled.length()
            }
        }
    }
    pub fn checked_add(self, rhs: Self) -> Result<Self> {
        numeric::check_inputs(&[self.x, self.y, rhs.x, rhs.y])?;
        Ok(Self::new(numeric::add(self.x, rhs.x)?, numeric::add(self.y, rhs.y)?))
    }
    pub fn checked_sub(self, rhs: Self) -> Result<Self> {
        numeric::check_inputs(&[self.x, self.y, rhs.x, rhs.y])?;
        Ok(Self::new(numeric::sub(self.x, rhs.x)?, numeric::sub(self.y, rhs.y)?))
    }
    pub fn checked_scale(self, factor: f64) -> Result<Self> {
        numeric::check_inputs(&[self.x, self.y, factor])?;
        Ok(Self::new(numeric::mul(self.x, factor)?, numeric::mul(self.y, factor)?))
    }
    pub fn checked_div(self, divisor: f64) -> Result<Self> {
        numeric::check_inputs(&[self.x, self.y, divisor])?;
        Ok(Self::new(numeric::div(self.x, divisor)?, numeric::div(self.y, divisor)?))
    }
    /// Returns the dot product, using IEEE arithmetic when the checked result fails.
    pub fn dot(self, other: Self) -> f64 {
        match self.checked_dot(other) {
            Ok(value) => value,
            Err(_) => self.x * other.x + self.y * other.y,
        }
    }

    /// Uses the deterministic VM sequence and reports non-finite inputs or overflow.
    pub fn checked_dot(self, other: Self) -> Result<f64> {
        numeric::dot([self.x, self.y, other.x, other.y])
    }
    pub fn checked_cross(self, other: Self) -> Result<f64> {
        numeric::check_inputs(&[self.x, self.y, other.x, other.y])?;
        numeric::sub(numeric::mul(self.x, other.y)?, numeric::mul(self.y, other.x)?)
    }
    pub fn checked_length_squared(self) -> Result<f64> {
        self.checked_dot(self)
    }
    /// Returns the magnitude. Non-finite inputs follow `f64::hypot` semantics;
    /// magnitudes outside the `f64` range are positive infinity.
    /// Finite representable results use the runtime's deterministic sequence.
    pub fn length(self) -> f64 {
        match self.checked_length() {
            Ok(value) => value,
            Err(error) if error.kind == NumericErrorKind::Range => f64::INFINITY,
            Err(_) => self.x.hypot(self.y),
        }
    }

    /// Returns the deterministic magnitude or the numeric error used by the VM.
    pub fn checked_length(self) -> Result<f64> {
        numeric::length(self.x, self.y)
    }
    pub fn checked_distance(self, other: Self) -> Result<f64> {
        self.checked_sub(other)?.checked_length()
    }
    pub fn checked_normalized(self) -> Result<Self> {
        let length = self.checked_length()?;
        if numeric::zero(length) {
            return Err(NumericError::new(NumericErrorKind::Domain));
        }
        if length.is_subnormal() {
            let magnitude = self.x.abs().max(self.y.abs());
            let scaled = self.checked_div(magnitude)?;
            return scaled.checked_div(scaled.checked_length()?);
        }
        self.checked_div(length)
    }
}

impl std::ops::Add for Vec2 {
    type Output = Self;
    fn add(self, rhs: Self) -> Self {
        self.checked_add(rhs).unwrap_or_else(|_| Self::new(self.x + rhs.x, self.y + rhs.y))
    }
}
impl std::ops::Sub for Vec2 {
    type Output = Self;
    fn sub(self, rhs: Self) -> Self {
        self.checked_sub(rhs).unwrap_or_else(|_| Self::new(self.x - rhs.x, self.y - rhs.y))
    }
}
impl std::ops::Mul<f64> for Vec2 {
    type Output = Self;
    fn mul(self, rhs: f64) -> Self {
        self.scale(rhs)
    }
}
impl std::ops::Div<f64> for Vec2 {
    type Output = Self;
    fn div(self, rhs: f64) -> Self {
        self.checked_div(rhs).unwrap_or_else(|_| Self::new(self.x / rhs, self.y / rhs))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn layout_and_vector_operations() {
        assert_eq!((std::mem::size_of::<Vec2>(), std::mem::align_of::<Vec2>()), (16, 8));
        let a = Vec2::new(3.0, 4.0);
        assert_eq!(a.length(), 5.0);
        assert_eq!(a.checked_length(), Ok(5.0));
        assert_eq!(a.dot(Vec2::new(2.0, 1.0)), 10.0);
        assert_eq!(a.checked_dot(Vec2::new(2.0, 1.0)), Ok(10.0));
        assert_eq!(a.dot(Vec2::new(f64::INFINITY, 1.0)), f64::INFINITY);
        assert_eq!(a.cross(Vec2::new(2.0, 1.0)), -5.0);
        assert_eq!(a.normalized(), Vec2::new(0.6, 0.8));
    }
    #[test]
    fn direct_operations_and_checked_errors() {
        let a = Vec2::new(3.0, 4.0);
        let b = Vec2::new(1.0, 2.0);
        assert_eq!(a + b, Vec2::new(4.0, 6.0));
        assert_eq!(a - b, Vec2::new(2.0, 2.0));
        assert_eq!(a * 2.0, Vec2::new(6.0, 8.0));
        assert_eq!(a / 2.0, Vec2::new(1.5, 2.0));
        assert_eq!(a.length_squared(), 25.0);
        assert_eq!(a.cross(b), 2.0);
        assert_eq!(a.distance(b), (a - b).length());
        assert_eq!(Vec2::ZERO.normalized(), Vec2::ZERO);
        assert_eq!(Vec2::new(f64::NAN, 1.0).normalized(), Vec2::ZERO);
        let n = Vec2::new(f64::MAX, f64::MAX).normalized();
        assert!((n.length() - 1.0).abs() < 1e-15);
        assert_eq!(a.checked_div(0.0).unwrap_err().kind, NumericErrorKind::DivisionByZero);
        assert!((a / 0.0).x.is_infinite());
        assert_eq!(
            Vec2::new(f64::MAX, 0.0).checked_scale(2.0).unwrap_err().kind,
            NumericErrorKind::Range
        );
        assert_eq!((Vec2::new(f64::MAX, 0.0) * 2.0).x, f64::INFINITY);
    }
    #[test]
    fn subnormal_vectors_normalize_to_unit_length() {
        let tiny = f64::from_bits(1);
        for vector in [Vec2::new(tiny, tiny), Vec2::new(-tiny, tiny), Vec2::new(tiny, 0.0)] {
            let direct = vector.normalized();
            let checked = vector.checked_normalized().unwrap();
            assert_eq!(direct, checked);
            assert!((direct.length() - 1.0).abs() < 1e-15, "{vector:?}: {direct:?}");
            assert_eq!(direct.x.is_sign_negative(), vector.x.is_sign_negative());
            assert_eq!(direct.y.is_sign_negative(), vector.y.is_sign_negative());
        }
    }

    #[test]
    fn checked_edges() {
        assert_eq!(Vec2::ZERO.checked_normalized().unwrap_err().kind, NumericErrorKind::Domain);
        assert_eq!(
            Vec2::new(f64::MAX, f64::MAX).checked_dot(Vec2::new(2.0, -2.0)).unwrap_err().kind,
            NumericErrorKind::Range
        );
        assert_eq!(Vec2::new(1e200, 0.0).length(), 1e200);
        assert_eq!(Vec2::new(-0.0, -0.0).length().to_bits(), 0);
        let huge = Vec2::new(f64::MAX, f64::MAX);
        assert_eq!(huge.length(), f64::INFINITY);
        assert_eq!(huge.checked_length().unwrap_err().kind, NumericErrorKind::Range);
        assert!(Vec2::new(f64::NAN, 1.0).length().is_nan());
        assert_eq!(Vec2::new(f64::INFINITY, f64::NAN).length(), f64::INFINITY);
        let tiny = f64::from_bits(1);
        assert_eq!(Vec2::new(tiny, 0.0).length().to_bits(), tiny.to_bits());
        assert_eq!(Vec2::new(f64::NAN, 1.0).checked_length().unwrap_err().argument, Some(0));
        assert_eq!(
            Vec2::new(1.0, 1.0).checked_div(0.0).unwrap_err().kind,
            NumericErrorKind::DivisionByZero
        );
    }
}
