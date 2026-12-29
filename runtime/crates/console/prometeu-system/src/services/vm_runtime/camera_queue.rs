//! Session-local selection of virtual cameras; this never writes to the compositor.
use prometeu_bytecode::NativeRef;
use prometeu_vm::resource_budget::{
    BudgetVec, Reservation, ResourceFailure, ResourceReason, RuntimeBudget, RuntimeResource,
};
use std::sync::atomic::{AtomicU64, Ordering};

const MAX_CAMERAS: usize = 4096;
static NEXT_REVISION: AtomicU64 = AtomicU64::new(1);

fn next_revision() -> u64 {
    NEXT_REVISION
        .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |value| value.checked_add(1))
        .unwrap_or(u64::MAX)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Error {
    InvalidPriority,
    Duplicate,
    InvalidRegistration,
    Capacity,
    Resource(ResourceFailure),
}

impl Error {
    pub(super) fn status(self) -> i32 {
        match self {
            Self::InvalidRegistration => 1,
            Self::InvalidPriority | Self::Duplicate => 2,
            Self::Capacity => 3,
            Self::Resource(_) => 4,
        }
    }
}

struct Candidate {
    owner: NativeRef,
    priority: u8,
    registration: u64,
    scene_name: String,
    object_name: String,
    scene_instance: i32,
    _metadata_charge: Reservation,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CameraSnapshotEntry {
    pub scene_name: String,
    pub object_name: String,
    pub scene_instance: i32,
    pub priority: u8,
    pub registration: u64,
    pub selected: bool,
}

pub(super) struct CameraQueue {
    budget: RuntimeBudget,
    candidates: BudgetVec<Candidate>,
    selected: Option<u64>,
    next_registration: u64,
    revision: u64,
}

impl CameraQueue {
    pub(super) fn new(budget: &RuntimeBudget) -> Self {
        Self {
            budget: budget.clone(),
            candidates: BudgetVec::new(budget, RuntimeResource::AuxiliaryBytes),
            selected: None,
            next_registration: 1,
            revision: next_revision(),
        }
    }

    pub(super) fn register(
        &mut self,
        owner: NativeRef,
        priority: i32,
        scene_name: &str,
        object_name: &str,
        scene_instance: i32,
    ) -> Result<u64, Error> {
        let priority = checked_priority(priority)?;
        if self.candidates.iter().any(|entry| entry.owner == owner) {
            return Err(Error::Duplicate);
        }
        if self.candidates.len() >= MAX_CAMERAS {
            return Err(Error::Capacity);
        }
        let registration = self.next_registration;
        let next =
            registration.checked_add(1).filter(|v| *v <= i64::MAX as u64).ok_or(Error::Capacity)?;
        let metadata_len =
            scene_name.len().checked_add(object_name.len()).ok_or(Error::Capacity)?;
        if metadata_len > 4096 {
            return Err(Error::Capacity);
        }
        let mut stored_scene = String::new();
        let mut stored_object = String::new();
        for (target, value) in [(&mut stored_scene, scene_name), (&mut stored_object, object_name)]
        {
            target.try_reserve_exact(value.len()).map_err(|_| {
                Error::Resource(self.budget.failure(
                    RuntimeResource::AuxiliaryBytes,
                    ResourceReason::AllocationFailed,
                    value.len() as u64,
                ))
            })?;
            target.push_str(value);
        }
        let allocated =
            stored_scene.capacity().checked_add(stored_object.capacity()).ok_or(Error::Capacity)?;
        let charge = self
            .budget
            .reserve(RuntimeResource::AuxiliaryBytes, allocated as u64)
            .map_err(Error::Resource)?;
        self.candidates
            .push(Candidate {
                owner,
                priority,
                registration,
                scene_name: stored_scene,
                object_name: stored_object,
                scene_instance,
                _metadata_charge: charge,
            })
            .map_err(Error::Resource)?;
        self.next_registration = next;
        self.elect();
        self.revision = next_revision();
        Ok(registration)
    }

    pub(super) fn unregister(&mut self, registration: u64) -> Result<(), Error> {
        let index = self
            .candidates
            .iter()
            .position(|entry| entry.registration == registration)
            .ok_or(Error::InvalidRegistration)?;
        self.candidates.drain(index..=index);
        self.elect();
        self.revision = next_revision();
        Ok(())
    }

    pub(super) fn set_priority(&mut self, registration: u64, priority: i32) -> Result<(), Error> {
        let priority = checked_priority(priority)?;
        let entry = self
            .candidates
            .iter_mut()
            .find(|entry| entry.registration == registration)
            .ok_or(Error::InvalidRegistration)?;
        if entry.priority == priority {
            return Ok(());
        }
        entry.priority = priority;
        self.elect();
        self.revision = next_revision();
        Ok(())
    }

    pub(super) fn selected(&self) -> Option<NativeRef> {
        self.candidates
            .iter()
            .find(|entry| Some(entry.registration) == self.selected)
            .map(|entry| entry.owner)
    }

    pub(super) fn snapshot(&self) -> Vec<CameraSnapshotEntry> {
        let mut entries: Vec<_> = self
            .candidates
            .iter()
            .map(|entry| CameraSnapshotEntry {
                scene_name: entry.scene_name.clone(),
                object_name: entry.object_name.clone(),
                scene_instance: entry.scene_instance,
                priority: entry.priority,
                registration: entry.registration,
                selected: Some(entry.registration) == self.selected,
            })
            .collect();
        entries.sort_by_key(|entry| {
            (!entry.selected, std::cmp::Reverse(entry.priority), entry.registration)
        });
        entries
    }

    pub(super) fn revision(&self) -> u64 {
        self.revision
    }

    fn elect(&mut self) {
        let Some(maximum) = self.candidates.iter().map(|entry| entry.priority).max() else {
            self.selected = None;
            return;
        };
        if self
            .candidates
            .iter()
            .any(|entry| Some(entry.registration) == self.selected && entry.priority == maximum)
        {
            return;
        }
        self.selected = self
            .candidates
            .iter()
            .find(|entry| entry.priority == maximum)
            .map(|entry| entry.registration);
    }
}

fn checked_priority(priority: i32) -> Result<u8, Error> {
    if !(0..=100).contains(&priority) {
        return Err(Error::InvalidPriority);
    }
    Ok(priority as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn priorities_preserve_current_on_ties_and_reactivation_changes_order() {
        let mut queue = CameraQueue::new(&RuntimeBudget::default());
        let a = NativeRef::issue(1, 1).unwrap();
        let b = NativeRef::issue(1, 2).unwrap();
        let first = queue.register(a, 0, "", "", 0).unwrap();
        let second = queue.register(b, 0, "", "", 0).unwrap();
        assert_eq!(queue.selected(), Some(a));
        queue.set_priority(second, 1).unwrap();
        queue.set_priority(second, 0).unwrap();
        assert_eq!(queue.selected(), Some(b));
        queue.unregister(second).unwrap();
        let second_again = queue.register(b, 0, "", "", 0).unwrap();
        assert_eq!(queue.selected(), Some(a));
        queue.unregister(first).unwrap();
        assert_eq!(queue.selected(), Some(b));
        assert_eq!(queue.set_priority(second, 4), Err(Error::InvalidRegistration));
        assert_eq!(queue.set_priority(second_again, 101), Err(Error::InvalidPriority));
        assert_eq!(queue.selected(), Some(b));
        queue.unregister(second_again).unwrap();
        assert_eq!(queue.selected(), None);
    }

    #[test]
    fn invalid_priorities_and_duplicate_registration_leave_selection_unchanged() {
        let mut queue = CameraQueue::new(&RuntimeBudget::default());
        let a = NativeRef::issue(1, 1).unwrap();
        let b = NativeRef::issue(1, 2).unwrap();
        let registration = queue.register(a, 100, "", "", 0).unwrap();
        assert_eq!(queue.register(b, -1, "", "", 0), Err(Error::InvalidPriority));
        assert_eq!(queue.register(a, 0, "", "", 0), Err(Error::Duplicate));
        assert_eq!(queue.set_priority(registration, 101), Err(Error::InvalidPriority));
        let second = queue.register(b, 99, "", "", 0).unwrap();
        assert_eq!(queue.selected(), Some(a));
        queue.unregister(registration).unwrap();
        assert_eq!(queue.selected(), Some(b));
        queue.unregister(second).unwrap();
    }

    #[test]
    fn snapshot_places_selected_first_even_when_it_was_registered_later() {
        let mut queue = CameraQueue::new(&RuntimeBudget::default());
        let a = NativeRef::issue(1, 1).unwrap();
        let b = NativeRef::issue(1, 2).unwrap();
        let c = NativeRef::issue(1, 3).unwrap();
        let first = queue.register(a, 50, "", "", 0).unwrap();
        let second = queue.register(b, 51, "", "", 0).unwrap();
        let third = queue.register(c, 50, "", "", 0).unwrap();
        queue.set_priority(second, 50).unwrap();
        let snapshot = queue.snapshot();
        assert_eq!(
            snapshot.iter().map(|entry| entry.registration).collect::<Vec<_>>(),
            vec![second, first, third]
        );
        assert!(snapshot[0].selected);
        assert!(!snapshot[1].selected);
        assert!(!snapshot[2].selected);
    }

    #[test]
    fn metadata_and_resource_failure_are_atomic() {
        use prometeu_vm::resource_budget::RuntimeLimits;
        let limits = RuntimeLimits::default().lowered(RuntimeResource::AuxiliaryBytes, 0).unwrap();
        let budget = RuntimeBudget::new(limits);
        let mut queue = CameraQueue::new(&budget);
        let owner = NativeRef::issue(1, 1).unwrap();
        assert!(matches!(queue.register(owner, 5, "Scene", "Camera", 1), Err(Error::Resource(_))));
        assert_eq!(queue.selected(), None);
        assert!(queue.snapshot().is_empty());

        let mut queue = CameraQueue::new(&RuntimeBudget::default());
        queue.register(owner, 5, "Scene", "Camera", 17).unwrap();
        let snapshot = queue.snapshot();
        assert_eq!(snapshot[0].scene_name, "Scene");
        assert_eq!(snapshot[0].object_name, "Camera");
        assert_eq!(snapshot[0].scene_instance, 17);
    }
}
