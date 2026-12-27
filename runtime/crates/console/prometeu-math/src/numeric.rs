//! Canonical binary64 adapter. Host f64 is a bit carrier only; arithmetic and
//! comparisons use SoftF64. Integer conversions and ties-even rounding use bits.
use fpmath::SoftF64 as F;

pub const PI_BITS: u64 = 0x4009_21fb_5444_2d18;
pub const TAU_BITS: u64 = 0x4019_21fb_5444_2d18;
const PI_2_BITS: u64 = 0x3ff9_21fb_5444_2d18;
const SIGN: u64 = 1 << 63;
const MAG: u64 = !SIGN;
const EXP: u64 = 0x7ff0_0000_0000_0000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NumericErrorKind {
    DivisionByZero,
    NonFinite,
    Domain,
    Range,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NumericError {
    pub kind: NumericErrorKind,
    pub argument: Option<usize>,
}
impl NumericError {
    pub fn new(kind: NumericErrorKind) -> Self {
        Self { kind, argument: None }
    }
}
pub type Result<T> = std::result::Result<T, NumericError>;

pub fn finite(x: f64) -> bool {
    x.to_bits() & EXP != EXP
}
pub fn check_inputs(values: &[f64]) -> Result<()> {
    for (argument, &value) in values.iter().enumerate() {
        if !finite(value) {
            return Err(NumericError {
                kind: NumericErrorKind::NonFinite,
                argument: Some(argument),
            });
        }
    }
    Ok(())
}
fn soft(x: f64) -> F {
    F::from_bits(x.to_bits())
}
fn output(x: F) -> Result<f64> {
    let bits = x.to_bits();
    if bits & EXP == EXP {
        Err(NumericError::new(NumericErrorKind::Range))
    } else {
        Ok(f64::from_bits(bits))
    }
}
pub fn zero(x: f64) -> bool {
    x.to_bits() & MAG == 0
}
fn cmp_unchecked(a: f64, b: f64) -> std::cmp::Ordering {
    // All callers check finitude first. Both zeros compare equal.
    soft(a).partial_cmp(&soft(b)).expect("finite binary64 comparison")
}
fn abs_unchecked(x: f64) -> f64 {
    f64::from_bits(x.to_bits() & MAG)
}
pub fn neg(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    Ok(f64::from_bits(x.to_bits() ^ SIGN))
}
fn min_unchecked(a: f64, b: f64) -> f64 {
    if zero(a) && zero(b) {
        f64::from_bits(a.to_bits() | b.to_bits())
    } else if cmp_unchecked(a, b).is_gt() {
        b
    } else {
        a
    }
}
fn max_unchecked(a: f64, b: f64) -> f64 {
    if zero(a) && zero(b) {
        f64::from_bits(a.to_bits() & b.to_bits())
    } else if cmp_unchecked(a, b).is_lt() {
        b
    } else {
        a
    }
}
/// Compare finite binary64 values, treating both signed zeros as equal.
pub fn cmp(a: f64, b: f64) -> Result<std::cmp::Ordering> {
    check_inputs(&[a, b])?;
    Ok(cmp_unchecked(a, b))
}
pub fn abs(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    Ok(abs_unchecked(x))
}
pub fn min(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    Ok(min_unchecked(a, b))
}
pub fn max(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    Ok(max_unchecked(a, b))
}
pub fn min_i64(a: i64, b: i64) -> i64 {
    a.min(b)
}
pub fn max_i64(a: i64, b: i64) -> i64 {
    a.max(b)
}
pub fn i64_to_i32(value: i64) -> Result<i32> {
    i32::try_from(value).map_err(|_| NumericError::new(NumericErrorKind::Range))
}
/// Checked integer clamp shared by intrinsic adapters and native consumers.
pub fn clamp_i64(value: i64, lo: i64, hi: i64) -> Result<i64> {
    if lo > hi {
        return Err(NumericError::new(NumericErrorKind::Domain));
    }
    Ok(value.clamp(lo, hi))
}
pub fn abs_i32(value: i32) -> Result<i32> {
    value.checked_abs().ok_or_else(|| NumericError::new(NumericErrorKind::Range))
}
pub fn abs_i64(value: i64) -> Result<i64> {
    value.checked_abs().ok_or_else(|| NumericError::new(NumericErrorKind::Range))
}
pub fn clamp(value: f64, lo: f64, hi: f64) -> Result<f64> {
    check_inputs(&[value, lo, hi])?;
    if cmp_unchecked(lo, hi).is_gt() {
        return Err(NumericError::new(NumericErrorKind::Domain));
    }
    Ok(min_unchecked(max_unchecked(value, lo), hi))
}
pub fn add(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    output(soft(a) + soft(b))
}
pub fn sub(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    output(soft(a) - soft(b))
}
pub fn mul(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    output(soft(a) * soft(b))
}
pub fn div(a: f64, b: f64) -> Result<f64> {
    check_inputs(&[a, b])?;
    if zero(b) {
        return Err(NumericError::new(NumericErrorKind::DivisionByZero));
    }
    output(soft(a) / soft(b))
}
pub fn sqrt(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    if !zero(x) && x.to_bits() & SIGN != 0 {
        return Err(NumericError::new(NumericErrorKind::Domain));
    }
    output(fpmath::sqrt(soft(x)))
}
pub fn sin(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    output(fpmath::sin(soft(x)))
}
pub fn cos(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    output(fpmath::cos(soft(x)))
}
pub fn atan2(y: f64, x: f64) -> Result<f64> {
    check_inputs(&[y, x])?;
    let sign_y = y.to_bits() & SIGN;
    if zero(y) {
        if zero(x) {
            return Err(NumericError::new(NumericErrorKind::Domain));
        }
        return Ok(f64::from_bits(sign_y | if x.to_bits() & SIGN != 0 { PI_BITS } else { 0 }));
    }
    if zero(x) {
        return Ok(f64::from_bits(sign_y | PI_2_BITS));
    }
    output(fpmath::atan2(soft(y), soft(x)))
}
pub fn floor(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    output(fpmath::floor(soft(x)))
}
pub fn ceil(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    output(fpmath::ceil(soft(x)))
}
pub fn trunc(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    output(fpmath::trunc(soft(x)))
}
pub fn round(x: f64) -> Result<f64> {
    check_inputs(&[x])?;
    let bits = x.to_bits();
    let sign = bits & SIGN;
    let magnitude = bits & MAG;
    let exponent = ((magnitude >> 52) as i32) - 1023;
    let rounded = if exponent >= 52 {
        magnitude
    } else if exponent < -1 {
        0
    } else if exponent == -1 {
        // Exactly +/-0.5 ties to signed zero, all larger magnitudes to +/-1.
        if magnitude == 0x3fe0_0000_0000_0000 { 0 } else { 0x3ff0_0000_0000_0000 }
    } else {
        let shift = 52 - exponent;
        let unit = 1u64 << shift;
        let remainder = magnitude & (unit - 1);
        let half = unit >> 1;
        let integral = magnitude & !(unit - 1);
        integral
            + if remainder > half || (remainder == half && integral & unit != 0) { unit } else { 0 }
    };
    Ok(f64::from_bits(sign | rounded))
}

pub fn from_i64(value: i64) -> f64 {
    let magnitude = value.unsigned_abs();
    if magnitude == 0 {
        return f64::from_bits(0);
    }
    let sign = if value < 0 { SIGN } else { 0 };
    let mut exponent = 63 - magnitude.leading_zeros();
    let mut significand = if exponent <= 52 {
        magnitude << (52 - exponent)
    } else {
        let shift = exponent - 52;
        let unit = 1u64 << shift;
        let mut sig = magnitude >> shift;
        let rem = magnitude & (unit - 1);
        if rem > unit / 2 || (rem == unit / 2 && sig & 1 != 0) {
            sig += 1;
        }
        sig
    };
    if significand == 1u64 << 53 {
        significand >>= 1;
        exponent += 1;
    }
    f64::from_bits(sign | (u64::from(exponent + 1023) << 52) | (significand & ((1 << 52) - 1)))
}
pub fn to_integer(x: f64, width: u32) -> Result<i64> {
    if !(1..=64).contains(&width) {
        return Err(NumericError::new(NumericErrorKind::Domain));
    }
    check_inputs(&[x])?;
    let bits = x.to_bits();
    let exponent = ((bits & EXP) >> 52) as i32 - 1023;
    if exponent < 0 {
        return Ok(0);
    }
    if exponent > 63 {
        return Err(NumericError::new(NumericErrorKind::Range));
    }
    let significand = (bits & ((1 << 52) - 1)) | (1 << 52);
    let magnitude = if exponent >= 52 {
        significand << (exponent - 52)
    } else {
        significand >> (52 - exponent)
    };
    let negative = bits & SIGN != 0;
    let limit = 1u64 << (width - 1);
    if magnitude > limit || (magnitude == limit && !negative) {
        return Err(NumericError::new(NumericErrorKind::Range));
    }
    // unsigned magnitude handles exactly -2^63 without an intermediate overflow.
    Ok(if negative { magnitude.wrapping_neg() as i64 } else { magnitude as i64 })
}

pub fn to_i32(x: f64) -> Result<i32> {
    Ok(to_integer(x, 32)? as i32)
}
pub fn to_i64(x: f64) -> Result<i64> {
    to_integer(x, 64)
}
pub(crate) fn dot(a: [f64; 4]) -> Result<f64> {
    check_inputs(&a)?;
    let p1 = mul(a[0], a[2])?;
    let p2 = mul(a[1], a[3])?;
    add(p1, p2)
}
pub(crate) fn length(x: f64, y: f64) -> Result<f64> {
    check_inputs(&[x, y])?;
    let ax = abs_unchecked(x);
    let ay = abs_unchecked(y);
    let m = max_unchecked(ax, ay);
    let n = min_unchecked(ax, ay);
    if zero(m) {
        return Ok(f64::from_bits(0));
    }
    let r = div(n, m)?;
    let q = mul(r, r)?;
    let s = add(f64::from_bits(0x3ff0_0000_0000_0000), q)?;
    let t = sqrt(s)?;
    mul(m, t)
}
