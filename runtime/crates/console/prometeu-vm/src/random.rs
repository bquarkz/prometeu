//! PCG-XSL-RR 128/64 setseq. No host entropy or floating arithmetic.
use crate::numeric;
use prometeu_bytecode::TRAP_RANDOM_REJECTION_LIMIT;

const MULTIPLIER: u128 = 0x2360_ED05_1FC6_5DA4_4385_DF64_9FCC_F645;
pub(crate) const INCREMENT: u128 = 109;
pub(crate) const MAX_ATTEMPTS: u32 = 64;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Pcg64 {
    pub state: u128,
    pub inc: u128,
}
impl Pcg64 {
    pub fn new(seed: i64) -> Self {
        let bits = u128::from(seed as u64);
        Self {
            state: bits.wrapping_add(INCREMENT).wrapping_mul(MULTIPLIER).wrapping_add(INCREMENT),
            inc: INCREMENT,
        }
    }
    pub fn next(&mut self) -> u64 {
        self.state = self.state.wrapping_mul(MULTIPLIER).wrapping_add(self.inc);
        let x = self.state as u64 ^ (self.state >> 64) as u64;
        x.rotate_right((self.state >> 122) as u32)
    }
}

pub(crate) fn float_word(word: u64) -> f64 {
    // k <= 2^53-1 is exactly representable; dividing by 2^53 is exact.
    numeric::div(numeric::from_i64((word >> 11) as i64), f64::from_bits(0x4340_0000_0000_0000))
        .expect("finite exact random grid division")
}

/// Bounds were checked by the VM before reservations. The callback performs
/// one charged candidate draw. It can be injected only inside private tests.
pub(crate) fn bounded(min: i64, max: i64, mut draw: impl FnMut() -> u64) -> Result<i64, u32> {
    debug_assert!(min < max);
    let n = (i128::from(max) - i128::from(min)) as u64;
    let threshold = n.wrapping_neg() % n;
    for _ in 0..MAX_ATTEMPTS {
        let word = draw();
        if word >= threshold {
            return Ok((i128::from(min) + i128::from(word % n)) as i64);
        }
    }
    Err(TRAP_RANDOM_REJECTION_LIMIT)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_rotation_state_and_float_endpoints() {
        let mut p = Pcg64 { state: 0, inc: INCREMENT };
        assert_eq!(p.next(), 109);
        assert_eq!(float_word(0).to_bits(), 0);
        assert_eq!(float_word(u64::MAX).to_bits(), 0x3fef_ffff_ffff_ffff);
    }

    #[test]
    fn threshold_boundaries_full_width_and_unit_consumption() {
        for (min, max) in [(0, 1), (-3, 3), (i64::MIN, i64::MAX), (-1, i64::MAX)] {
            let n = (i128::from(max) - i128::from(min)) as u64;
            let threshold = n.wrapping_neg() % n;
            let mut attempts = 0;
            let value = bounded(min, max, || {
                attempts += 1;
                if attempts == 1 && threshold > 0 { threshold - 1 } else { threshold }
            })
            .unwrap();
            assert_eq!(attempts, if threshold > 0 { 2 } else { 1 });
            assert_eq!(value, (i128::from(min) + i128::from(threshold % n)) as i64);
        }
    }

    #[test]
    fn sixty_fourth_success_and_cap_are_distinct() {
        let mut n = 0;
        assert_eq!(
            bounded(0, 3, || {
                n += 1;
                if n == 64 { 1 } else { 0 }
            }),
            Ok(1)
        );
        assert_eq!(n, 64);
        n = 0;
        assert_eq!(
            bounded(0, 3, || {
                n += 1;
                0
            }),
            Err(TRAP_RANDOM_REJECTION_LIMIT)
        );
        assert_eq!(n, 64);
    }
}
