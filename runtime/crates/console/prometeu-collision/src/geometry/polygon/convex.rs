use crate::geometry::polygon::Polygon;
use crate::geometry::{Aabb, Convex, Geometry};
use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

pub const MAX_POLYGON_VERTICES: usize = 8;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ConvexPolygon {
    vertices: [Vec2; MAX_POLYGON_VERTICES],
    vertex_count: usize,
}

impl ConvexPolygon {
    pub fn new(vertices: &[Vec2]) -> Result<Self> {
        assert!(vertices.len() >= 3);
        assert!(vertices.len() <= MAX_POLYGON_VERTICES);

        Self::validate(vertices)?;

        let mut storage = [Vec2::ZERO; MAX_POLYGON_VERTICES];

        storage[..vertices.len()].copy_from_slice(vertices);

        Ok(Self { vertices: storage, vertex_count: vertices.len() })
    }

    fn validate(vertices: &[Vec2]) -> Result<()> {
        for vertex in vertices {
            numeric::check_inputs(&[vertex.x, vertex.y])?;
        }

        let count = vertices.len();

        for i in 0..count {
            let next = (i + 1) % count;

            let start = vertices[i];
            let end = vertices[next];

            if start == end {
                return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
            }

            let edge = end.checked_sub(start)?;

            for (j, vertex) in vertices.iter().enumerate() {
                if j == i || j == next {
                    continue;
                }

                let relative = vertex.checked_sub(start)?;
                let cross = edge.checked_cross(relative)?;

                if cross <= 0.0 {
                    return Err(numeric::NumericError::new(numeric::NumericErrorKind::Domain));
                }
            }
        }
        Ok(())
    }
}

impl Geometry for ConvexPolygon {
    fn bounds(&self) -> Aabb {
        self.vertex_bounds()
    }
    fn translated(&self, delta: Vec2) -> Self {
        let mut result = *self;
        for vertex in &mut result.vertices[..result.vertex_count] {
            *vertex = *vertex + delta;
        }
        result
    }

    fn checked_bounds(&self) -> Result<Aabb> {
        for vertex in self.vertices() {
            numeric::check_inputs(&[vertex.x, vertex.y])?;
        }
        Ok(self.vertex_bounds())
    }

    fn checked_translated(&self, delta: Vec2) -> Result<Self> {
        let mut vertices = self.vertices;

        for vertex in &mut vertices[..self.vertex_count] {
            *vertex = vertex.checked_add(delta)?;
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
        .unwrap()
    }

    fn triangle() -> ConvexPolygon {
        ConvexPolygon::new(&[Vec2::new(0.0, 0.0), Vec2::new(12.0, 0.0), Vec2::new(0.0, 6.0)])
            .unwrap()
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

        for (normal, expected) in rectangle().checked_normals().map(Result::unwrap).zip(expected) {
            assert_vec2_eq(normal, expected);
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
        assert_scalar_eq(rectangle().checked_area().unwrap(), 200.0);
        assert_scalar_eq(triangle().checked_area().unwrap(), 36.0);
    }

    #[test]
    fn signed_area_is_positive() {
        assert!(rectangle().checked_signed_area().unwrap() > 0.0);
        assert!(triangle().checked_signed_area().unwrap() > 0.0);
    }

    #[test]
    fn centroid() {
        assert_vec2_eq(rectangle().checked_centroid().unwrap(), Vec2::new(10.0, 5.0));

        assert_vec2_eq(triangle().checked_centroid().unwrap(), Vec2::new(4.0, 2.0));
    }

    #[test]
    fn contains_interior() {
        assert!(rectangle().checked_contains(Vec2::new(10.0, 5.0)).unwrap());
        assert!(triangle().checked_contains(Vec2::new(2.0, 2.0)).unwrap());
    }

    #[test]
    fn contains_boundary() {
        let polygon = rectangle();

        for vertex in polygon.vertices() {
            assert!(polygon.checked_contains(*vertex).unwrap());
        }

        for edge in polygon.edges() {
            assert!(polygon.checked_contains(edge.checked_point_at(0.5).unwrap()).unwrap());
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
            assert!(!polygon.checked_contains(point).unwrap());
        }
    }

    #[test]
    fn bounds_are_not_the_polygon() {
        let polygon = triangle();
        let point = Vec2::new(11.0, 5.0);

        assert!(polygon.checked_bounds().unwrap().contains(point));
        assert!(!polygon.checked_contains(point).unwrap());
    }

    #[test]
    fn bounds() {
        let bounds = rectangle().checked_bounds().unwrap();

        assert_eq!(bounds.min(), Vec2::ZERO);
        assert_eq!(bounds.max(), Vec2::new(20.0, 10.0));
    }

    #[test]
    fn translation() {
        let polygon = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = polygon.checked_translated(delta).unwrap();

        for i in 0..polygon.vertex_count() {
            assert_eq!(translated.vertex(i), polygon.vertex(i).checked_add(delta).unwrap(),);
        }
    }

    #[test]
    fn translation_preserves_geometry() {
        let polygon = triangle();
        let delta = Vec2::new(-10.0, 20.0);
        let translated = polygon.checked_translated(delta).unwrap();

        assert_scalar_eq(translated.checked_area().unwrap(), polygon.checked_area().unwrap());

        assert_vec2_eq(
            translated.checked_centroid().unwrap(),
            polygon.checked_centroid().unwrap().checked_add(delta).unwrap(),
        );

        for i in 0..polygon.edge_count() {
            assert_vec2_eq(
                translated.checked_normal(i).unwrap(),
                polygon.checked_normal(i).unwrap(),
            );
        }

        assert_eq!(
            translated.checked_bounds().unwrap(),
            polygon.checked_bounds().unwrap().checked_translated(delta).unwrap(),
        );
    }

    #[test]
    fn large_translation_preserves_area() {
        let polygon = triangle();

        let translated = polygon.checked_translated(Vec2::new(1e9, -1e9)).unwrap();

        assert_scalar_eq(translated.checked_area().unwrap(), polygon.checked_area().unwrap());
    }

    #[test]
    fn swept_bounds() {
        let bounds = rectangle().checked_swept_bounds(Vec2::new(10.0, -5.0)).unwrap();

        assert_eq!(bounds.min(), Vec2::new(0.0, -5.0));
        assert_eq!(bounds.max(), Vec2::new(30.0, 10.0));
    }

    #[test]
    #[should_panic]
    fn rejects_insufficient_vertices() {
        ConvexPolygon::new(&[Vec2::ZERO, Vec2::new(10.0, 0.0)]).unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_too_many_vertices() {
        ConvexPolygon::new(&[Vec2::ZERO; MAX_POLYGON_VERTICES + 1]).unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_duplicate_vertices() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(10.0, 0.0),
            Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 10.0),
        ])
        .unwrap();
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
        ])
        .unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_counterclockwise_winding() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(0.0, 10.0),
            Vec2::new(10.0, 10.0),
            Vec2::new(10.0, 0.0),
        ])
        .unwrap();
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
        ])
        .unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_self_intersecting_polygon() {
        ConvexPolygon::new(&[
            Vec2::ZERO,
            Vec2::new(10.0, 10.0),
            Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 10.0),
        ])
        .unwrap();
    }

    #[test]
    #[should_panic]
    fn rejects_non_finite_coordinates() {
        ConvexPolygon::new(&[Vec2::ZERO, Vec2::new(f64::NAN, 0.0), Vec2::new(0.0, 10.0)]).unwrap();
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
        ])
        .unwrap();

        assert_eq!(polygon.vertex_count(), MAX_POLYGON_VERTICES);
        assert_scalar_eq(polygon.checked_area().unwrap(), 92.0);
    }
}
