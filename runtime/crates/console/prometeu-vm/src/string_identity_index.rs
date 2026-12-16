//! Private allocation identity index. Values retain Weak ownership, never content.
use crate::resource_budget::{
    BudgetVec, ResourceFailure, ResourceReason, RuntimeBudget, RuntimeResource as Q,
};
use std::sync::Arc;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) struct Identity {
    pub(crate) address: usize,
    pub(crate) length: usize,
}
impl Identity {
    pub(crate) fn of(content: &Arc<str>) -> Self {
        Self { address: Arc::as_ptr(content) as *const u8 as usize, length: content.len() }
    }
    fn hash(self) -> usize {
        // Mix aligned addresses and lengths; collisions still compare both fields.
        let mut n = (self.address as u64) ^ (self.length as u64).wrapping_mul(0x9e3779b97f4a7c15);
        n = (n ^ (n >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
        n = (n ^ (n >> 27)).wrapping_mul(0x94d049bb133111eb);
        (n ^ (n >> 31)) as usize
    }
}
#[derive(Debug)]
enum Bucket<T> {
    Empty,
    Tombstone,
    Occupied(Identity, T),
}
#[derive(Debug)]
pub(crate) struct IdentityIndex<T> {
    buckets: BudgetVec<Bucket<T>>,
    live: usize,
    tombstones: usize,
}
impl<T> IdentityIndex<T> {
    pub(crate) fn new(budget: &RuntimeBudget) -> Self {
        Self { buckets: BudgetVec::new(budget, Q::AuxiliaryBytes), live: 0, tombstones: 0 }
    }
    pub(crate) fn len(&self) -> usize {
        self.live
    }
    pub(crate) fn contains(&self, key: Identity, mut probe: impl FnMut()) -> bool {
        let size = self.buckets.len();
        if size == 0 {
            return false;
        }
        let mut at = key.hash() & (size - 1);
        loop {
            probe();
            match &self.buckets[at] {
                Bucket::Empty => return false,
                Bucket::Occupied(found, _) if *found == key => return true,
                _ => at = (at + 1) & (size - 1),
            }
        }
    }
    pub(crate) fn prepare(&mut self, budget: &RuntimeBudget) -> Result<(), ResourceFailure> {
        let size = self.buckets.len();
        let next = self.live + 1;
        let capacity = if size == 0 {
            8
        } else if next > size / 2 {
            size.checked_mul(2).ok_or_else(|| {
                budget.failure(Q::AuxiliaryBytes, ResourceReason::SizeOverflow, u64::MAX)
            })?
        } else if next + self.tombstones > size / 2 {
            size
        } else {
            return Ok(());
        };
        self.buckets.rebuild_with(
            capacity,
            || Bucket::Empty,
            |old, new| {
                for slot in old {
                    if let Bucket::Occupied(key, value) = std::mem::replace(slot, Bucket::Empty) {
                        Self::place(new, key, value);
                    }
                }
            },
        )?;
        self.tombstones = 0;
        Ok(())
    }
    fn place(buckets: &mut [Bucket<T>], key: Identity, value: T) -> bool {
        let mut at = key.hash() & (buckets.len() - 1);
        loop {
            match &buckets[at] {
                Bucket::Empty | Bucket::Tombstone => {
                    let reused = matches!(buckets[at], Bucket::Tombstone);
                    buckets[at] = Bucket::Occupied(key, value);
                    return reused;
                }
                Bucket::Occupied(found, _) => {
                    assert_ne!(*found, key, "duplicate allocation identity")
                }
            }
            at = (at + 1) & (buckets.len() - 1);
        }
    }
    pub(crate) fn insert(&mut self, key: Identity, value: T) {
        assert!(self.live < self.buckets.len() / 2, "prepare must precede publication");
        if Self::place(&mut self.buckets, key, value) {
            self.tombstones -= 1;
        }
        self.live += 1;
    }
    pub(crate) fn retain(&mut self, mut keep: impl FnMut(&T) -> bool) {
        for slot in &mut *self.buckets {
            if matches!(slot, Bucket::Occupied(_, value) if !keep(value)) {
                // Erase the key before releasing the Weak/reservations. Its
                // allocation address cannot be recycled while Weak survives.
                let removed = std::mem::replace(slot, Bucket::Tombstone);
                self.live -= 1;
                self.tombstones += 1;
                drop(removed);
            }
        }
    }
}
#[cfg(test)]
mod tests;
