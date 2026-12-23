mod convex;
mod triangle;

use prometeu_math::Vec2;

use super::{Aabb, Geometry, Segment};
pub use convex::{ConvexPolygon, MAX_POLYGON_VERTICES};
pub use triangle::Triangle;

pub trait Polygon: Geometry {
    fn vertices(&self) -> &[Vec2];

    fn vertex_count(&self) -> usize {
        self.vertices().len()
    }

    fn vertex(&self, index: usize) -> Vec2 {
        self.vertices()[index]
    }

    fn edge_count(&self) -> usize {
        self.vertex_count()
    }

    fn edge(&self, index: usize) -> Segment {
        assert!(index < self.edge_count());

        let next = (index + 1) % self.vertex_count();

        Segment::new(self.vertex(index), self.vertex(next))
    }

    fn normal(&self, index: usize) -> Vec2 {
        self.edge(index).normal()
    }

    fn edges(&self) -> impl Iterator<Item = Segment> + '_ {
        (0..self.edge_count()).map(|index| self.edge(index))
    }

    fn normals(&self) -> impl Iterator<Item = Vec2> + '_ {
        self.edges().map(|edge| edge.normal())
    }

    fn signed_area(&self) -> f64 {
        let origin = self.vertex(0);

        self.edges()
            .map(|edge| {
                let a = edge.start() - origin;
                let b = edge.end() - origin;

                a.cross(b)
            })
            .sum::<f64>()
            * 0.5
    }

    fn area(&self) -> f64 {
        self.signed_area().abs()
    }

    fn centroid(&self) -> Vec2 {
        let origin = self.vertex(0);
        let mut weighted_sum = Vec2::ZERO;
        let mut cross_sum = 0.0;

        for edge in self.edges() {
            let a = edge.start() - origin;
            let b = edge.end() - origin;

            let cross = a.cross(b);

            weighted_sum = weighted_sum + (a + b) * cross;
            cross_sum += cross;
        }

        origin + weighted_sum / (3.0 * cross_sum)
    }

    fn vertex_bounds(&self) -> Aabb {
        let mut min = self.vertex(0);
        let mut max = min;

        for vertex in self.vertices().iter().skip(1) {
            min.x = min.x.min(vertex.x);
            min.y = min.y.min(vertex.y);

            max.x = max.x.max(vertex.x);
            max.y = max.y.max(vertex.y);
        }

        Aabb::new(min, max)
    }
}

pub trait Convex: Polygon {
    fn contains(&self, point: Vec2) -> bool {
        self.edges().all(|edge| {
            let relative = point - edge.start();

            edge.direction().cross(relative) >= 0.0
        })
    }
}
