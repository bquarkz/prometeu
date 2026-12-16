//! Validate/reserve/stage/commit while retaining source operands and roots.
use super::*;
use crate::random::{self, Pcg64};
use crate::value_contract::ValueError;

impl VirtualMachine {
    pub(super) fn execute_random(
        &mut self,
        meta: &crate::IntrinsicMeta,
        pc: u32,
    ) -> Result<(), LogicalFrameEndingReason> {
        self.execute_random_with(meta, pc, Pcg64::next)
    }

    fn execute_random_with(
        &mut self,
        meta: &crate::IntrinsicMeta,
        pc: u32,
        mut draw: impl FnMut(&mut Pcg64) -> u64,
    ) -> Result<(), LogicalFrameEndingReason> {
        let op = OpCode::Intrinsic;
        self.cycles += meta.cost_cycles;
        let consumed = meta.arg_slots();
        if self.temporary_slots() < consumed {
            return Err(self.trap(
                TRAP_STACK_UNDERFLOW,
                op as u16,
                "Incomplete random operands".into(),
                pc,
            ));
        }
        let base = self.operand_stack.len() - consumed;
        meta.validate_argument_values(&self.operand_stack[base..])
            .map_err(|_| self.value_trap(ValueError::Type, op, pc))?;
        let receiver = if meta.id != 0x4000 {
            match self.operand_stack[base] {
                Value::Null => return Err(self.value_trap(ValueError::NullReference, op, pc)),
                Value::HeapRef(r) => Some(r),
                _ => unreachable!("checked random carrier"),
            }
        } else {
            None
        };
        let mut candidate = receiver
            .map(|r| self.heap.random_state(r))
            .transpose()
            .map_err(|e| self.value_trap(e, op, pc))?;
        let bounds = if meta.id == 0x4003 {
            let (Value::Int64(min), Value::Int64(max)) =
                (&self.operand_stack[base + 1], &self.operand_stack[base + 2])
            else {
                unreachable!("checked integer carriers")
            };
            if min >= max {
                return Err(self.trap(
                    prometeu_bytecode::TRAP_NUMERIC_DOMAIN,
                    op as u16,
                    "random.range requires min < max".into(),
                    pc,
                ));
            }
            Some((*min, *max))
        } else {
            None
        };
        let growth = self
            .operand_stack
            .prepare_growth(meta.ret_slots().saturating_sub(consumed))
            .map_err(|e| self.resource_trap(e, op, pc))?;
        let _result_charge = self
            .budget
            .reserve(
                RuntimeResource::TemporaryBytes,
                self.budget
                    .bytes::<Value>(1, RuntimeResource::TemporaryBytes)
                    .map_err(|e| self.resource_trap(e, op, pc))?,
            )
            .map_err(|e| self.resource_trap(e, op, pc))?;
        let result = match meta.id {
            0x4000 => {
                let Value::Int64(seed) = self.operand_stack[base] else {
                    unreachable!("checked seed carrier")
                };
                Value::HeapRef(
                    self.heap.allocate_random(seed).map_err(|e| self.resource_trap(e, op, pc))?,
                )
            }
            0x4001 => Value::Int64(draw(candidate.as_mut().unwrap()) as i64),
            0x4002 => Value::Float(random::float_word(draw(candidate.as_mut().unwrap()))),
            0x4003 => {
                let (min, max) = bounds.unwrap();
                let value = random::bounded(min, max, || {
                    self.cycles += meta.attempt_cost_cycles;
                    draw(candidate.as_mut().unwrap())
                })
                .map_err(|code| {
                    self.trap(code, op as u16, "Random rejection limit reached".into(), pc)
                })?;
                Value::Int64(value)
            }
            _ => unreachable!("shared catalog VM-owned identity"),
        };
        // All fallible work finished. Source roots remained live throughout.
        if let Some(r) = receiver {
            self.heap.commit_random(r, candidate.unwrap());
        }
        self.operand_stack.commit_growth(growth);
        self.operand_stack.truncate(base);
        self.operand_stack.push(result).expect("reserved random result slot");
        Ok(())
    }
}

#[cfg(test)]
#[path = "../../tests/support/random.rs"]
mod support;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::object::ObjectKind;
    use crate::random::MAX_ATTEMPTS;
    use prometeu_bytecode::registry::TypeId;
    use prometeu_bytecode::{TRAP_NUMERIC_DOMAIN, TRAP_RANDOM_REJECTION_LIMIT, assemble};
    use support::{Native, run, sig, step, vm};

    fn trap_code(r: &LogicalFrameEndingReason) -> u32 {
        let LogicalFrameEndingReason::Trap(t) = r else { panic!("{r:?}") };
        t.code
    }
    fn fault_vm(id: u32, args: &[Value]) -> VirtualMachine {
        let mut v =
            VirtualMachine::fault_session(assemble(&format!("INTRINSIC {id}")).unwrap(), vec![]);
        v.operand_stack.extend_from_slice(args).unwrap();
        v
    }
    fn charges(v: &VirtualMachine) -> Vec<u64> {
        [
            RuntimeResource::GuestBytes,
            RuntimeResource::HandleSlots,
            RuntimeResource::AuxiliaryBytes,
            RuntimeResource::TemporaryBytes,
        ]
        .iter()
        .map(|&q| v.budget.used(q))
        .collect()
    }
    #[test]
    fn carrier_receiver_bounds_precedence_and_all_faults_retain_sources() {
        for id in [0x4001, 0x4002, 0x4003] {
            for case in 0..9 {
                let mut v = fault_vm(id, &[]);
                let live = v.heap.allocate_random(42).unwrap();
                let wrong = v.heap.allocate_object(ObjectKind::Bytes, &[]).unwrap();
                let (receiver, lo, hi, code) = match case {
                    0 => (Value::Boolean(false), Value::Int64(1), Value::Int64(2), TRAP_TYPE),
                    1 => (
                        Value::Null,
                        Value::Int32(1),
                        Value::Int64(2),
                        if id == 0x4003 { TRAP_TYPE } else { TRAP_NULL_REFERENCE },
                    ),
                    2 => (
                        Value::HeapRef(HeapRef { index: 99, generation: 1 }),
                        Value::Int64(2),
                        Value::Int64(1),
                        TRAP_INVALID_HANDLE,
                    ),
                    3 => (
                        Value::HeapRef(HeapRef {
                            index: live.index,
                            generation: live.generation + 1,
                        }),
                        Value::Int64(1),
                        Value::Int64(2),
                        TRAP_INVALID_HANDLE,
                    ),
                    4 => (
                        Value::HeapRef(HeapRef::NULL),
                        Value::Int64(1),
                        Value::Int64(2),
                        TRAP_INVALID_HANDLE,
                    ),
                    5 => (Value::HeapRef(wrong), Value::Int64(2), Value::Int64(1), TRAP_TYPE),
                    6 => (Value::Null, Value::Int64(2), Value::Int64(1), TRAP_NULL_REFERENCE),
                    7 => (
                        Value::HeapRef(live),
                        Value::Int64(2),
                        Value::Int64(1),
                        TRAP_NUMERIC_DOMAIN,
                    ),
                    _ => (Value::HeapRef(live), Value::Int64(1), Value::Boolean(false), TRAP_TYPE),
                };
                if id != 0x4003 && case >= 7 {
                    continue;
                }
                let mut args = vec![receiver];
                if id == 0x4003 {
                    args.extend([lo, hi]);
                }
                v.operand_stack.extend_from_slice(&args).unwrap();
                let state = v.heap.random_state(live).unwrap();
                let ownership = charges(&v);
                let r = v.run_budget(1, &mut Native, &mut HostContext::new(None)).unwrap();
                assert_eq!(trap_code(&r.reason), code, "id={id}, case={case}");
                assert_eq!(
                    (r.cycles_used, r.steps_executed),
                    (
                        if id == 0x4001 {
                            8
                        } else if id == 0x4002 {
                            12
                        } else {
                            4
                        },
                        0
                    )
                );
                assert_eq!(v.operand_stack.as_slice(), args);
                assert_eq!(v.heap.random_state(live).unwrap(), state);
                assert_eq!(charges(&v), ownership);
                let LogicalFrameEndingReason::Trap(t) = r.reason else { unreachable!() };
                assert_eq!((t.pc, t.opcode), (0, OpCode::Intrinsic as u16));
            }
        }
    }
    #[test]
    fn short_stack_and_seed_carriers_charge_without_consumption() {
        for id in 0x4000..=0x4003 {
            let mut v = fault_vm(id, &[]);
            let r = run(&mut v, 1);
            assert_eq!(trap_code(&r.reason), TRAP_STACK_UNDERFLOW);
            assert_eq!(r.steps_executed, 0);
            assert_eq!(r.cycles_used, crate::lookup_intrinsic_by_id(id).unwrap().cost_cycles);
        }
        for seed in [Value::Null, Value::Int32(42), Value::Float(42.)] {
            let mut v = fault_vm(0x4000, std::slice::from_ref(&seed));
            let r = run(&mut v, 1);
            assert_eq!(trap_code(&r.reason), TRAP_TYPE);
            assert_eq!(v.operand_stack.as_slice(), &[seed]);
            assert_eq!(v.heap.len(), 0);
        }
    }
    #[test]
    fn synthetic_rejections_use_real_transaction_cost_and_rollback() {
        for accept in [None, Some(1), Some(3), Some(MAX_ATTEMPTS)] {
            let mut v = fault_vm(0x4003, &[]);
            let r = v.heap.allocate_random(42).unwrap();
            let args = [Value::HeapRef(r), Value::Int64(0), Value::Int64(3)];
            v.operand_stack.extend_from_slice(&args).unwrap();
            let original = v.heap.random_state(r).unwrap();
            let owned = charges(&v);
            let mut attempts = 0;
            let result =
                v.execute_random_with(crate::lookup_intrinsic_by_id(0x4003).unwrap(), 0, |state| {
                    attempts += 1;
                    state.next();
                    if Some(attempts) == accept { 1 } else { 0 }
                });
            assert_eq!(v.cycles, 4 + 8 * u64::from(attempts));
            assert_eq!(attempts, accept.unwrap_or(64));
            assert_eq!(charges(&v), owned);
            if accept.is_some() {
                result.unwrap();
                assert_eq!(v.operand_stack.as_slice(), &[Value::Int64(1)]);
                let mut expected = original;
                for _ in 0..attempts {
                    expected.next();
                }
                assert_eq!(v.heap.random_state(r).unwrap(), expected);
            } else {
                assert_eq!(trap_code(&result.unwrap_err()), TRAP_RANDOM_REJECTION_LIMIT);
                assert_eq!(v.heap.random_state(r).unwrap(), original);
                assert_eq!(v.operand_stack.as_slice(), &args);
                // A subsequent normal draw sees the first canonical word, proving rollback.
                v.operand_stack.truncate(1);
                v.execute_random(crate::lookup_intrinsic_by_id(0x4001).unwrap(), 0).unwrap();
                assert_eq!(v.operand_stack[0], Value::Int64(0x86b1_da1d_7206_2b68u64 as i64));
            }
        }
    }
    #[test]
    fn resource_refusals_preserve_all_charges_seed_and_candidate_state() {
        for limit in [0, 1, size_of::<crate::heap::StoredObject>() as u64 + 16] {
            let mut v = fault_vm(0x4000, &[Value::Int64(42)]);
            v.budget.test_lower_limit(RuntimeResource::GuestBytes, limit);
            let owned = charges(&v);
            let err =
                v.execute_random(crate::lookup_intrinsic_by_id(0x4000).unwrap(), 0).unwrap_err();
            assert_eq!(trap_code(&err), TRAP_RESOURCE_LIMIT);
            assert_eq!(charges(&v), owned);
            assert_eq!(v.heap.allocation_count(), 0);
            assert_eq!(v.operand_stack.as_slice(), &[Value::Int64(42)]);
        }
        for q in [RuntimeResource::AuxiliaryBytes, RuntimeResource::HandleSlots] {
            let mut v = fault_vm(0x4000, &[Value::Int64(42)]);
            v.budget.test_lower_limit(q, v.budget.used(q));
            let owned = charges(&v);
            let err =
                v.execute_random(crate::lookup_intrinsic_by_id(0x4000).unwrap(), 0).unwrap_err();
            assert_eq!(trap_code(&err), TRAP_RESOURCE_LIMIT);
            assert_eq!(charges(&v), owned);
            assert_eq!(v.heap.len(), 0);
        }
        for id in [0x4001, 0x4002, 0x4003] {
            let mut v = fault_vm(id, &[]);
            let r = v.heap.allocate_random(42).unwrap();
            let state = v.heap.random_state(r).unwrap();
            let mut args = vec![Value::HeapRef(r)];
            if id == 0x4003 {
                args.extend([Value::Int64(0), Value::Int64(3)]);
            }
            v.operand_stack.extend_from_slice(&args).unwrap();
            v.budget.test_lower_limit(RuntimeResource::TemporaryBytes, 0);
            let owned = charges(&v);
            let mut draws = 0;
            let err = v
                .execute_random_with(crate::lookup_intrinsic_by_id(id).unwrap(), 0, |p| {
                    draws += 1;
                    p.next()
                })
                .unwrap_err();
            assert_eq!(trap_code(&err), TRAP_RESOURCE_LIMIT);
            assert_eq!(draws, 0);
            assert_eq!(charges(&v), owned);
            assert_eq!(v.operand_stack.as_slice(), args);
            assert_eq!(v.heap.random_state(r).unwrap(), state);
            assert_eq!(v.cycles, crate::lookup_intrinsic_by_id(id).unwrap().cost_cycles);
        }
    }
    #[test]
    fn every_random_root_survives_gc_then_releases_and_stale_handles_fault() {
        // Local, global, typed field, typed array, capture and direct Dynamic roots.
        for root in 0..6 {
            let mut v = vm(&[
                ("RET", sig(&[], &[]), vec![], 1),
                ("GET_CAPTURE 0\nINTRINSIC 16385\nRET", sig(&[], &[0]), vec![TypeId(1)], 0),
            ]);
            let registry = v.validated_image.as_ref().unwrap().registry().clone();
            let r = v.heap.allocate_random(42).unwrap();
            match root {
                0 => v.operand_stack[0] = Value::HeapRef(r),
                1 => v.globals.push(Value::HeapRef(r)).unwrap(),
                2 => {
                    let s = v.heap.allocate_typed_struct(registry.clone(), TypeId(4)).unwrap();
                    v.heap.store_typed(&registry, s, 0, &[Value::HeapRef(r)]).unwrap();
                    v.globals.push(Value::HeapRef(s)).unwrap();
                }
                3 => {
                    let s = v.heap.allocate_typed_array(registry.clone(), TypeId(5), 1).unwrap();
                    v.heap.store_typed(&registry, s, 0, &[Value::HeapRef(r)]).unwrap();
                    v.globals.push(Value::HeapRef(s)).unwrap();
                }
                4 => {
                    let s = v.heap.alloc_typed_closure(1, TypeId(6), &[Value::HeapRef(r)]).unwrap();
                    v.globals.push(Value::HeapRef(s)).unwrap();
                }
                _ => {
                    let d = crate::value_contract::pack_dynamic(
                        &registry,
                        &mut v.heap,
                        TypeId(1),
                        &[Value::HeapRef(r)],
                    )
                    .unwrap();
                    v.globals.extend_from_slice(d.as_slice()).unwrap();
                }
            }
            let original = v.heap.random_state(r).unwrap();
            v.gc_alloc_threshold = 1;
            v.handle_safepoint().unwrap();
            assert!(v.heap.is_valid(r));
            assert_eq!(v.heap.random_state(r).unwrap(), original);
            v.globals.clear();
            v.operand_stack[0] = Value::Null;
            v.last_gc_live_count = 0;
            v.handle_safepoint().unwrap();
            assert!(!v.heap.is_valid(r));
            assert_eq!(v.heap.len(), 0);
            assert_eq!(v.budget.used(RuntimeResource::GuestBytes), 0);
            v.operand_stack.push(Value::HeapRef(r)).unwrap();
            let err =
                v.execute_random(crate::lookup_intrinsic_by_id(0x4001).unwrap(), 0).unwrap_err();
            assert_eq!(trap_code(&err), TRAP_INVALID_HANDLE);
        }
    }
    #[test]
    fn dynamic_defaults_exact_types_wrong_objects_and_no_trait_adaptation() {
        let mut v = vm(&[("RET", sig(&[], &[]), vec![], 0)]);
        let registry = v.validated_image.as_ref().unwrap().registry().clone();
        let r = v.heap.allocate_random(42).unwrap();
        let packed = crate::value_contract::pack_dynamic(
            &registry,
            &mut v.heap,
            TypeId(1),
            &[Value::HeapRef(r)],
        )
        .unwrap();
        assert_eq!(packed.as_slice(), &[Value::Int64(1), Value::HeapRef(r)]);
        assert_eq!(v.heap.allocation_count(), 1);
        assert_eq!(
            crate::value_contract::unpack_dynamic(&registry, &v.heap, TypeId(1), packed.as_slice())
                .unwrap()
                .as_slice(),
            &[Value::HeapRef(r)]
        );
        assert!(
            crate::value_contract::ref_to_trait(
                &registry,
                &v.heap,
                TypeId(1),
                TypeId(8),
                &[Value::HeapRef(r)]
            )
            .is_err()
        );
        for ty in [4, 5] {
            let object = if ty == 4 {
                v.heap.allocate_typed_struct(registry.clone(), TypeId(4)).unwrap()
            } else {
                v.heap.allocate_typed_array(registry.clone(), TypeId(5), 1).unwrap()
            };
            assert_eq!(v.heap.load_typed(&registry, object, 0).unwrap().as_slice(), &[Value::Null]);
            let before = v.heap.load_typed(&registry, object, 0).unwrap();
            assert_eq!(
                v.heap.store_typed(&registry, object, 0, &[Value::HeapRef(object)]),
                Err(ValueError::Type)
            );
            assert_eq!(
                v.heap.load_typed(&registry, object, 0).unwrap().as_slice(),
                before.as_slice()
            );
        }
    }
    #[test]
    fn real_unknown_carriers_wrong_kind_and_domain_rollback_resume() {
        let code = "GET_GLOBAL 0\nGET_GLOBAL 1\nGET_GLOBAL 2\nINTRINSIC 16387\nPOP\nGET_GLOBAL 0\nINTRINSIC 16385\nRET";
        for bad in 0..4 {
            let mut v = vm(&[(code, sig(&[], &[0]), vec![], 0)]);
            let r = v.heap.allocate_random(42).unwrap();
            let receiver = if bad == 0 {
                Value::Null
            } else if bad == 1 {
                Value::HeapRef(v.heap.allocate_object(ObjectKind::Bytes, &[]).unwrap())
            } else {
                Value::HeapRef(r)
            };
            let lo = if bad == 2 { Value::Int32(0) } else { Value::Int64(2) };
            let hi = Value::Int64(1);
            v.globals.extend_from_slice(&[receiver, lo, hi]).unwrap();
            for _ in 0..3 {
                step(&mut v);
            }
            let args = v.operand_stack.as_slice().to_vec();
            let report = run(&mut v, 1);
            assert_eq!(report.cycles_used, 4);
            assert_eq!(report.steps_executed, 0);
            assert_eq!(v.operand_stack.as_slice(), args);
            assert_eq!(
                trap_code(&report.reason),
                [TRAP_NULL_REFERENCE, TRAP_TYPE, TRAP_TYPE, TRAP_NUMERIC_DOMAIN][bad]
            );
            assert_eq!(v.heap.random_state(r).unwrap(), Pcg64::new(42));
            // Resume after fault with the retained generator and verify first word.
            v.globals[0] = Value::HeapRef(r);
            v.operand_stack.clear();
            v.operand_stack.push(Value::Int64(0)).unwrap();
            assert_eq!(run(&mut v, 1000).reason, LogicalFrameEndingReason::EndOfRom);
            assert_eq!(v.operand_stack[0], Value::Int64(0x86b1_da1d_7206_2b68u64 as i64));
        }
    }
    #[test]
    fn reset_unload_and_other_session_do_not_import_snapshot_handles() {
        let bodies = [
            ("PUSH_I64 42\nINTRINSIC 16384\nRET", sig(&[], &[1]), vec![], 0),
            ("GET_LOCAL 0\nRET", sig(&[1], &[1]), vec![], 0),
        ];
        let mut v = vm(&bodies);
        run(&mut v, 1000);
        let snapshot = v.operand_stack_top(1);
        let Value::HeapRef(r) = snapshot[0] else { panic!() };
        let owned = v.budget.clone();
        let mut other =
            VirtualMachine::from_image(support::image(&bodies).unwrap(), RuntimeLimits::default());
        assert!(matches!(
            other.prepare_call_with_args("1", &snapshot),
            Err(VmInitError::EntrypointArgumentsInvalid { trap_code: TRAP_INVALID_HANDLE, .. })
        ));
        v.initialize(support::bytes(&bodies)).unwrap();
        assert!(!v.heap.is_valid(r));
        assert_eq!(owned.used(RuntimeResource::GuestBytes), 0);
        assert_eq!(owned.used(RuntimeResource::HandleSlots), 0);
        assert!(matches!(
            v.prepare_call_with_args("1", &snapshot),
            Err(VmInitError::EntrypointArgumentsInvalid { trap_code: TRAP_INVALID_HANDLE, .. })
        ));
        v.prepare_boot_call().unwrap();
        run(&mut v, 1000);
        let owned = v.budget.clone();
        drop(v);
        assert_eq!(owned.used(RuntimeResource::GuestBytes), 0);
        assert_eq!(owned.used(RuntimeResource::HandleSlots), 0);
    }
}
