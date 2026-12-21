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
