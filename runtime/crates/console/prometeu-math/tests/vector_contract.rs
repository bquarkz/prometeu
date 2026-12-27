use prometeu_math::{Vec2, numeric::NumericErrorKind as Kind};

#[test]
fn normalization_handles_subnormal_boundaries_and_signs() {
    let tiny = f64::from_bits(1);
    let largest_subnormal = f64::from_bits(0x000f_ffff_ffff_ffff);
    for magnitude in [tiny, tiny * 2.0, largest_subnormal, f64::MIN_POSITIVE] {
        for (x, y) in [(magnitude, magnitude), (-magnitude, magnitude), (magnitude, -magnitude)] {
            let vector = Vec2::new(x, y);
            let result = vector.checked_normalized().unwrap();
            assert!((result.length() - 1.0).abs() < 1e-14, "{vector:?}: {result:?}");
            assert_eq!(result.x.is_sign_negative(), x.is_sign_negative());
            assert_eq!(result.y.is_sign_negative(), y.is_sign_negative());
            assert_eq!(vector.normalized(), result);
        }
    }
    assert_eq!(Vec2::new(-0.0, 0.0).checked_normalized().unwrap_err().kind, Kind::Domain);
    assert_eq!(Vec2::new(-0.0, 0.0).normalized(), Vec2::ZERO);
}

#[test]
fn checked_vector_operations_report_the_first_nonfinite_input_before_other_errors() {
    let cases = [
        (Vec2::new(f64::NAN, f64::INFINITY), Vec2::new(1.0, 2.0), 0),
        (Vec2::new(1.0, f64::INFINITY), Vec2::new(f64::NAN, 2.0), 1),
        (Vec2::new(1.0, 2.0), Vec2::new(f64::NAN, f64::INFINITY), 2),
        (Vec2::new(1.0, 2.0), Vec2::new(3.0, f64::NEG_INFINITY), 3),
    ];
    for (a, b, index) in cases {
        for error in [
            a.checked_add(b).unwrap_err(),
            a.checked_sub(b).unwrap_err(),
            a.checked_dot(b).unwrap_err(),
            a.checked_cross(b).unwrap_err(),
        ] {
            assert_eq!((error.kind, error.argument), (Kind::NonFinite, Some(index)));
        }
    }
    let error = Vec2::new(f64::NAN, 1.0).checked_div(0.0).unwrap_err();
    assert_eq!((error.kind, error.argument), (Kind::NonFinite, Some(0)));
    assert_eq!(Vec2::new(1.0, 2.0).checked_div(-0.0).unwrap_err().kind, Kind::DivisionByZero);
}

#[test]
fn checked_overflow_and_ieee_fallback_are_distinct() {
    let large = Vec2::new(f64::MAX, f64::MAX);
    let other = Vec2::new(2.0, -2.0);
    assert_eq!(large.checked_dot(other).unwrap_err().kind, Kind::Range);
    assert!(large.dot(other).is_nan());
    assert_eq!(large.checked_cross(other).unwrap_err().kind, Kind::Range);
    assert!(large.cross(other).is_infinite());
    assert_eq!(large.checked_normalized().unwrap_err().kind, Kind::Range);
    assert!((large.normalized().length() - 1.0).abs() < 1e-15);
    let error = Vec2::new(f64::MAX, 0.0).checked_distance(Vec2::new(-f64::MAX, 0.0)).unwrap_err();
    assert_eq!(error.kind, Kind::Range);
}
