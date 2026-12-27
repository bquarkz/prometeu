mod convex;
mod triangle;

use prometeu_math::{
    Vec2,
    numeric::{self, Result},
};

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

        Segment::from_raw(self.vertex(index), self.vertex(next))
    }

    fn normal(&self, index: usize) -> Vec2 {
        self.edge(index).normal()
    }
    fn normals(&self) -> impl Iterator<Item = Vec2> + '_ {
        self.edges().map(|edge| edge.normal())
    }
    fn signed_area(&self) -> f64 {
        let origin = self.vertex(0);
        self.edges().map(|edge| (edge.start() - origin).cross(edge.end() - origin)).sum::<f64>()
            * 0.5
    }
    fn area(&self) -> f64 {
        self.signed_area().abs()
    }
    fn centroid(&self) -> Vec2 {
        let origin = self.vertex(0);
        let mut weighted = Vec2::ZERO;
        let mut total = 0.0;
        for edge in self.edges() {
            let a = edge.start() - origin;
            let b = edge.end() - origin;
            let cross = a.cross(b);
            weighted = weighted + (a + b) * cross;
            total += cross;
        }
        origin + weighted / (3.0 * total)
    }

    fn checked_normal(&self, index: usize) -> Result<Vec2> {
        self.edge(index).checked_normal()
    }

    fn edges(&self) -> impl Iterator<Item = Segment> + '_ {
        (0..self.edge_count()).map(|index| self.edge(index))
    }

    fn checked_normals(&self) -> impl Iterator<Item = Result<Vec2>> + '_ {
        self.edges().map(|edge| edge.checked_normal())
    }

    fn checked_signed_area(&self) -> Result<f64> {
        let origin = self.vertex(0);
        let mut sum = 0.0;
        for edge in self.edges() {
            let cross =
                edge.start().checked_sub(origin)?.checked_cross(edge.end().checked_sub(origin)?)?;
            sum = numeric::add(sum, cross)?;
        }
        numeric::mul(sum, 0.5)
    }

    fn checked_area(&self) -> Result<f64> {
        numeric::abs(self.checked_signed_area()?)
    }

    fn checked_centroid(&self) -> Result<Vec2> {
        let origin = self.vertex(0);
        let mut weighted_sum = Vec2::ZERO;
        let mut cross_sum = 0.0;
        for edge in self.edges() {
            let a = edge.start().checked_sub(origin)?;
            let b = edge.end().checked_sub(origin)?;
            let cross = a.checked_cross(b)?;
            weighted_sum = weighted_sum.checked_add(a.checked_add(b)?.checked_scale(cross)?)?;
            cross_sum = numeric::add(cross_sum, cross)?;
        }
        origin.checked_add(weighted_sum.checked_div(numeric::mul(3.0, cross_sum)?)?)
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

        Aabb::from_raw(min, max)
    }
}

pub trait Convex: Polygon {
    fn contains(&self, point: Vec2) -> bool {
        self.edges().all(|edge| edge.direction().cross(point - edge.start()) >= 0.0)
    }

    fn checked_contains(&self, point: Vec2) -> Result<bool> {
        for edge in self.edges() {
            let relative = point.checked_sub(edge.start())?;
            if edge.checked_direction()?.checked_cross(relative)? < 0.0 {
                return Ok(false);
            }
        }
        Ok(true)
    }
}
