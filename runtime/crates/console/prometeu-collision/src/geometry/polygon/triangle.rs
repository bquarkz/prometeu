use super::Polygon;
use crate::geometry::{Aabb, Convex, Geometry};
use prometeu_math::Vec2;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Triangle {
    vertices: [Vec2; 3],
}

impl Triangle {
    pub fn new(a: Vec2, b: Vec2, c: Vec2) -> Self {
        let vertices = [a, b, c];

        for vertex in &vertices {
            assert!(vertex.x.is_finite());
            assert!(vertex.y.is_finite());
        }

        let cross = (b - a).cross(c - a);

        assert!(cross.is_finite() && cross > 0.0, "Triangle must be non-degenerate and clockwise");

        Self { vertices }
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

    fn signed_area(&self) -> f64 {
        (self.b() - self.a()).cross(self.c() - self.a()) * 0.5
    }

    fn centroid(&self) -> Vec2 {
        let origin = self.a();

        origin + ((self.b() - origin) + (self.c() - origin)) / 3.0
    }
}

impl Geometry for Triangle {
    fn bounds(&self) -> Aabb {
        self.vertex_bounds()
    }

    fn translated(&self, delta: Vec2) -> Self {
        Self::new(self.a() + delta, self.b() + delta, self.c() + delta)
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
        Triangle::new(Vec2::new(0.0, 0.0), Vec2::new(12.0, 0.0), Vec2::new(0.0, 6.0))
    }

    fn ramp() -> Triangle {
        Triangle::new(Vec2::new(0.0, 10.0), Vec2::new(20.0, 0.0), Vec2::new(20.0, 10.0))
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
        let centroid = triangle.centroid();

        for edge in triangle.edges() {
            let relative = centroid - edge.start();

            assert!(edge.normal().dot(relative) < 0.0);
        }
    }

    #[test]
    fn normals_are_unit_vectors() {
        for normal in triangle().normals() {
            assert_scalar_eq(normal.length(), 1.0);
        }
    }

    #[test]
    fn normals_are_perpendicular_to_edges() {
        for edge in triangle().edges() {
            assert_scalar_eq(edge.normal().dot(edge.tangent()), 0.0);
        }
    }

    #[test]
    fn area() {
        assert_scalar_eq(triangle().area(), 36.0);
        assert_scalar_eq(ramp().area(), 100.0);
    }

    #[test]
    fn signed_area_is_positive() {
        assert!(triangle().signed_area() > 0.0);
        assert!(ramp().signed_area() > 0.0);
    }

    #[test]
    fn centroid() {
        assert_vec2_eq(triangle().centroid(), Vec2::new(4.0, 2.0));
    }

    #[test]
    fn centroid_is_inside_triangle() {
        for triangle in [triangle(), ramp()] {
            assert!(triangle.contains(triangle.centroid()));
        }
    }

    #[test]
    fn contains_interior() {
        let triangle = triangle();

        assert!(triangle.contains(Vec2::new(2.0, 2.0)));
        assert!(triangle.contains(Vec2::new(1.0, 1.0)));
    }

    #[test]
    fn contains_vertices() {
        let triangle = triangle();

        for vertex in triangle.vertices() {
            assert!(triangle.contains(*vertex));
        }
    }

    #[test]
    fn contains_edges() {
        let triangle = triangle();

        for edge in triangle.edges() {
            assert!(triangle.contains(edge.point_at(0.5)));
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
            assert!(!triangle.contains(point));
        }
    }

    #[test]
    fn bounds() {
        let bounds = triangle().bounds();

        assert_eq!(bounds.min(), Vec2::ZERO);
        assert_eq!(bounds.max(), Vec2::new(12.0, 6.0));
    }

    #[test]
    fn bounds_are_not_the_triangle() {
        let triangle = triangle();
        let point = Vec2::new(10.0, 5.0);

        assert!(triangle.bounds().contains(point));
        assert!(!triangle.contains(point));
    }

    #[test]
    fn translation() {
        let triangle = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = triangle.translated(delta);

        for index in 0..triangle.vertex_count() {
            assert_eq!(translated.vertex(index), triangle.vertex(index) + delta,);
        }
    }

    #[test]
    fn translation_preserves_geometry() {
        let triangle = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = triangle.translated(delta);

        assert_scalar_eq(translated.area(), triangle.area());

        assert_vec2_eq(translated.centroid(), triangle.centroid() + delta);

        assert_eq!(translated.bounds(), triangle.bounds().translated(delta),);

        for index in 0..triangle.edge_count() {
            assert_vec2_eq(translated.normal(index), triangle.normal(index));
        }
    }

    #[test]
    fn zero_translation_preserves_triangle() {
        let triangle = triangle();

        assert_eq!(triangle.translated(Vec2::ZERO), triangle,);
    }

    #[test]
    fn large_translation_preserves_area() {
        let triangle = triangle();

        let translated = triangle.translated(Vec2::new(1e9, -1e9));

        assert_scalar_eq(translated.area(), triangle.area());
    }

    #[test]
    fn swept_bounds() {
        let bounds = triangle().swept_bounds(Vec2::new(10.0, -5.0));

        assert_eq!(bounds.min(), Vec2::new(0.0, -5.0));
        assert_eq!(bounds.max(), Vec2::new(22.0, 6.0));
    }

    #[test]
    #[should_panic(expected = "Triangle must be non-degenerate")]
    fn rejects_collinear_vertices() {
        Triangle::new(Vec2::ZERO, Vec2::new(5.0, 5.0), Vec2::new(10.0, 10.0));
    }

    #[test]
    #[should_panic(expected = "Triangle must be non-degenerate")]
    fn rejects_duplicate_vertices() {
        Triangle::new(Vec2::ZERO, Vec2::ZERO, Vec2::new(10.0, 10.0));
    }

    #[test]
    #[should_panic(expected = "Triangle must be non-degenerate")]
    fn rejects_counterclockwise_winding() {
        Triangle::new(Vec2::ZERO, Vec2::new(0.0, 6.0), Vec2::new(12.0, 0.0));
    }

    #[test]
    #[should_panic]
    fn rejects_nan_coordinates() {
        Triangle::new(Vec2::ZERO, Vec2::new(f64::NAN, 0.0), Vec2::new(0.0, 6.0));
    }

    #[test]
    #[should_panic]
    fn rejects_infinite_coordinates() {
        Triangle::new(Vec2::ZERO, Vec2::new(f64::INFINITY, 0.0), Vec2::new(0.0, 6.0));
    }

    #[test]
    fn equivalent_to_convex_polygon() {
        for triangle in [triangle(), ramp()] {
            let polygon = ConvexPolygon::new(triangle.vertices());

            assert_eq!(triangle.bounds(), polygon.bounds());

            assert_scalar_eq(triangle.area(), polygon.area());

            assert_vec2_eq(triangle.centroid(), polygon.centroid());

            for index in 0..triangle.edge_count() {
                assert_eq!(triangle.edge(index), polygon.edge(index),);

                assert_vec2_eq(triangle.normal(index), polygon.normal(index));
            }

            for x in -5..=25 {
                for y in -5..=15 {
                    let point = Vec2::new(f64::from(x), f64::from(y));

                    assert_eq!(
                        triangle.contains(point),
                        polygon.contains(point),
                        "Mismatch at {point:?}",
                    );
                }
            }
        }
    }
}
