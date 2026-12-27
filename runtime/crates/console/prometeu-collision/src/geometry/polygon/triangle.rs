use super::Polygon;
use crate::geometry::{Aabb, Convex, Geometry};
use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Triangle {
    vertices: [Vec2; 3],
}

impl Triangle {
    pub fn new(a: Vec2, b: Vec2, c: Vec2) -> Result<Self> {
        let vertices = [a, b, c];

        numeric::check_inputs(&[a.x, a.y, b.x, b.y, c.x, c.y])?;

        let cross = b.checked_sub(a)?.checked_cross(c.checked_sub(a)?)?;

        if cross <= 0.0 {
            return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
        }

        Ok(Self { vertices })
    }

    pub fn a(&self) -> Vec2 {
        self.vertices[0]
    }

    pub fn b(&self) -> Vec2 {
        self.vertices[1]
    }

    pub fn c(&self) -> Vec2 {
        self.vertices[2]
    }
}

impl Polygon for Triangle {
    fn vertices(&self) -> &[Vec2] {
        &self.vertices
    }

    fn checked_signed_area(&self) -> Result<f64> {
        numeric::mul(
            self.b().checked_sub(self.a())?.checked_cross(self.c().checked_sub(self.a())?)?,
            0.5,
        )
    }

    fn checked_centroid(&self) -> Result<Vec2> {
        let origin = self.a();
        origin.checked_add(
            self.b()
                .checked_sub(origin)?
                .checked_add(self.c().checked_sub(origin)?)?
                .checked_div(3.0)?,
        )
    }
}

impl Geometry for Triangle {
    fn bounds(&self) -> Aabb {
        self.vertex_bounds()
    }
    fn translated(&self, delta: Vec2) -> Self {
        Self { vertices: self.vertices.map(|v| v + delta) }
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        for vertex in self.vertices() {
            numeric::check_inputs(&[vertex.x, vertex.y])?;
        }
        Ok(self.vertex_bounds())
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        Self::new(
            self.a().checked_add(delta)?,
            self.b().checked_add(delta)?,
            self.c().checked_add(delta)?,
        )
    }
}

impl Convex for Triangle {}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geometry::{ConvexPolygon, Segment};

    const EPSILON: f64 = 1e-10;

    fn assert_scalar_eq(actual: f64, expected: f64) {
        assert!((actual - expected).abs() <= EPSILON, "Expected {expected}, got {actual}");
    }

    fn assert_vec2_eq(actual: Vec2, expected: Vec2) {
        assert_scalar_eq(actual.x, expected.x);
        assert_scalar_eq(actual.y, expected.y);
    }

    fn triangle() -> Triangle {
        Triangle::new(Vec2::new(0.0, 0.0), Vec2::new(12.0, 0.0), Vec2::new(0.0, 6.0)).unwrap()
    }

    fn ramp() -> Triangle {
        Triangle::new(Vec2::new(0.0, 10.0), Vec2::new(20.0, 0.0), Vec2::new(20.0, 10.0)).unwrap()
    }

    #[test]
    fn direct_polygon_queries_and_checked_extremes() {
        let triangle = triangle();
        assert_eq!(triangle.area(), 36.0);
        assert!(triangle.contains(triangle.centroid()));
        assert_eq!(triangle.normals().count(), 3);
        let moved = triangle.translated(Vec2::new(f64::MAX, 0.0));
        assert!(moved.checked_translated(Vec2::new(f64::MAX, 0.0)).is_err());
    }

    #[test]
    fn properties() {
        let triangle = triangle();

        assert_eq!(triangle.a(), Vec2::ZERO);
        assert_eq!(triangle.b(), Vec2::new(12.0, 0.0));
        assert_eq!(triangle.c(), Vec2::new(0.0, 6.0));

        assert_eq!(triangle.vertex_count(), 3);
        assert_eq!(triangle.edge_count(), 3);
        assert_eq!(triangle.vertices().len(), 3);
    }

    #[test]
    fn edges() {
        let triangle = triangle();

        let expected = [
            Segment::new(triangle.a(), triangle.b()),
            Segment::new(triangle.b(), triangle.c()),
            Segment::new(triangle.c(), triangle.a()),
        ];

        assert_eq!(triangle.edges().count(), expected.len());

        for (edge, expected) in triangle.edges().zip(expected) {
            assert_eq!(edge, expected);
        }
    }

    #[test]
    fn outward_normals() {
        let triangle = triangle();
        let centroid = triangle.checked_centroid().unwrap();

        for edge in triangle.edges() {
            let relative = centroid.checked_sub(edge.start()).unwrap();

            assert!(edge.checked_normal().unwrap().dot(relative) < 0.0);
        }
    }

    #[test]
    fn normals_are_unit_vectors() {
        for normal in triangle().checked_normals().map(Result::unwrap) {
            assert_scalar_eq(normal.length(), 1.0);
        }
    }

    #[test]
    fn normals_are_perpendicular_to_edges() {
        for edge in triangle().edges() {
            assert_scalar_eq(
                edge.checked_normal().unwrap().dot(edge.checked_tangent().unwrap()),
                0.0,
            );
        }
    }

    #[test]
    fn area() {
        assert_scalar_eq(triangle().checked_area().unwrap(), 36.0);
        assert_scalar_eq(ramp().checked_area().unwrap(), 100.0);
    }

    #[test]
    fn signed_area_is_positive() {
        assert!(triangle().checked_signed_area().unwrap() > 0.0);
        assert!(ramp().checked_signed_area().unwrap() > 0.0);
    }

    #[test]
    fn centroid() {
        assert_vec2_eq(triangle().checked_centroid().unwrap(), Vec2::new(4.0, 2.0));
    }

    #[test]
    fn centroid_is_inside_triangle() {
        for triangle in [triangle(), ramp()] {
            assert!(triangle.checked_contains(triangle.checked_centroid().unwrap()).unwrap());
        }
    }

    #[test]
    fn contains_interior() {
        let triangle = triangle();

        assert!(triangle.checked_contains(Vec2::new(2.0, 2.0)).unwrap());
        assert!(triangle.checked_contains(Vec2::new(1.0, 1.0)).unwrap());
    }

    #[test]
    fn contains_vertices() {
        let triangle = triangle();

        for vertex in triangle.vertices() {
            assert!(triangle.checked_contains(*vertex).unwrap());
        }
    }

    #[test]
    fn contains_edges() {
        let triangle = triangle();

        for edge in triangle.edges() {
            assert!(triangle.checked_contains(edge.checked_point_at(0.5).unwrap()).unwrap());
        }
    }

    #[test]
    fn excludes_exterior() {
        let triangle = triangle();

        let points = [
            Vec2::new(-1.0, 0.0),
            Vec2::new(0.0, -1.0),
            Vec2::new(12.0, 6.0),
            Vec2::new(10.0, 5.0),
        ];

        for point in points {
            assert!(!triangle.checked_contains(point).unwrap());
        }
    }

    #[test]
    fn bounds() {
        let bounds = triangle().checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::ZERO);
        assert_eq!(bounds.max(), Vec2::new(12.0, 6.0));
    }

    #[test]
    fn bounds_are_not_the_triangle() {
        let triangle = triangle();
        let point = Vec2::new(10.0, 5.0);

        assert!(triangle.checked_bounds().unwrap().contains(point));
        assert!(!triangle.checked_contains(point).unwrap());
    }

    #[test]
    fn translation() {
        let triangle = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = triangle.checked_translated(delta).unwrap();

        for index in 0..triangle.vertex_count() {
            assert_eq!(
                translated.vertex(index),
                triangle.vertex(index).checked_add(delta).unwrap(),
            );
        }
    }

    #[test]
    fn translation_preserves_geometry() {
        let triangle = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = triangle.checked_translated(delta).unwrap();

        assert_scalar_eq(translated.checked_area().unwrap(), triangle.checked_area().unwrap());

        assert_vec2_eq(
            translated.checked_centroid().unwrap(),
            triangle.checked_centroid().unwrap().checked_add(delta).unwrap(),
        );

        assert_eq!(
            translated.checked_bounds().unwrap(),
            triangle.checked_bounds().unwrap().checked_translated(delta).unwrap(),
        );

        for index in 0..triangle.edge_count() {
            assert_vec2_eq(
                translated.checked_normal(index).unwrap(),
                triangle.checked_normal(index).unwrap(),
            );
        }
    }

    #[test]
    fn zero_translation_preserves_triangle() {
        let triangle = triangle();

        assert_eq!(triangle.checked_translated(Vec2::ZERO).unwrap(), triangle,);
    }

    #[test]
    fn large_translation_preserves_area() {
        let triangle = triangle();

        let translated = triangle.checked_translated(Vec2::new(1e9, -1e9)).unwrap();

        assert_scalar_eq(translated.checked_area().unwrap(), triangle.checked_area().unwrap());
    }

    #[test]
    fn swept_bounds() {
        let bounds = triangle().checked_swept_bounds(Vec2::new(10.0, -5.0)).unwrap();

        assert_eq!(bounds.min(), Vec2::new(0.0, -5.0));
        assert_eq!(bounds.max(), Vec2::new(22.0, 6.0));
    }

    #[test]
    fn rejects_collinear_vertices() {
        assert_eq!(
            Triangle::new(Vec2::ZERO, Vec2::new(5.0, 5.0), Vec2::new(10.0, 10.0)).unwrap_err().kind,
            numeric::NumericErrorKind::Domain
        );
    }

    #[test]
    fn rejects_duplicate_vertices() {
        assert_eq!(
            Triangle::new(Vec2::ZERO, Vec2::ZERO, Vec2::new(10.0, 10.0)).unwrap_err().kind,
            numeric::NumericErrorKind::Domain
        );
    }

    #[test]
    fn rejects_counterclockwise_winding() {
        assert_eq!(
            Triangle::new(Vec2::ZERO, Vec2::new(0.0, 6.0), Vec2::new(12.0, 0.0)).unwrap_err().kind,
            numeric::NumericErrorKind::Domain
        );
    }

    #[test]
    #[should_panic]
    fn rejects_nan_coordinates() {
        Triangle::new(Vec2::ZERO, Vec2::new(f64::NAN, 0.0), Vec2::new(0.0, 6.0)).unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_infinite_coordinates() {
        Triangle::new(Vec2::ZERO, Vec2::new(f64::INFINITY, 0.0), Vec2::new(0.0, 6.0)).unwrap();
    }

    #[test]
    fn equivalent_to_convex_polygon() {
        for triangle in [triangle(), ramp()] {
            let polygon = ConvexPolygon::new(triangle.vertices()).unwrap();

            assert_eq!(triangle.checked_bounds().unwrap(), polygon.checked_bounds().unwrap());

            assert_scalar_eq(triangle.checked_area().unwrap(), polygon.checked_area().unwrap());

            assert_vec2_eq(
                triangle.checked_centroid().unwrap(),
                polygon.checked_centroid().unwrap(),
            );

            for index in 0..triangle.edge_count() {
                assert_eq!(triangle.edge(index), polygon.edge(index),);

                assert_vec2_eq(
                    triangle.checked_normal(index).unwrap(),
                    polygon.checked_normal(index).unwrap(),
                );
            }

            for x in -5..=25 {
                for y in -5..=15 {
                    let point = Vec2::new(f64::from(x), f64::from(y));

                    assert_eq!(
                        triangle.checked_contains(point).unwrap(),
                        polygon.checked_contains(point).unwrap(),
                        "Mismatch at {point:?}",
                    );
                }
            }
        }
    }
}
