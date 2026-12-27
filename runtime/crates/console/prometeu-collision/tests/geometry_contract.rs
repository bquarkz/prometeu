use prometeu_collision::geometry::{
    Aabb, Convex, ConvexPolygon, Geometry, HCapsule, Polygon, Shape, Triangle, VCapsule,
};
use prometeu_math::{Vec2, numeric::NumericErrorKind as Kind};

#[test]
fn both_capsule_axes_distinguish_zero_collapsed_and_overflowing_spines() {
    let zero_h = HCapsule::new(Vec2::ZERO, 0.0, 1.0);
    let zero_v = VCapsule::new(Vec2::ZERO, 0.0, 1.0);
    assert!(zero_h.spine().is_none() && zero_v.spine().is_none());
    assert_eq!(zero_h.checked_spine(), Ok(None));
    assert_eq!(zero_v.checked_spine(), Ok(None));
    let h = HCapsule::new(Vec2::new(f64::MAX, 0.0), f64::MAX, 1.0);
    let v = VCapsule::new(Vec2::new(0.0, f64::MAX), f64::MAX, 1.0);
    assert!(h.spine().unwrap().end().x.is_infinite());
    assert!(v.spine().unwrap().end().y.is_infinite());
    assert_eq!(h.checked_spine().unwrap_err().kind, Kind::Range);
    assert_eq!(v.checked_spine().unwrap_err().kind, Kind::Range);
    let collapsed = HCapsule::new(Vec2::new(f64::MAX, 0.0), 1.0, 1.0);
    let segment = collapsed.spine().unwrap();
    assert_eq!(segment.start(), segment.end());
    assert_eq!(collapsed.checked_spine().unwrap_err().kind, Kind::Range);
}

#[test]
fn checked_bounds_reject_nonfinite_boxes_from_both_direct_constructors() {
    for bounds in [
        Aabb::from_position_size(Vec2::new(f64::MAX, 0.0), Vec2::new(f64::MAX, 0.0)),
        Aabb::from_center(Vec2::new(-f64::MAX, 0.0), Vec2::new(f64::MAX, 1.0)),
    ] {
        let shape = Shape::Aabb(bounds);
        assert_eq!(shape.checked_bounds().unwrap_err().kind, Kind::NonFinite);
        assert_eq!(shape.checked_swept_bounds(Vec2::ZERO).unwrap_err().kind, Kind::NonFinite);
    }
    assert_eq!(
        Aabb::checked_from_center(Vec2::ZERO, Vec2::new(-1.0, 1.0)).unwrap_err().kind,
        Kind::Domain
    );
    assert_eq!(
        Aabb::checked_from_position_size(Vec2::ZERO, Vec2::new(1.0, -1.0)).unwrap_err().kind,
        Kind::Domain
    );
}

#[test]
fn direct_and_checked_polygon_queries_agree_and_invalid_points_are_rejected() {
    let vertices = [Vec2::ZERO, Vec2::new(4.0, 0.0), Vec2::new(0.0, 3.0)];
    let triangle = Triangle::new(vertices[0], vertices[1], vertices[2]).unwrap();
    let polygon = ConvexPolygon::new(&vertices).unwrap();
    for point in [Vec2::new(0.5, 0.5), Vec2::new(4.0, 0.0), Vec2::new(4.0, 4.0)] {
        assert_eq!(triangle.contains(point), triangle.checked_contains(point).unwrap());
        assert_eq!(polygon.contains(point), polygon.checked_contains(point).unwrap());
        assert_eq!(triangle.contains(point), polygon.contains(point));
    }
    assert_eq!(triangle.area(), 6.0);
    assert_eq!(polygon.checked_area(), Ok(6.0));
    assert_eq!(triangle.centroid(), triangle.checked_centroid().unwrap());
    assert_eq!(polygon.centroid(), polygon.checked_centroid().unwrap());
    assert_eq!(
        triangle.checked_contains(Vec2::new(f64::NAN, 0.0)).unwrap_err().kind,
        Kind::NonFinite
    );
    assert_eq!(
        polygon.checked_contains(Vec2::new(0.0, f64::INFINITY)).unwrap_err().kind,
        Kind::NonFinite
    );
}
