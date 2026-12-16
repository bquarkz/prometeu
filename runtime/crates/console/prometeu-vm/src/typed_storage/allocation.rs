//! Private aligned allocation. TypedStorage constructs/drops native owners;
//! this owner only manages the backing allocation and its quota reservation.
use crate::resource_budget::{
    Reservation, ResourceFailure, ResourceReason, RuntimeBudget, RuntimeResource as Q,
};
use std::alloc::{Layout, alloc_zeroed, dealloc};
use std::ptr::NonNull;

#[cfg(test)]
thread_local! { static REFUSE_NEXT: std::cell::Cell<bool> = const { std::cell::Cell::new(false) }; }
#[cfg(test)]
pub(crate) struct RefusalGuard;
#[cfg(test)]
impl Drop for RefusalGuard {
    fn drop(&mut self) {
        REFUSE_NEXT.with(|flag| flag.set(false));
    }
}
#[cfg(test)]
pub(crate) fn refuse_next_allocation() -> RefusalGuard {
    REFUSE_NEXT.with(|flag| flag.set(true));
    RefusalGuard
}

#[derive(Debug)]
pub(super) struct Allocation {
    ptr: NonNull<u8>,
    layout: Layout,
    charge: Reservation,
}
// The allocation is uniquely owned. Typed access is private to TypedStorage,
// whose resident StringSlot/DynamicSlot/plain carriers are all Send + Sync.
unsafe impl Send for Allocation {}
unsafe impl Sync for Allocation {}
impl Allocation {
    pub fn new(
        size: usize,
        alignment: usize,
        budget: &RuntimeBudget,
    ) -> Result<Self, ResourceFailure> {
        let layout = Layout::from_size_align(size, alignment).map_err(|_| {
            budget.failure(Q::GuestBytes, ResourceReason::SizeOverflow, size as u64)
        })?;
        let charge = budget.reserve(Q::GuestBytes, size as u64)?;
        #[cfg(test)]
        if REFUSE_NEXT.with(|flag| flag.replace(false)) {
            return Err(budget.failure(
                Q::GuestBytes,
                ResourceReason::AllocationFailed,
                size as u64,
            ));
        }
        let ptr = if size == 0 {
            // Never dereferenced/deallocated; no element exists in an empty payload.
            NonNull::dangling()
        } else {
            // SAFETY: nonzero checked Layout; null is handled as a resource failure.
            NonNull::new(unsafe { alloc_zeroed(layout) }).ok_or_else(|| {
                budget.failure(Q::GuestBytes, ResourceReason::AllocationFailed, size as u64)
            })?
        };
        Ok(Self { ptr, layout, charge })
    }
    pub fn bytes(&self) -> u64 {
        self.charge.amount()
    }

    fn at<T>(&self, offset: usize) -> *mut T {
        assert!(offset.checked_add(size_of::<T>()).is_some_and(|end| end <= self.layout.size()));
        assert!(self.layout.align() >= align_of::<T>());
        assert!(offset.is_multiple_of(align_of::<T>()));
        // SAFETY: checked bounds/alignment, nonzero accessed type lies in allocation.
        unsafe { self.ptr.as_ptr().add(offset).cast() }
    }
    /// Caller guarantees T is initialized and is the resident type at offset.
    pub unsafe fn get<T>(&self, offset: usize) -> &T {
        // SAFETY: caller's typed initialization invariant and checked address.
        unsafe { &*self.at::<T>(offset) }
    }
    /// Caller guarantees exclusive access and a valid initialized T at offset.
    pub unsafe fn replace<T>(&mut self, offset: usize, value: T) {
        // SAFETY: caller guarantees initialized matching type; assignment drops old owner.
        unsafe {
            *self.at::<T>(offset) = value;
        }
    }
    /// Caller guarantees the destination is uninitialized storage for exactly T.
    pub unsafe fn init<T>(&mut self, offset: usize, value: T) {
        // SAFETY: checked address, ownership is moved into previously unused storage.
        unsafe {
            self.at::<T>(offset).write(value);
        }
    }
    /// Caller guarantees an initialized T which will never be used again.
    pub unsafe fn drop_at<T>(&mut self, offset: usize) {
        // SAFETY: caller walks each initialized native slot exactly once.
        unsafe {
            std::ptr::drop_in_place(self.at::<T>(offset));
        }
    }
}
impl Drop for Allocation {
    fn drop(&mut self) {
        if self.layout.size() != 0 {
            // SAFETY: same pointer/Layout returned by alloc_zeroed, unique owner.
            unsafe {
                dealloc(self.ptr.as_ptr(), self.layout);
            }
        }
    }
}
