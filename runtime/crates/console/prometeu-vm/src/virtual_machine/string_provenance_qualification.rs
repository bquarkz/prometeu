//! Opt-in diagnostics for the actual native provenance boundaries.
use super::*;
use crate::ValidatedProgramImage;
use std::{hint::black_box, sync::Arc};

pub struct Fixture {
    vm: VirtualMachine,
    owners: Vec<Arc<str>>,
    image_hit: Arc<str>,
    miss: Arc<str>,
}
impl Fixture {
    pub fn new(image: Arc<ValidatedProgramImage>, count: usize) -> Self {
        let Value::String(image_hit) = image.constants().last().unwrap() else { panic!() };
        let image_hit = image_hit.clone();
        let mut vm = VirtualMachine::from_image(image, Default::default());
        let ledger = crate::string_ledger::StringLedger::new(vm.budget.clone()).unwrap();
        let owners = (0..count).map(|_| ledger.import("same").unwrap()).collect::<Vec<_>>();
        vm.strings = Some(ledger);
        vm.operand_stack.push(Value::String(image_hit.clone())).unwrap();
        vm.operand_stack.push(Value::String(owners.last().unwrap().clone())).unwrap();
        Self { vm, owners, image_hit, miss: Arc::from("same") }
    }
    pub fn auxiliary_bytes(&self) -> u64 {
        self.vm.budget.used(RuntimeResource::AuxiliaryBytes)
    }
    pub fn work(&self) -> [usize; 4] {
        let image = self.vm.validated_image.as_ref().unwrap();
        let session = self.vm.strings.as_ref().unwrap();
        let (ih, iw) = image.lookup_work(&self.image_hit);
        let (im, mw) = image.lookup_work(&self.miss);
        let (sh, sw) = session.lookup_work(self.owners.last().unwrap());
        let (sm, tw) = session.lookup_work(&self.miss);
        assert!(ih && sh && !im && !sm);
        [iw, mw, sw, tw]
    }
    pub fn run(&mut self, workload: &str) {
        match workload {
            "image_hit" => {
                black_box(
                    self.vm
                        .validated_image
                        .as_ref()
                        .unwrap()
                        .retains_string(black_box(&self.image_hit)),
                );
            }
            "image_miss" => {
                black_box(
                    self.vm.validated_image.as_ref().unwrap().retains_string(black_box(&self.miss)),
                );
            }
            "session_hit" => {
                black_box(
                    self.vm
                        .strings
                        .as_ref()
                        .unwrap()
                        .retains(black_box(self.owners.last().unwrap())),
                );
            }
            "session_miss" => {
                black_box(self.vm.strings.as_ref().unwrap().retains(black_box(&self.miss)));
            }
            "import_hit" => {
                black_box(
                    self.vm
                        .import_string_value(&Value::String(self.owners.last().unwrap().clone()))
                        .unwrap(),
                );
            }
            "import_miss" => {
                black_box(self.vm.import_string_value(&Value::String(self.miss.clone())).unwrap());
            }
            "snapshot_mixed" => {
                black_box(self.vm.operand_stack_top(2));
            }
            _ => panic!("unknown workload"),
        }
    }
}
