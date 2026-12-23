use crate::geometry::polygon::Polygon;
use crate::geometry::{Aabb, Convex, Geometry};
use prometeu_math::Vec2;

pub const MAX_POLYGON_VERTICES: usize = 8;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ConvexPolygon {
    vertices: [Vec2; MAX_POLYGON_VERTICES],
    vertex_count: usize,
}

impl ConvexPolygon {
    pub fn new(vertices: &[Vec2]) -> Self {
        assert!(vertices.len() >= 3);
        assert!(vertices.len() <= MAX_POLYGON_VERTICES);

        Self::validate(vertices);

        let mut storage = [Vec2::ZERO; MAX_POLYGON_VERTICES];

        storage[..vertices.len()].copy_from_slice(vertices);

        Self { vertices: storage, vertex_count: vertices.len() }
    }

    fn validate(vertices: &[Vec2]) {
        for vertex in vertices {
            assert!(vertex.x.is_finite());
            assert!(vertex.y.is_finite());
        }

        let count = vertices.len();

        for i in 0..count {
            let next = (i + 1) % count;

            let start = vertices[i];
            let end = vertices[next];

            assert_ne!(start, end, "Degenerate edge");

            let edge = end - start;

            for (j, vertex) in vertices.iter().enumerate() {
                if j == i || j == next {
                    continue;
                }

                let relative = *vertex - start;
                let cross = edge.cross(relative);

                assert!(
                    cross.is_finite() && cross > 0.0,
                    "Polygon must be strictly convex and clockwise"
                );
            }
        }
    }
}

impl Geometry for ConvexPolygon {
    fn bounds(&self) -> Aabb {
        self.vertex_bounds()
    }

    fn translated(&self, delta: Vec2) -> Self {
        let mut vertices = self.vertices;

        for vertex in &mut vertices[..self.vertex_count] {
            *vertex = *vertex + delta;
        }

        Self::new(&vertices[..self.vertex_count])
    }
}

impl Polygon for ConvexPolygon {
    fn vertices(&self) -> &[Vec2] {
        &self.vertices[..self.vertex_count]
    }
}

impl Convex for ConvexPolygon {}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geometry::Segment;

    const EPSILON: f64 = 1e-10;

    fn assert_scalar_eq(actual: f64, expected: f64) {
        assert!((actual - expected).abs() <= EPSILON, "Expected {expected}, got {actual}");
    }

    fn assert_vec2_eq(actual: Vec2, expected: Vec2) {
        assert_scalar_eq(actual.x, expected.x);
        assert_scalar_eq(actual.y, expected.y);
    }

    fn rectangle() -> ConvexPolygon {
        ConvexPolygon::new(&[
            Vec2::new(0.0, 0.0),
            Vec2::new(20.0, 0.0),
            Vec2::new(20.0, 10.0),
            Vec2::new(0.0, 10.0),
        ])
    }

    fn triangle() -> ConvexPolygon {
        ConvexPolygon::new(&[Vec2::new(0.0, 0.0), Vec2::new(12.0, 0.0), Vec2::new(0.0, 6.0)])
    }

    #[test]
    fn properties() {
        let polygon = rectangle();

        assert_eq!(polygon.vertex_count(), 4);
        assert_eq!(polygon.edge_count(), 4);
        assert_eq!(polygon.vertices().len(), 4);
        assert_eq!(polygon.vertex(0), Vec2::ZERO);
    }

    #[test]
    fn edges_close_polygon() {
        let polygon = rectangle();

        assert_eq!(polygon.edge(0), Segment::new(Vec2::ZERO, Vec2::new(20.0, 0.0),),);

        assert_eq!(polygon.edge(3), Segment::new(Vec2::new(0.0, 10.0), Vec2::ZERO,),);
    }

    #[test]
    fn outward_normals() {
        let expected =
            [Vec2::new(0.0, -1.0), Vec2::new(1.0, 0.0), Vec2::new(0.0, 1.0), Vec2::new(-1.0, 0.0)];

        for (normal, expected) in rectangle().normals().zip(expected) {
            assert_vec2_eq(normal, expected);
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
        assert_scalar_eq(rectangle().area(), 200.0);
        assert_scalar_eq(triangle().area(), 36.0);
    }

    #[test]
    fn signed_area_is_positive() {
        assert!(rectangle().signed_area() > 0.0);
        assert!(triangle().signed_area() > 0.0);
    }

    #[test]
    fn centroid() {
        assert_vec2_eq(rectangle().centroid(), Vec2::new(10.0, 5.0));

        assert_vec2_eq(triangle().centroid(), Vec2::new(4.0, 2.0));
    }

    #[test]
    fn contains_interior() {
        assert!(rectangle().contains(Vec2::new(10.0, 5.0)));
        assert!(triangle().contains(Vec2::new(2.0, 2.0)));
    }

    #[test]
    fn contains_boundary() {
        let polygon = rectangle();

        for vertex in polygon.vertices() {
            assert!(polygon.contains(*vertex));
        }

        for edge in polygon.edges() {
            assert!(polygon.contains(edge.point_at(0.5)));
        }
    }

    #[test]
    fn excludes_exterior() {
        let polygon = rectangle();

        let points = [
            Vec2::new(-1.0, 5.0),
            Vec2::new(21.0, 5.0),
            Vec2::new(10.0, -1.0),
            Vec2::new(10.0, 11.0),
        ];

        for point in points {
            assert!(!polygon.contains(point));
        }
    }

    #[test]
    fn bounds_are_not_the_polygon() {
        let polygon = triangle();
        let point = Vec2::new(11.0, 5.0);

        assert!(polygon.bounds().contains(point));
        assert!(!polygon.contains(point));
    }

    #[test]
    fn bounds() {
        let bounds = rectangle().bounds();

        assert_eq!(bounds.min(), Vec2::ZERO);
        assert_eq!(bounds.max(), Vec2::new(20.0, 10.0));
    }

    #[test]
    fn translation() {
        let polygon = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = polygon.translated(delta);

        for i in 0..polygon.vertex_count() {
            assert_eq!(translated.vertex(i), polygon.vertex(i) + delta,);
        }
    }

    #[test]
    fn translation_preserves_geometry() {
        let polygon = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = polygon.translated(delta);

        assert_scalar_eq(translated.area(), polygon.area());

        assert_vec2_eq(translated.centroid(), polygon.centroid() + delta);

        for i in 0..polygon.edge_count() {
            assert_vec2_eq(translated.normal(i), polygon.normal(i));
        }

        assert_eq!(translated.bounds(), polygon.bounds().translated(delta),);
    }

    #[test]
    fn large_translation_preserves_area() {
        let polygon = triangle();

        let translated = polygon.translated(Vec2::new(1e9, -1e9));

        assert_scalar_eq(translated.area(), polygon.area());
    }

    #[test]
    fn swept_bounds() {
        let bounds = rectangle().swept_bounds(Vec2::new(10.0, -5.0));

        assert_eq!(bounds.min(), Vec2::new(0.0, -5.0));
        assert_eq!(bounds.max(), Vec2::new(30.0, 10.0));
    }

    #[test]
    #[should_panic]
    fn rejects_insufficient_vertices() {
        ConvexPolygon::new(&[Vec2::ZERO, Vec2::new(10.0, 0.0)]);
    }

    #[test]
    #[should_panic]
    fn rejects_too_many_vertices() {
        ConvexPolygon::new(&[Vec2::ZERO; MAX_POLYGON_VERTICES + 1]);
    }

    #[test]
    #[should_panic]
    fn rejects_duplicate_vertices() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(10.0, 0.0),
            Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 10.0),
        ]);
    }

    #[test]
    #[should_panic]
    fn rejects_collinear_vertices() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(5.0, 0.0),
            Vec2::new(10.0, 0.0),
            Vec2::new(10.0, 10.0),
            Vec2::new(0.0, 10.0),
        ]);
    }

    #[test]
    #[should_panic]
    fn rejects_counterclockwise_winding() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(0.0, 10.0),
            Vec2::new(10.0, 10.0),
            Vec2::new(10.0, 0.0),
        ]);
    }

    #[test]
    #[should_panic]
    fn rejects_concave_polygon() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(10.0, 0.0),
            Vec2::new(5.0, 5.0),
            Vec2::new(10.0, 10.0),
            Vec2::new(0.0, 10.0),
        ]);
    }

    #[test]
    #[should_panic]
    fn rejects_self_intersecting_polygon() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(10.0, 10.0),
            Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 10.0),
        ]);
    }

    #[test]
    #[should_panic]
    fn rejects_non_finite_coordinates() {
        ConvexPolygon::new(&[Vec2::ZERO, Vec2::new(f64::NAN, 0.0), Vec2::new(0.0, 10.0)]);
    }

    #[test]
    fn accepts_maximum_vertex_count() {
        let polygon = ConvexPolygon::new(&[
            Vec2::new(2.0, 0.0),
            Vec2::new(8.0, 0.0),
            Vec2::new(10.0, 2.0),
            Vec2::new(10.0, 8.0),
            Vec2::new(8.0, 10.0),
            Vec2::new(2.0, 10.0),
            Vec2::new(0.0, 8.0),
            Vec2::new(0.0, 2.0),
        ]);

        assert_eq!(polygon.vertex_count(), MAX_POLYGON_VERTICES);
        assert_scalar_eq(polygon.area(), 92.0);
    }
}
