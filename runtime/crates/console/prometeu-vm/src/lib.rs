#[cfg(test)]
extern crate self as prometeu_vm;
mod builtins;
mod catalog;
mod hash_intrinsics;
mod hashing;
mod intrinsic_contract;
pub use catalog::{builtin_constant_catalog_csv, intrinsic_catalog_csv};
pub use intrinsic_contract::{IntrinsicInlineImplementation, IntrinsicResults};
mod call_frame;
mod input_intrinsics;
mod math_intrinsics;
pub mod numeric;
mod random;
mod random_intrinsics;
pub use numeric::NumericError;
mod local_addressing;
// Keep the verifier internal in production builds, but expose it for integration tests
// so the golden verifier suite can exercise it without widening the public API in releases.
mod heap;
mod object;
pub mod resource_budget;
#[cfg(feature = "resource-diagnostics")]
pub mod resource_diagnostics;
mod roots;
// Bounded Registry preflight is consumed by the upcoming v1 image loader.
pub mod pbx_verify;
mod program_image;
#[allow(dead_code)]
mod registry_verifier;
pub use program_image::{ImageStringLease, ValidatedProgramImage};
// Image/session creation and native provenance consume this in step 19.
mod string_identity_index;
#[allow(dead_code)]
mod string_ledger;
// Registry-backed consumers are integrated with executable images in PLN-0176.
#[allow(dead_code)]
mod typed_storage;
#[allow(dead_code)]
mod value_contract;
#[cfg(not(test))]
mod verifier;
#[cfg(test)]
mod verifier;
mod virtual_machine;
mod vm_init_error;

pub use builtins::{
    AbiType, BuiltinConstKey, BuiltinConstMaterializer, BuiltinConstMeta, BuiltinConstSlotValue,
    BuiltinFieldMeta, BuiltinLayoutType, BuiltinScalarType, BuiltinTypeKey, BuiltinTypeMeta,
    BuiltinTypeShape, BuiltinValueError, IntrinsicCostModel, IntrinsicExecutionError,
    IntrinsicHostImplementation, IntrinsicImplementation, IntrinsicKey, IntrinsicMeta,
    builtin_constant_catalog, intrinsic_catalog, lookup_builtin_constant, lookup_builtin_type,
    lookup_intrinsic, lookup_intrinsic_by_id, materialize_builtin_constant,
};
pub use prometeu_hal::{HostContext, HostReturn, NativeInterface, SyscallId};
pub use virtual_machine::{
    BudgetReport, InspectionFrame, InspectionMapping, InspectionPage, InspectionValue,
    InspectionWrite, LogicalFrameEndingReason, VirtualMachine,
};
pub use vm_init_error::{LoaderPatchError, VmInitError};

pub use verifier::VerifierError;

#[cfg(feature = "resource-diagnostics")]
pub use virtual_machine::string_provenance_qualification;
