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

    pub fn dot(&self, other: Vec2) -> f64 {
        self.x * other.x + self.y * other.y
    }

    pub fn cross(&self, other: Vec2) -> f64 {
        self.x * other.y - self.y * other.x
    }

    pub fn length_squared(&self) -> f64 {
        self.dot(*self)
    }

    pub fn length(&self) -> f64 {
        self.length_squared().sqrt()
    }
}

use std::ops::{Add, Sub, Mul, Div};

impl Add for Vec2 {
    type Output = Self;

    fn add(self, rhs: Self) -> Self::Output {
        Self::new(
            self.x + rhs.x,
            self.y + rhs.y,
        )
    }
}

impl Sub for Vec2 {
    type Output = Self;

    fn sub(self, rhs: Self) -> Self::Output {
        Self::new(
            self.x - rhs.x,
            self.y - rhs.y,
        )
    }
}

impl Mul<f64> for Vec2 {
    type Output = Self;

    fn mul(self, rhs: f64) -> Self::Output {
        Self::new(
            self.x * rhs,
            self.y * rhs,
        )
    }
}

impl Div<f64> for Vec2 {
    type Output = Self;

    fn div(self, rhs: f64) -> Self::Output {
        Self::new(
            self.x / rhs,
            self.y / rhs,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::mem::{align_of, size_of};

    #[test]
    fn vec2_layout() {
        assert_eq!(size_of::<Vec2>(), 16);
        assert_eq!(align_of::<Vec2>(), 8);
    }

    #[test]
    fn addition() {
        let a = Vec2::new(10.0, 20.0);
        let b = Vec2::new(2.0, 4.0);

        assert_eq!(a + b, Vec2::new(12.0, 24.0));
    }

    #[test]
    fn subtraction() {
        let a = Vec2::new(10.0, 20.0);
        let b = Vec2::new(2.0, 4.0);

        assert_eq!(a - b, Vec2::new(8.0, 16.0));
    }

    #[test]
    fn scalar_multiplication() {
        let a = Vec2::new(10.0, 20.0);

        assert_eq!(a * 2.0, Vec2::new(20.0, 40.0));
    }

    #[test]
    fn scalar_division() {
        let a = Vec2::new(10.0, 20.0);

        assert_eq!(a / 2.0, Vec2::new(5.0, 10.0));
    }

    #[test]
    fn vector_length() {
        let a = Vec2::new(3.0, 4.0);

        assert_eq!(a.length_squared(), 25.0);
        assert_eq!(a.length(), 5.0);
    }

    #[test]
    fn cross_product() {
        let a = Vec2::new(1.0, 0.0);
        let b = Vec2::new(0.0, 1.0);

        assert_eq!(a.cross(b), 1.0);
        assert_eq!(b.cross(a), -1.0);
    }

    #[test]
    fn cross_product_collinear() {
        let a = Vec2::new(2.0, 3.0);
        let b = Vec2::new(4.0, 6.0);

        assert_eq!(a.cross(b), 0.0);
    }

    #[test]
    fn cross_product_with_zero() {
        let a = Vec2::new(3.0, 4.0);

        assert_eq!(a.cross(Vec2::ZERO), 0.0);
        assert_eq!(Vec2::ZERO.cross(a), 0.0);
    }
}