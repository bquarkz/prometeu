//! VM adapters for the shared numerical implementation.
use prometeu_bytecode::{TRAP_DIV_ZERO, TRAP_NON_FINITE, TRAP_NUMERIC_DOMAIN, TRAP_NUMERIC_RANGE};
use prometeu_math::numeric as math;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NumericError {
    pub code: u32,
    pub argument: Option<usize>,
}
impl NumericError {
    pub(crate) fn new(code: u32) -> Self {
        Self { code, argument: None }
    }
}
impl From<math::NumericError> for NumericError {
    fn from(error: math::NumericError) -> Self {
        let code = match error.kind {
            math::NumericErrorKind::DivisionByZero => TRAP_DIV_ZERO,
            math::NumericErrorKind::NonFinite => TRAP_NON_FINITE,
            math::NumericErrorKind::Domain => TRAP_NUMERIC_DOMAIN,
            math::NumericErrorKind::Range => TRAP_NUMERIC_RANGE,
        };
        Self { code, argument: error.argument }
    }
}
pub(crate) type Result<T> = std::result::Result<T, NumericError>;
pub(crate) use math::{PI_BITS, TAU_BITS, finite, from_i64};
macro_rules! wrap {
    ($name:ident($($arg:ident: $ty:ty),*) -> $ret:ty) => {
        pub(crate) fn $name($($arg: $ty),*) -> Result<$ret> {
            math::$name($($arg),*).map_err(Into::into)
        }
    };
}
wrap!(check_inputs(values: &[f64]) -> ());
wrap!(neg(x: f64) -> f64);
pub fn add(a: f64, b: f64) -> Result<f64> {
    math::add(a, b).map_err(Into::into)
}
pub fn sub(a: f64, b: f64) -> Result<f64> {
    math::sub(a, b).map_err(Into::into)
}
wrap!(mul(a: f64, b: f64) -> f64);
wrap!(div(a: f64, b: f64) -> f64);
wrap!(clamp(a: f64, b: f64, c: f64) -> f64);
wrap!(sqrt(x: f64) -> f64);
wrap!(sin(x: f64) -> f64);
wrap!(cos(x: f64) -> f64);
wrap!(atan2(y: f64, x: f64) -> f64);
wrap!(floor(x: f64) -> f64);
wrap!(ceil(x: f64) -> f64);
wrap!(trunc(x: f64) -> f64);
pub fn round(x: f64) -> Result<f64> {
    math::round(x).map_err(Into::into)
}
wrap!(to_i32(x: f64) -> i32);
pub fn to_i64(x: f64, width: u32) -> Result<i64> {
    math::to_integer(x, width).map_err(Into::into)
}
wrap!(cmp(a: f64, b: f64) -> std::cmp::Ordering);
wrap!(abs(x: f64) -> f64);
wrap!(min(a: f64, b: f64) -> f64);
wrap!(max(a: f64, b: f64) -> f64);

fn promoted(value: &prometeu_bytecode::Value) -> Option<f64> {
    use prometeu_bytecode::Value;
    match value {
        Value::Int32(v) => Some(from_i64(i64::from(*v))),
        Value::Int64(v) => Some(from_i64(*v)),
        Value::Float(v) => Some(*v),
        _ => None,
    }
}
pub(crate) fn opcode_binary(
    op: prometeu_bytecode::isa::core::CoreOpCode,
    a: &prometeu_bytecode::Value,
    b: &prometeu_bytecode::Value,
) -> Result<prometeu_bytecode::Value> {
    use prometeu_bytecode::isa::core::CoreOpCode as Op;
    use prometeu_bytecode::{TRAP_TYPE, Value};
    if matches!(a, Value::Float(_)) || matches!(b, Value::Float(_)) {
        let (Some(a), Some(b)) = (promoted(a), promoted(b)) else {
            return Err(NumericError::new(TRAP_TYPE));
        };
        return Ok(Value::Float(match op {
            Op::Add => add(a, b)?,
            Op::Sub => sub(a, b)?,
            Op::Mul => mul(a, b)?,
            Op::Div => div(a, b)?,
            _ => unreachable!(),
        }));
    }
    let (a, b, narrow) = match (a, b) {
        (Value::Int32(a), Value::Int32(b)) => (i64::from(*a), i64::from(*b), true),
        (Value::Int32(a), Value::Int64(b)) => (i64::from(*a), *b, false),
        (Value::Int64(a), Value::Int32(b)) => (*a, i64::from(*b), false),
        (Value::Int64(a), Value::Int64(b)) => (*a, *b, false),
        _ => return Err(NumericError::new(TRAP_TYPE)),
    };
    if op == Op::Div && b == 0 {
        return Err(NumericError::new(TRAP_DIV_ZERO));
    }
    if narrow {
        let (a, b) = (a as i32, b as i32);
        return Ok(Value::Int32(match op {
            Op::Add => a.wrapping_add(b),
            Op::Sub => a.wrapping_sub(b),
            Op::Mul => a.wrapping_mul(b),
            Op::Div => a.wrapping_div(b),
            _ => unreachable!(),
        }));
    }
    Ok(Value::Int64(match op {
        Op::Add => a.wrapping_add(b),
        Op::Sub => a.wrapping_sub(b),
        Op::Mul => a.wrapping_mul(b),
        Op::Div => a.wrapping_div(b),
        _ => unreachable!(),
    }))
}
pub(crate) fn compare_values(
    a: &prometeu_bytecode::Value,
    b: &prometeu_bytecode::Value,
) -> Result<Option<std::cmp::Ordering>> {
    use prometeu_bytecode::Value;
    if matches!(a, Value::Float(_)) || matches!(b, Value::Float(_)) {
        let (Some(a), Some(b)) = (promoted(a), promoted(b)) else {
            return Ok(None);
        };
        check_inputs(&[a, b])?;
        Ok(Some(cmp(a, b)?))
    } else {
        Ok(a.partial_cmp(b))
    }
}
pub(crate) fn equal_values(
    a: &prometeu_bytecode::Value,
    b: &prometeu_bytecode::Value,
) -> Result<bool> {
    use prometeu_bytecode::Value;
    if matches!(a, Value::Float(_)) || matches!(b, Value::Float(_)) {
        Ok(compare_values(a, b)? == Some(std::cmp::Ordering::Equal))
    } else {
        Ok(a == b)
    }
}
