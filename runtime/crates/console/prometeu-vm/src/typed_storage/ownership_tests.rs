use super::*;
use crate::heap::Heap;
use crate::string_ledger::StringLedger;

#[test]
fn session_string_charge_survives_alias_removal_until_last_storage_owner_is_collected() {
    let registry = tests::fixture_registry();
    let budget = RuntimeBudget::default();
    let strings = StringLedger::new(budget.clone()).unwrap();
    let mut heap = Heap::with_budget(&budget);
    let text = strings.import("é猫").unwrap();
    let weak = Arc::downgrade(&text);
    let holder = heap.allocate_typed_struct(registry.clone(), TypeId(11)).unwrap();
    heap.store_typed(&registry, holder, 3, &[Value::String(text.clone())]).unwrap();
    heap.store_typed(&registry, holder, 4, &[Value::Int64(7), Value::String(text)]).unwrap();
    assert_eq!(budget.used(Q::StringBytes), 5);
    assert_eq!(budget.used(Q::StringAllocations), 1);
    heap.mark_from_roots([holder]).unwrap();
    heap.sweep();
    assert_eq!(strings.reconcile(), 0);
    assert!(weak.upgrade().is_some());
    heap.store_typed(&registry, holder, 3, &[Value::Null]).unwrap();
    assert_eq!(strings.reconcile(), 0);
    let dynamic = heap.load_typed(&registry, holder, 4).unwrap();
    let [Value::Int64(7), Value::String(alias)] = dynamic.as_slice() else {
        panic!("retained string")
    };
    assert!(Arc::ptr_eq(alias, &weak.upgrade().unwrap()));
    drop(dynamic);
    heap.sweep();
    assert_eq!(strings.reconcile(), 1);
    assert!(weak.upgrade().is_none());
    assert_eq!(budget.used(Q::StringBytes), 0);
    assert_eq!(budget.used(Q::StringAllocations), 0);
    assert_eq!(budget.used(Q::GuestBytes), 0);
}
