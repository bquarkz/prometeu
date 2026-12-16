//! Quota-accounted opaque leaf payload and infallible state publication.
use super::*;
use crate::random::{INCREMENT, Pcg64};

impl Heap {
    pub(crate) fn allocate_random(&mut self, seed: i64) -> Result<HeapRef, ResourceFailure> {
        let prepared = self.prepare_insertion()?;
        let mut payload = BudgetVec::new(&self.budget, Q::GuestBytes);
        payload.reserve(32)?;
        let state = Pcg64::new(seed);
        payload.extend_from_slice(&state.state.to_le_bytes()).expect("reserved random state");
        payload.extend_from_slice(&state.inc.to_le_bytes()).expect("reserved random increment");
        Ok(self.commit_insertion(
            prepared,
            StoredObject {
                header: ObjectHeader::new(ObjectKind::Random, 32),
                payload,
                array_elems: None,
                closure_env: None,
                typed: None,
                dynamic_box: None,
            },
        ))
    }

    pub(crate) fn random_state(&self, r: HeapRef) -> Result<Pcg64, ValueError> {
        if !self.is_valid(r) {
            return Err(ValueError::InvalidHandle);
        }
        let obj = self.objects[r.index as usize].as_ref().unwrap();
        if obj.header.kind != ObjectKind::Random || obj.payload.len() != 32 {
            return Err(ValueError::Type);
        }
        let state = u128::from_le_bytes(obj.payload[..16].try_into().unwrap());
        let inc = u128::from_le_bytes(obj.payload[16..].try_into().unwrap());
        if inc != INCREMENT {
            return Err(ValueError::Type);
        }
        Ok(Pcg64 { state, inc })
    }

    /// Caller validated this handle and retained its roots, with no intervening
    /// safepoint. Mutation is fixed-width and cannot allocate or fail.
    pub(crate) fn commit_random(&mut self, r: HeapRef, state: Pcg64) {
        let obj = self.objects[r.index as usize].as_mut().expect("validated random object");
        obj.payload[..16].copy_from_slice(&state.state.to_le_bytes());
    }
}
