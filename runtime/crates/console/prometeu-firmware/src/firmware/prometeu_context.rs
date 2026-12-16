use crate::firmware::boot_target::BootTarget;
use prometeu_hal::{InputSignals, RuntimePlatform};
use prometeu_system::{PrometeuHub, SystemOS};

pub struct PrometeuContext<'a> {
    pub os: &'a mut SystemOS,
    pub hub: &'a mut PrometeuHub,
    pub boot_target: &'a BootTarget,
    pub signals: &'a InputSignals,
    pub platform: &'a mut dyn RuntimePlatform,
}
