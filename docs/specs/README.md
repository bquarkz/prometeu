# Specification Guide

Specifications live under this tree and are organized by contract owner:

| Owner | Canonical corpus | Responsibility |
| --- | --- | --- |
| `compiler/general` | [General compiler](compiler/README.md) | Shared compilation, linking, typed handoff, emission and acceptance |
| `compiler/pbs` | [PBS language](compiler-languages/pbs/README.md) | PBS source, semantics, SDK and frontend projections |
| `packer` | [Packer](packer/README.md) | Assets, artifacts, packing and diagnostics |
| `studio` | [Studio](studio/README.md) | Shell, workspaces, adapters and visual/automation integration |

New compiler languages receive their own corpus under `compiler-languages/`.
Shared compiler policy stays in `compiler/`; PBS is not the root for other domains.

Each domain README provides a chapter index and reading order. Numbered chapters
are normative within their stated scope. Feature chapters own their detailed
contracts; cross-cutting chapters reference those rules rather than maintaining
competing versions. Write specifications and durable lessons in English.

The runtime repository owns PBX, ISA, admission and VM execution. Studio's
[VM architecture references and shared catalogs](../../studio/docs/vm-arch/README.md) describe
their provenance and generation.

Engineering discussions, decisions, plans and execution evidence are maintained
in the enclosing workspace's [AI Engineering central](../../AGENTS.md).
See [repository instructions](../../AGENTS.md).

## Navigation verification

For the current workspace documentation collections and installed PBS page
checks, follow the [workspace documentation index](../README.md#check-documentation-links).
The unrestricted Studio scan also checks Markdown outside the canonical collection.
