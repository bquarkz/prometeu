# Cross-language lowering qualification

The Java exporter supplies real protobuf graphs and hand-authored graph oracles.
Rust admits and lowers them, and checks behavior against explicit expectations:

| Former projection area | Independent checks |
| --- | --- |
| Profile, ordering and frame | All fixtures lower under core-v1; assembled, closure and trait tests assert image function order; closure and trait tests assert frame widths. |
| Constants, instructions and branches | Assembled checks signed integer and floating-point boundaries and source span; calls checks the builtin value and intrinsic ID; branch test checks byte offsets. Emission tests check deterministic output and instruction opcodes. |
| Registry and calls | Closure and trait tests assert linked type, function and member IDs, signatures, implementation table, stack effects and capture metadata. Calls test asserts direct-call image index, host binding, intrinsic ID, widths and span. |
| Metadata and diagnostics | Graph oracle checks lifecycle, ROM, source and semantic facts; lowering checks debug facts, capture signature and role. A stack-underflow test checks diagnostic source attribution, anchor, PC and facts. |
| Runtime and invalid contracts | VM executes six exported graphs, verifies the identity result and checks two specific traps. Synthetic host rejection is checked at load. Mutation tests reject duplicate IDs, missing call/global/branch references, invalid width and lifecycle role. |

These checks are not a field-for-field replacement for the historical Java
projection: they do not independently assert every instruction operand, registry
shape, constant or metadata field for every fixture. Several executable fixtures
discard intermediate results, so completion proves successful execution but not
all intermediate values. The ROM fixture traps on its first invalid read and does
not execute its later operations. The array-copy success fixture is exercised by
direct VM stepping; the historical headless frame-advance run observed a watchdog,
not frame completion. The synthetic host fixture verifies rejection at load and
does not execute its host call.

## Legacy validator inventory

| Legacy guarantee | Current qualification and remaining scope |
| --- | --- |
| Literal grammar and numeric bounds, finite float, absent versus zero widths | Wire-level typed values replace textual literal grammar. `assembled_lowering_preserves_boundaries_and_metadata`, `invalid_function_signature_and_nonfinite_literal_are_rejected` and `optional_call_width_absence_differs_from_wrong_explicit_value` cover selected cases; Java textual grammar is outside this wire boundary. |
| Entrypoint ordering, profiles, synthetic wrapper and lifecycle | `assembled_lowering_preserves_boundaries_and_metadata`, `malformed_graph_references_and_labels_are_rejected`, and the library unsupported-profile test cover representative cases. `lifecycle_requires_unique_entry_wrapper_guard_and_synthetic_identity` covers missing and ambiguous entrypoints, missing or duplicate boot guards, duplicate synthetic identity and absent wrapper; qualified entrypoint and lifecycle module variants remain untested. |
| Duplicate or dangling global/callable and bad calls, jumps and labels | `malformed_graph_references_and_labels_are_rejected`, `lowered_calls_preserve_targets_widths_and_host_binding` and `branch_labels_lower_to_instruction_byte_offsets` cover representative cases. Explicit zero widths and contradictory call names are not separately tested. |
| Registry references, owner/trait and method signatures | `implementation_rejects_missing_method_wrong_count_and_wrong_owner`, `invalid_function_signature_and_nonfinite_literal_are_rejected`, `lowered_closure_and_trait_references_target_linked_declarations`, and `registry` unit tests cover selected failure and linking cases; `trait_implementation_must_use_owner_receiver` rejects a wrong receiver; other trait method signature mismatches are not individually exercised. |
| Control flow, stack joins, RET and stack effect | `stack_join_mismatch_has_generated_anchor_and_join_pc`, `return_shape_and_unterminated_paths_are_rejected`, `stack_overflow_and_host_call_underflow_are_rejected` and existing `verifies_reachable_joins_and_rejects_bad_stack_heights` cover these rejection classes. |
| Intrinsics, hosts, builtins and profile gate | Interop checks host binding and intrinsic ID, host underflow and synthetic-host load rejection. Host-version range has a Rust unit test. The old validator's injected custom internal-extension opcode tests have no direct equivalent: protobuf graph instructions do not carry arbitrary IRVM extensions. Profile-specific opcode enablement and missing intrinsic signature are not separately tested here. |
| Source attribution | Lowering diagnostics test source/generated/unknown and source facts. Admission errors for indexed function and instruction paths retain facts and an absent byte PC; instruction spans and synthetic anchors retain attribution. A function-only source span is not promoted to an instruction detection site. Lifecycle reference errors use their own declared origin as source context; other non-indexed errors (including duplicate globals and absent lifecycle declarations) still lack an attached origin. Malformed or unknown wire fields cannot reliably be assigned an instruction. |

## Legacy PBX emission and preload inventory

| Legacy test family and guarantee | Rust/runtime evidence |
| --- | --- |
| `BytecodeEmitterTest`: syscall interning/order and ABI conflict | `emit::tests::host_calls_share_first_use_index_and_conflicting_abi_fails` checks sharing and conflict for one identity; `registry_v0::syscall_identity_validation_keeps_versions_distinct_and_rejects_duplicates` checks distinct versions and duplicate declarations. `emit::tests::distinct_host_imports_keep_first_occurrence_order` verifies three identities and their reused code indices. |
| `BytecodeEmitterTest`: intrinsic is not a syscall, constant interning, jumps, determinism | `lowered_calls_preserve_targets_widths_and_host_binding` checks canonical intrinsic ID and host, `lowering::tests::constants_and_java_utf16_order_are_preserved` checks interning/order, `branch_labels_lower_to_instruction_byte_offsets` checks byte targets, and `emitted_pbx_is_deterministic_and_loadable` checks deterministic output and decoding for ten exported graphs. `intrinsic_only_pbx_has_no_host_import_and_trap_cause_has_closed_range` verifies the intrinsic-only syscall table is empty. |
| `BytecodeEmitterTest` and `BytecodeFunctionLayoutBuilderTest`: debug and function layout | `emitted_debug_maps_every_instruction_including_rom_and_function_boundaries` checks every emitted instruction PC and function name, actual spans for a ROM graph, and contiguous function ranges; `registry_v0::export_and_debug_references_are_checked_and_table_tails_rejected` checks invalid debug references. `emit::tests::encodes_code_constants_debug_and_empty_registry_deterministically` checks missing-span sentinel. |
| `BytecodeLinkPrecheckServiceTest`: valid module, bad export, bad host index and unknown opcode | `registry_v0::full_pbx_validation_accepts_independent_minimal_fixture` and `export_and_debug_references_are_checked_and_table_tails_rejected` cover parsing and exports; `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image` checks host index bounds; `program_image::tests::verification_rejects_unreachable_bad_instructions_and_underflow` checks unreachable invalid instructions. |
| `BytecodePreloadVerifierServiceTest`: terminators, raw syscall, unknown opcode and limits | `return_shape_and_unterminated_paths_are_rejected` checks producer termination; `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image`, `verification_rejects_unreachable_bad_instructions_and_underflow`, and `registry_v0::work_retained_and_temporary_limits_refuse_before_publication` cover the sealed loader and limits. `program_image::tests::trap_cause_preload_checks_complete_nonzero_immediate` accepts cause 1 and 65535, rejecting zero and truncated immediates. |
| `BytecodeModuleTest`: mandatory syscall section, deterministic bytes and name length | `registry_v0::mandatory_empty_sections_are_required`, `complete_module_writer_matches_independent_minimal_bytes_and_refunds_scratch`, `name_limits_include_aggregate_and_empty_is_not_absent`, and interop deterministic emission cover these areas. `emit::tests::overlong_host_name_is_rejected_without_truncation` verifies an over-u16 host module name is rejected. |

ROM instructions were previously omitted from the emitted PC map. They now have
entries just like other instructions, including an unknown-span sentinel when no
source exists. This changes PBX debug-section bytes and hashes for graphs with ROM
operations; executable instructions, constants and registry are unaffected.

## Retired Java catalog and Registry tests

`IRVMInstructionTest` is covered by `prometeu-bytecode` decoder unit test
`registry_operands_have_exact_sizes_and_are_required`: it checks the exact
ARRAY_LEN and STRUCT_GET encoding widths, required operands and truncated inputs.

The Java backend's manual catalog and linked Registry are replaced by the Rust
compiler and runtime. These are the corresponding executable checks:

| Former test | Current checks |
| --- | --- |
| `IRVMIntrinsicProfileTest` | `prometeu-vm/tests/intrinsic_profiles.rs`: `schema_two_has_exact_columns_profiles_and_per_slot_nullable_lists`, `incompatible_descriptors_fail_instead_of_gaining_implicit_capabilities`, and `nullability_does_not_relax_existing_string_or_numeric_arguments`. Rust enum types make unsupported model tokens unrepresentable; descriptor validation rejects incoherent metadata. |
| `IRVMIntrinsicRegistryParityTest` | `prometeu-vm/tests/numeric_contract.rs`: `catalog_has_exact_ids_costs_names_and_canonical_constants` and `exported_artifacts_match_the_single_runtime_catalog`; `intrinsic_profiles.rs` checks all 108 identities and profiles; `random_contract.rs`: `catalog_reference_layout_effects_and_cost_models_are_exact`; `prometeu-irbackend/tests/interop.rs`: `java_fixture_matches_oracle` rejects a changed catalog fingerprint. The native `--catalog-only` conformance case checks the actual Rust PBX constant groups and float bits, random trace, unavailable input and invalid carrier/null/intrinsic rejection. The Java-only fixed runtime revision assertion is retired; catalog compatibility is checked by content fingerprints. |
| `LinkedRegistryTest` | `prometeu-irbackend/src/registry.rs`: `rejects_structural_type_cycle`, `builtin_and_array_aliases_share_structural_identity`, `rejects_dangling_type_reference`, `rejects_conflicting_duplicate_declaration`; `lower_registry.rs`: `link_deduplicates_builtins_and_structural_array_aliases` and `function_aliases_ignore_parameter_names_but_nominal_structs_stay_distinct`; `prometeu-bytecode/tests/registry_v0.rs`: `fn_keys_ignore_names_but_preserve_logical_parameter_and_result_order`, `fn_array_structural_cycles_reject_and_nominal_anchors_terminate`, `nominal_recursion_and_forward_references_terminate`, `record_flags_utf8_trailing_bytes_and_unknown_categories_fail`, and `invalid_references_are_not_indexed`. UTF-8 is enforced by protobuf/Rust strings and the PBX decoder; emitted name bounds are enforced by the runtime load budget. |

## Retired optimizer execution harness

Rust does not have the Java IRVM optimizer, so there is no optimized/unoptimized
pair to compare. The former harness's observable execution cases are covered as
follows:

| Former case | Native runtime evidence |
| --- | --- |
| Host call and intrinsic in one execution | `producer_handoff::finite_loop_preserves_host_order_direct_call_and_intrinsic_result` observes four `system.play_register` calls and the exact vec2 dot result 11. |
| Conditional branch and join | `execution_regressions::conditional_end_branches_return_only_on_the_taken_edge` executes both outcomes of both branch opcodes and checks the resulting value. |
| Loop and host effects | `producer_handoff::finite_loop_preserves_host_order_direct_call_and_intrinsic_result` checks three loop calls by accumulating their ordered return values to 6, termination, and a fourth call in the worker. |
| Direct caller/worker call order | `producer_handoff::named_arguments_preserve_source_effect_order_and_call_in_signature_order_without_debug` checks nested call side effects and result values; the loop test additionally observes the worker's fourth host result. |
| Deterministic output and admission | `interop::emitted_pbx_is_deterministic_and_loadable` compares native emitted bytes and loads them. |

These tests exercise the sealed runtime and actual native interface. They do not
claim equivalence between two optimizer modes or test Java IRVM's internal
opcode-elimination passes.

`IRVMProgramTest` checked that the Java IRVM module and separate emission plan
matched, or that a plan was derived from the module. Native lowering has one
representation and no separately supplied plan. Its `lowered_calls_preserve_targets_widths_and_host_binding`
checks the resulting call operands; emitted PBX is exercised by the runtime tests
above. `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image` rejects
raw syscall and unbound host calls at admission, while
`validate::reserved_tests::executable_host_binding_requires_identity_version_and_both_widths`
checks that native compiler input contains the host identity and both widths.

## Retired Java backend stage tests

| Former test guarantee | Current evidence |
| --- | --- |
| `BackendSafetyGateSUTest`: repeatable missing-callee failure and stable output | `interop::malformed_graph_references_and_labels_are_rejected` checks the same invalid graph twice, including code, path and message; `interop::emitted_pbx_is_deterministic_and_loadable` compares and loads ten native outputs. |
| Repeatable raw-syscall failure | `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image` checks repeated failures and the exact raw-syscall and hostcall-index variants. The Rust compiler does not accept a raw-syscall operation in its IR. |
| Repeatable optimizer and optimizer-stage checks | The Rust backend has no IRVM optimizer or optimized-IRVM stage. Their diagnostic and internal-plan cases are not applicable. |
| `EmitBytecodePipelineStageTest`: reject unknown/internal instructions and emit valid bytes | `interop::malformed_graph_references_and_labels_are_rejected` rejects an unrecognized input operation deterministically; `program_image::tests::verification_rejects_unreachable_bad_instructions_and_underflow` rejects an unknown PBX opcode even after HALT. `emit::tests::encodes_code_constants_debug_and_empty_registry_deterministically` asserts nonempty emitted code, decoded module, constants and debug facts. |
| `LinkBytecodePipelineStageTest`: reject out-of-range hostcall index | `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image` asserts the precise `HostcallIndexOutOfBounds` admission error, with repeated stable failure. |
| Missing optimized IRVM or missing Java bytecode module | Those intermediates and stages no longer exist. `BuilderPipelineServiceOrderTest::compileAndBuildRequireExplicitBackend` asserts that compilation and build reject an absent backend. |

## Independent PBX verification and diagnostic parity

The shared native verifier can audit PBX without binding hosts or publishing a VM
image. Runtime admission continues to bind hosts, enforce capabilities and run
mandatory bounded verification. Compiler-side full PBX preflight is optional;
`prometeu verify` provides the independent audit and exposes structured budget
refusals. Serialization resource failures remain distinct from verification
limits. `pbx_verify::tests` and `verify_cli` qualify symbolic hosts, runtime
capabilities, malformed input, profile selection and work/memory limits.

RET and join diagnostics retain their specific identities, typed heights,
function-relative PC and attribution. Undefined globals, missing callees and
direct-call stack underflow retain their canonical codes. The Java adapter's
`RustDiagnosticIntegrationTest` checks these through the native CLI. A duplicate
global reports the second declaration's primary span with unknown attribution
because the attribution model has no declaration location kind. Lifecycle
reference origins are source context. When an instruction span is absent, its
function span is related context, never the detection span.

## Final retirement: remaining Java suites

The following mapping records the component evidence for retirement. The
historical tests remain reproducible at the pinned
Java reference revision described in `tooling/scripts/pbx-conformance/JAVA-REFERENCE.md`.

| Former Java suite | Native/component evidence and outstanding qualification |
| --- | --- |
| `IRVMAttributionTest` | `legacy_validation::stack_join_failure_points_to_destination_and_preserves_heights`, `admission_never_uses_function_span_as_instruction_detection`, and `RustDiagnosticIntegrationTest` cover structured heights, PCs, source/generated provenance and related locations. Optimizer-pass locations were specific to the retired Java optimizer. |
| `IRVMValidatorTest` | `legacy_validation::return_shape_and_unterminated_paths_are_rejected`, `stack_join_mismatch_has_generated_anchor_and_join_pc`, and `stack_overflow_and_host_call_underflow_are_rejected` cover graph lowering; VM `registry_verifier::tests::jumps_reject_cross_range_and_mid_instruction_even_when_unreachable` and `stack_analysis_rejects_different_join_heights_and_accepts_a_bounded_loop` cover PBX verification. Custom internal IRVM extensions are not executable IRBackend variants. |
| `LowerToIRVMServiceTest` | `legacy_validation` covers signed/numeric cases, optional widths, signatures, lifecycle, qualified entrypoints and attribution; `interop::malformed_graph_references_and_labels_are_rejected` and `lowered_calls_preserve_targets_widths_and_host_binding` cover references and linked calls. Direct-call underflow and the three public identities are checked in Rust and by `RustDiagnosticIntegrationTest` across the CLI adapter. |
| `LowerToIRVMPipelineStageTest` | `RustDiagnosticIntegrationTest` covers Rust CLI/adaptor attribution, generated anchors, RET metadata, profile and missing input; direct-call failure codes are checked by the CLI adapter tests. Tests of Java IRVM objects are implementation-specific. |
| `VerifyBytecodePipelineStageTest` | VM `registry_verifier::tests::scratch_and_work_exhaustion_fail_with_context_and_no_counter_leak` checks typed bounded verifier failures; `pbx_verify::tests` and `verify_cli` cover independent audit and budget failures. Full producer-side PBX verification is optional under the new policy; runtime admission remains mandatory. Raw syscall admission is covered by `program_image::tests::raw_or_unbound_calls_cannot_reach_an_image`. |
