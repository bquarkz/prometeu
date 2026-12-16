# PBS production authoring contracts

Owner: compiler/pbs. Target: Game. SDK/stdlib major: 1.

This guide, `cases.json`, and every project below are installed references from
the existing PBS provider. Read this guide as
`pbs:example:game:1:production/GUIDE.md`; project files use the same prefix followed
by `production/projects/<case>/<relative-file>`. This is one extension of the
existing example tree, not a second specification or reference catalogue.

Each project contains its own `prometeu.json`, source and barrel files. Build a
positive project's root with the ordinary compiler pipeline. The dependency
example includes its local dependency and the existing resolver's empty registry.
The metadata in `cases.json` identifies normative reference IDs, expected source
diagnostics/phases and execution classifications. Deliberately invalid projects
are separate from the positive projects and are never built as their modules.

## Authoring patterns

| Contract | Project(s) | Expected observation | Normative reference |
| --- | --- | --- | --- |
| File, module and public visibility | `authoring`, `private-sibling`, `private-overload` | The valid sibling reads admitted `mod` globals; omitted declarations and omitted overloads reject. | `pbs:spec:3` §5.2; `pbs:spec:4` production module conformance |
| Public API with private helpers | `authoring`, `private-helper` | `Box.value()` works from another module, while `Hidden` remains private and cannot be imported. | `pbs:spec:4` §3.4 and production module conformance |
| Shared global/service identity | `authoring`, `equivalent-addresses` | Mutations are observed through the defining API; `Counter` keeps singleton identity; quoted/raw imports share one storage. | `pbs:spec:4`; `pbs:spec:9` |
| Global construction and Init | `authoring`, `global-factory` | Direct `new` constructs private state; file Init makes trace 70/count 1; project Init observes 71 before Frame. Three frames prove Init does not repeat. A global factory rejects. | `pbs:spec:4` §3.4; `pbs:spec:9` §6.1 |
| Strict boolean operators and safe guards | `booleans`, `eager-and-bounds`, `eager-or-bounds` | Every `&&/and/||/or` variant produces ordered trace 12 for both left values. Nested `if` skips unsafe access; eager RHS controls fault. | `pbs:spec:9` §7.1 |
| Optional vacancy versus bounds | `optional`, `bounds-negative`, `bounds-length`, `bounds-empty` | Valid vacancy selects fallback once; a filled position skips it. Invalid indices fault with TRAP_OOB (3), before `else` can help. | `pbs:spec:9` §9; `pbs:spec:14` |
| Exact project-name addressing | `authoring`, `equivalent-addresses`, `escaped-name`, `dependency`, address negatives | Own and dependency names with hyphens work. Quoted/plain names retain canonical identity; escaped names retain exact decoded bytes/characters. | `pbs:spec:3` §6.1; `pbs:spec:5` §3.3–3.4 |
| Current SDK imports | `gfx` | `Gfx.fill_rect` compiles with `Color` from `@core:color`, including quoted reserved project names. | `pbs:spec:5` §5.2; installed `pbs:sdk:game:1:sdk/gfx/main.pbs` and `pbs:sdk:game:1:core/color/main.pbs` |

### Choosing visibility and initialization

Keep construction and its helper types in the defining module, then export a
usable public operation. In `authoring`, the caller obtains a public `Box` from
`getBox()` or `makeBox()` without naming the private `Hidden` type. The state file
constructs its global with supported `new`; the procedural factory is called in
an admitted Init body. The project never invents a placeholder or manually runs
bootstrap again. Read the complete source and barrels together.

Omitting a declaration from the barrel keeps it file-private. `mod` admits
sibling-file access, while `pub` admits other modules. Publishing one overload
does not publish another signature. Helpers do not need to become public because
their implementation participates in a public operation.

### Boolean guards and array fallback

PBS boolean conjunction/disjunction are eager. Both operands execute, left to
right, once each unless an abrupt completion intervenes. Use nested `if` for an
access that must depend on a bounds check. Array `.length` is a long-valued
property; array literals need their existing contextual element type.

`values[index] else fallback()` handles a valid empty position. It does not catch
a trap from an invalid index. The faulting projects deliberately demonstrate
negative, equal-to-length and empty-array accesses, plus false conjunction and
true disjunction whose right operand still executes. A generic fault is not
sufficient: the qualifier requires bounds code 3. Positive assertions deliberately
divide by zero when their expected state/effects are wrong, causing qualification
to fail rather than quietly completing frames.

### Project-name strings

Use `@"zelda-1":inventory` or `@"physics-2d":api`. Existing `@game:state` remains
valid and resolves identically to `@"game":state`. The five ordinary string
escapes are `\\`, `\"`, `\n`, `\r`, `\t`; they are decoded once. No trimming, case
folding, slug conversion, text block, interpolation or path interpretation occurs.
Only the project segment can be quoted. The common manifest/dependency graph
still owns identity and discovery.

Quoting `sdk` or `core` preserves stdlib-only resolution. `@app` means a project
actually named `app`, not a self alias. Unknown decoded names fail resolution;
blank names, invalid escapes and unquoted hyphens are source failures. A matching
frontend version is required for new quoted source; no stdlib-major or runtime
ABI change is implied. Installed qualification also checks generated animation
under `zelda-1`, plus real LSP analysis, dependency navigation and completions.

## Diagnostics and examples

| Diagnostic/outcome | Rule and selected example |
| --- | --- |
| `E_SEM_GLOBAL_UNSUPPORTED_INITIALIZER` | PBS 4 §3.4: `global-factory` rejects; `authoring` shows admitted direct construction and procedural Init. |
| `E_LINK_IMPORT_SYMBOL_NOT_PUBLIC` | PBS 3 visibility/PBS 4: `private-helper` rejects importing Hidden; `authoring` uses its public owner API. |
| `E_SEM_APPLY_NON_CALLABLE_TARGET` | PBS 4: `private-sibling` cannot call a declaration omitted from the barrel. |
| `E_SEM_APPLY_UNRESOLVED_OVERLOAD` | PBS 4: `private-overload` cannot select a non-admitted signature. |
| `E_PARSE_EXPECTED_TOKEN` | PBS 3 §6.1: `blank-name` and `unquoted-hyphen`; use a nonblank quoted project segment. |
| `E_LEX_INVALID_STRING_ESCAPE` | PBS 3 strings: `malformed-escape`; use only the existing five escapes. |
| `E_LINK_IMPORT_MODULE_NOT_FOUND` | PBS 5 resolution: `unknown-name` and `reserved-missing`; quoting does not supply a project or bypass reserved spaces. The existing implementation reports this resolver check in the linking phase. |
| TRAP_OOB / Bounds, code 3 | PBS 14 execution: `bounds-*` and `eager-*-bounds`; this is not a compiler rejection and `else` does not suppress it. |

The current explanation schema has no navigable reference-ID field for these
mappings. This explicit installed guide supplies the links without changing the
public diagnostic schema or having Studio infer semantics from messages.

## What qualification proves

The installed gate reads these references from candidate JARs outside the
checkout, verifies their normative references and compiles every positive and
negative project. It records source/JAR/catalog/PBX/cartridge identities and
preserves expected diagnostic codes and phases. The maintained qualifier then
uses the existing headless protocol harness to execute required artifacts for
three frames or the exact expected fault, and checks worker termination.

Resource discovery, compilation, expected rejection, PBX generation and execution
are separate observations. Gfx requires installed API compilation; graphical
execution and pixel validation are not claimed by this gate. No runtime source
write, new guest test syntax, visual regression or installed runtime distribution
qualification is implied. The frozen 28-case production regression stays separate
and unchanged.
