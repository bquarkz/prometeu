# General Compiler Specifications

Owner: `compiler/general`. Canonical source: `docs/specs/compiler`.

These specifications define shared frontend/backend acceptance, compilation,
linking, typed handoff and emission. They apply across supported languages.
[Language contracts](../compiler-languages/pbs/README.md) define PBS rules and
refer to this layer for shared policy rather than duplicating it.

## Authority and reading order

The runtime owns PBX binary layout, Core ISA, admission and VM execution.
Read the [mirror and provenance policy](../../../studio/docs/vm-arch/README.md) for that boundary.
Chapters 24–25 own the detailed compiler catalog/typed-Registry consumer contracts;
earlier pipeline, verification and matrix chapters reference them for these topics.
Equal storage widths never replace logical identity or transfer runtime authority.

Start with pipeline entry points (23), then name/linking (14), typed handoff (25),
lowering/optimization (20–21), runtime/catalog integration (16, 18, 24), and
conformance/verification/compatibility (13, 17, 19, 22). Existing chapter numbers
are stable and do not imply language-version numbers.

## Chapter index

- [13. Conformance Test Specification](13.%20Conformance%20Test%20Specification.md)
- [14. Name Resolution and Module Linking Specification](14.%20Name%20Resolution%20and%20Module%20Linking%20Specification.md)
- [15. Bytecode and PBX Mapping Specification](15.%20Bytecode%20and%20PBX%20Mapping%20Specification.md)
- [16. Runtime Execution and Initialization Specification](16.%20Runtime%20Execution%20and%20Initialization%20Specification.md)
- [17. Compatibility and Evolution Policy](17.%20Compatibility%20and%20Evolution%20Policy.md)
- [18. Standard Library Surface Specification](18.%20Standard%20Library%20Surface%20Specification.md)
- [19. Verification and Safety Checks Specification](19.%20Verification%20and%20Safety%20Checks%20Specification.md)
- [20. IRBackend to IRVM Lowering Specification](20.%20IRBackend%20to%20IRVM%20Lowering%20Specification.md)
- [21. IRVM Optimization Pipeline Specification](21.%20IRVM%20Optimization%20Pipeline%20Specification.md)
- [22. Backend Spec-to-Test Conformance Matrix](22.%20Backend%20Spec-to-Test%20Conformance%20Matrix.md)
- [23. Compiler Pipeline Entry Points Specification](23.%20Compiler%20Pipeline%20Entry%20Points%20Specification.md)
- [24. Runtime Catalog Support Specification](24.%20Runtime%20Catalog%20Support%20Specification.md)
- [25. Typed Registry and PBX v0 Specification](25.%20Typed%20Registry%20and%20PBX%20v0%20Specification.md)
- [26. Typed ROM Asset Binding Specification](26.%20Typed%20ROM%20Asset%20Binding%20Specification.md)

## Editorial and workflow rules

Write specs in English with title, status, scope, authority, normative rules,
non-goals and conformance/exit criteria. Keep one owner per detailed contract;
summaries link to it. Only settled decisions may change normative behavior.
Engineering discussions, decisions and plans live in the enclosing workspace's
AI Engineering project; they are not a parallel specification source.

See the [specification guide](../README.md) for other domains.
