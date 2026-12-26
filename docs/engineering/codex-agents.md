# Codex agents in Prometeu

In a new Codex session with the project trusted, explicitly request the roles
when the task benefits from delegation. Handle small changes directly. The
main agent sets the scope, coordinates edits, and checks the diff and
validation results before delivery.

## Inventory

There was a root `AGENTS.md`, with no
nested instructions or overrides found in the repository. The `.codex/`
directory did not yet exist.

| Shared file or directory | Responsibility |
| --- | --- |
| [AGENTS.md](../../AGENTS.md) | Formatting, Java naming, workflow selection, and validation evidence. |
| [Configuration](../../.codex/config.toml) | Limits concurrency to three subagents. Each role sets its model and reasoning effort in its own profile. |
| [architect](../../.codex/agents/architect.toml) | Investigates contracts and returns a plan with references, risks, and checks. |
| [engineer](../../.codex/agents/engineer.toml) | Implements changes within the assigned scope and reports the diff and validation results. |
| [reviewer](../../.codex/agents/reviewer.toml) | Examines a diff and reports actionable defects by severity. |
| [consultant](../../.codex/agents/consultant.toml) | Compares alternatives when architectural, product, or educational decisions are at an impasse. |
| [operator](../../.codex/agents/operator.toml) | Carries out inventories and defined steps with explicit criteria. |
| [Orchestration](../../.agents/skills/prometeu-orchestration/SKILL.md), [architecture](../../.agents/skills/prometeu-architecture/SKILL.md), [engineering](../../.agents/skills/prometeu-engineering/SKILL.md), and [review](../../.agents/skills/prometeu-review/SKILL.md) | Shared methods with inputs, outputs, and examples. |
| [Assets](../../.agents/skills/prometeu-assets-cartridge/SKILL.md), [audio](../../.agents/skills/prometeu-audio-pipeline/SKILL.md), and [graphics](../../.agents/skills/prometeu-graphics-pipeline/SKILL.md) | Contracts for packaging, handling, and presenting resources. |
| [Firmware](../../.agents/skills/prometeu-firmware-host/SKILL.md), [VM](../../.agents/skills/prometeu-vm-engineering/SKILL.md), and [PBS compiler](../../.agents/skills/prometeu-pbs-compiler/SKILL.md) | Lifecycle, execution, language, and boundaries between producers and consumers. |
| [Studio](../../.agents/skills/prometeu-studio-development/SKILL.md), [contract evolution](../../.agents/skills/prometeu-contract-evolution/SKILL.md), and [quality](../../.agents/skills/prometeu-quality-gate/SKILL.md) | Editor and Scene, compatibility across products, and delivery validation. |

The inventory session exposed system and IDE skills, JetBrains IDEA and Air
tools, and plugins and connectors for media, Google Drive, Pages, Sites, and
other ChatGPT apps. The project profiles work with the checkout and require
no personal connections. Personal configuration, authentication, and history
were outside the inventory's scope.

The local CLI was `0.166.0` with `multi_agent` enabled. The inventory
session's catalog included GPT-6.3 Astra, GPT-6.2 Astra/Sol, GPT-6.1 Terra/Sol,
GPT-6 Astra/Sol/Luna, and GPT-5.6 Luna. Common reasoning effort levels were
`low`, `medium`, `high`, `xhigh`, and `max`. The latest Astra variants,
GPT-6.2 Sol, and GPT-6.1 Terra also offered `ultra`. Only GPT-6.3 Astra
offered `persistent`. Availability and defaults depend on the session. See
the [Codex configuration reference](https://developers.openai.com/ja-JP/docs/config-file/config-reference).

## Models and reasoning effort

| Role | Model | Effort | Rationale |
| --- | --- | --- | --- |
| Architect | `gpt-6.2-astra` | `medium` | Traces contracts and dependencies across components while keeping routine planning at medium effort. |
| Engineer | `gpt-6.2-sol` | `medium` | Balances implementation speed with enough reasoning to make and validate a scoped change. |
| Reviewer | `gpt-6.2-sol` | `high` | Gives the reviewer more room to trace regressions and check evidence before changes land. |
| Consultant | `gpt-6.3-astra` | `high` | Reserves the strongest model for occasional decisions with difficult tradeoffs. |
| Operator | `gpt-6-luna` | `low` | Keeps repeatable checks and inventories inexpensive. |

A session needs access to the configured model for each role it invokes. If a
model is unavailable, report the failure and use the direct workflow or choose
an available model explicitly.

## Conflicts and gaps

| Finding | Resolution |
| --- | --- |
| Skills referred to removed tests and missing PBX fixture producers. | The instructions now point to existing code and state the harness prerequisites. |
| The quality skill referred to coverage floors and a mandatory suite list. | The Makefile defines the stages of `verify`. Record the manifest and status, which is `PLANNED` for a dry run. |
| Delivery rules appeared in domain skills. | The skills point to `AGENTS.md` and the tooling guide. |
| The repository ignored `.codex/` by default. | The exceptions cover the config file and the five shared profiles. |
| Sessions and clients expose different capabilities. | The direct workflow remains available. When it affects delivery, report which role or configuration failed to load. |

## Validation guide

Use a disposable worktree for trial changes. Compare with direct execution
from the same revision. Record elapsed time, roles invoked, defects found,
references, duplicated work, intervention, and usage when the client reports it.

| Scenario | Expected evidence |
| --- | --- |
| Small change | A focused diff and a relevant check with zero subagents. |
| Studio refactor | The engineer changes a single module within the assigned scope and runs a focused test. |
| Intentional defect | The reviewer identifies the missing origin check in `SceneArenaStore` and explains its trigger and impact. |
| Studio ↔ runtime contract | The architect identifies the producer, artifact, consumer, and existing tests. |
| Arena or collision | The plan identifies session ownership, lifecycle, and runtime constraints. |
| Unavailable model | The session records the failure and identifies any fallback it used. |
| Independent areas | Two agents work concurrently and their changes integrate without conflicts. |
| Shared files | The orchestrator assigns one writer at a time and checks the combined diff. |

## Pilot results

The CLI started a new session in a disposable worktree at the inventory
revision and loaded all five profiles by their configured names. A
preliminary trial with `--ephemeral` failed to create subagents because the
CLI could not find the session history. The functional trial used a regular
session.

| Scenario | Observed result |
| --- | --- |
| Small change | The main agent edited a page and checked four links in about 15 seconds with zero subagents. |
| Studio refactor | The engineer simplified `CompletionRequest` in 36 seconds. Both `CompletionContractTest` cases passed when run directly with JUnit, and the edited file passed Google Java Format. Environment restrictions prevented Gradle from completing in the trial worktree. |
| Intentional defect | In 16 seconds, the reviewer showed that removing the origin check in `SceneArenaStore` lets a reference from another session close a local arena if both share the same token. The reviewer inspected the code. The existing session isolation test passed in the main workspace. |
| Studio ↔ runtime contract | In 37 seconds, the architect traced `PbsArenaRomAuthoring` and the bootstrap through PBS assembly, `dispatch.rs`, and `SceneArenaStore`. The architect identified projection and lifecycle tests. |
| Arena or collision | In 18 seconds, the consultant identified that publication and readiness happen at different points, and that aborting provisional arenas and closing published arenas call for different checks. |
| Unavailable model | The CLI rejected a fictitious model with exit code 1 and an explicit error. The trial took about 8 seconds and did not switch models. |
| Independent areas | The architect, engineer, and reviewer worked concurrently, with the engineer owning the code edit. The consultant and operator then worked in parallel. During configuration work, contributors also edited profiles, new skills, and existing skills in separate directories. |
| Shared files | Two operators edited the same Markdown file in sequence. The first finished before the second began, and the final comparison found both lines exactly once in the expected order. The session took about a minute. |

The main pilot session took about 150 seconds. The CLI reported 687,488
input tokens, including 652,142 cached tokens, and 3,600 output tokens for
the main conversation. The direct baseline traced the contract and reviewed
the defect in about 81 seconds, with 230,010 input tokens, including 205,424
cached tokens, and 2,441 output tokens. The direct run also found the defect
and cited the isolation test. The main conversation metrics do not break down
usage by role. The pilot also implemented and tested a refactor and validated
documentation, so the two runs had different scopes. None of the scenarios
required user intervention.

The architect and reviewer both traced the arena, an overlap that one agent
working directly could avoid. Use the consultant when an assumption needs
challenging. In this pilot, the consultant distinguished publication from
readiness. The operator checked links, a step the main agent could handle
directly for a small change.

In the main workspace, `make -C tooling format`,
`make -C tooling format-check`, and the focused session isolation test
passed. The full `verify` workflow was outside the scope of this
documentation and configuration change.
