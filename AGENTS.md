## Source Code Formatting

All source code must follow the project's formatting standards.

Before completing any implementation, execute:

    make -C tooling format
    make -C tooling format-check

Formatting violations must be corrected before reporting
the task as complete.

Do not modify formatter configuration or suppress formatting
violations to accommodate newly generated code.

## Java naming

Use PascalCase for acronyms in Java type names, for example `PbsFrontendProvider`.

## Working in this repository

Use the relevant domain skill in `.agents/skills/`. For work across domains or
roles, use `prometeu-orchestration` to pick a workflow. Handle small changes
directly. When delegation is authorized and available, give each agent a bounded
task and coordinate writes to shared files before integrating results. See the
[agent inventory and validation notes](docs/engineering/codex-agents.md).

Choose focused checks for the behavior affected. Follow
[the tooling guide](tooling/README.md) for the scope of `make -C tooling verify`.
Report which checks ran and their results. For a `verify` run, record its
manifest and status. A dry run records `PLANNED`; report an interrupted or
failed run as such.
