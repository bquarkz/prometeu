# Studio Specs

Owner: `studio`. Canonical source: `docs/specs/studio`.

This directory contains the normative Studio specification set.

## Default JavaFX 2 frontend

The sole frontend is `prometeu-studio-ui-javafx`.
[Specification 13](13.%20JavaFX%202%20Foundation%20Specification.md) defines
its presentation foundation; the [module guide](../../../studio/prometeu-studio-ui-javafx/README.md)
documents execution, themes, locales, fonts and verification.
[Specification 14](14.%20Integrated%20Play%20Specification.md) owns project
flow and Play. [Specifications 15](15.%20AI%20Workspace%20Presentation%20Specification.md)
and [16](16.%20Codex%20ACP%20Integration%20Specification.md) define AI and ACP.
The former JavaFX animation editor and generated-origin navigation are removed;
[specification 12](12.%20Animation%20Authoring%20Specification.md) retains the
neutral animation, compiler projection and MCP contracts.

## Purpose

Specs define the official Studio contract.

They exist to stabilize:

- the application shell,
- workspace responsibilities,
- interaction flows,
- service and event integration expectations,
- UX behavior that implementation should preserve.

## Expected Format

The exact structure may vary by document, but a Studio spec should usually contain:

1. Title
2. Status
3. Scope or Applies To
4. Purpose
5. Authority and Precedence
6. Normative Inputs
7. Core Rules
8. Non-Goals
9. Exit Criteria

## Writing Rules

- Write in normative language.
- Integrate only decisions that have already been closed.
- Keep design exploration and option analysis out of the spec body.
- Preserve clear boundaries between shell, workspace, and integration specs.

## Upstream Rule

Specs should normally be fed by:

1. agendas that frame the open Studio topic,
2. decisions that close the product or interaction choice,
3. plans that define propagation,
4. then spec integration.

If a spec edit would require guessing unresolved UI behavior, stop and surface the missing decision first.

## Current Corpus

The current Studio core corpus is:

1. [`1. Studio Shell and Workspace Layout Specification.md`](1.%20Studio%20Shell%20and%20Workspace%20Layout%20Specification.md)
2. [`2. Studio UI Foundations Specification.md`](2.%20Studio%20UI%20Foundations%20Specification.md)
3. [`3. Studio Components Module Specification.md`](3.%20Studio%20Components%20Module%20Specification.md)
4. [`4. Assets Workspace Specification.md`](4.%20Assets%20Workspace%20Specification.md)
5. [`8. Project-Local Studio State Specification.md`](8.%20Project-Local%20Studio%20State%20Specification.md)
6. [`9. Studio Core and Adapter Architecture Specification.md`](9.%20Studio%20Core%20and%20Adapter%20Architecture%20Specification.md)
7. [`10. DEV and Automation Specification.md`](10.%20DEV%20and%20Automation%20Specification.md)
8. [`11. MCP Tools and Project Knowledge Contract.md`](11.%20MCP%20Tools%20and%20Project%20Knowledge%20Contract.md)
9. [`12. Animation Authoring Specification.md`](12.%20Animation%20Authoring%20Specification.md)
10. [`13. JavaFX 2 Foundation Specification.md`](13.%20JavaFX%202%20Foundation%20Specification.md)
11. [`14. Integrated Play Specification.md`](14.%20Integrated%20Play%20Specification.md)
12. [`15. AI Workspace Presentation Specification.md`](15.%20AI%20Workspace%20Presentation%20Specification.md)
13. [`16. Codex ACP Integration Specification.md`](16.%20Codex%20ACP%20Integration%20Specification.md)

## Reading Order

Recommended order:

1. shell and workspace layout;
2. shared UI foundations;
3. components module policy;
4. assets workspace behavior;
5. project-local Studio state behavior;
6. Studio Core, adapter, composition, and external integration boundaries;
7. DEV authority, document handoff, automation operations/captures and phased integration gates;
8. MCP transport/tool schemas and project/language knowledge contracts.

## Current Wave Notes

The project window provides Gameplay, Assets, Banks, Data, Arenas, Prefabs, Code,
Shipper and AI. Backend and automation authority remain in neutral API/Core
services shared by JavaFX and MCP. Spring Boot composes the desktop application;
visual controls do not use a static service locator.

## Integrated MCP connection

DEC-0061 revises the baseline with Studio-owned `mcp --project` mode, grant-time
project discovery, scoped HTTP credentials, one-time scaffold/preparation and a
stable installation with bundled Java. Specs 8–11 define the lifecycle and
transport boundaries; spec 1 defines project creation. The integrated connection
acceptance and its limits are described in [spec 11](11.%20MCP%20Tools%20and%20Project%20Knowledge%20Contract.md#integrated-connection-acceptance-dec-0061).


See the [specification guide](../README.md) for compiler, language and provider boundaries.

- [Sprite and animation contract](12.%20Animation%20Authoring%20Specification.md) — core API, explicit ticks, shared bank authoring and generated factories.
