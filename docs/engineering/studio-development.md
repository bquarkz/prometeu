# Studio Development Guide

Run commands from the Studio repository root unless stated otherwise.
This guide covers installation, native runtime qualification, external tooling
and opt-in integration checks. See the [project README](../../studio/README.md) for the
application overview and basic build commands.

## Localized compiler diagnostics in Problems

The Code workspace can display compiler diagnostics in the Studio language while
retaining the producer's original message for fallback and code-action matching.
The compiler emits a code, a template ID, named string parameters,
the original message and a source span. The compiler projection carries the
template and parameters in `templateId` and `templateParameters`; the language
service transfers them to the editor presentation. Problems selects a template
using the diagnostic's language and the current Studio language. Switching the
Studio language refreshes visible rows without editing or reanalyzing the file.

For example, the PBS ignored-return warning is emitted with:

```java
diagnostics.warning(
    "W_SEM_IGNORED_VALUE", "pbs.ignored-value.call",
    Map.of("callee", "Color.rgb"),
    "The return value of 'Color.rgb' is unused", span);
```

The original message is still the fallback and remains available to code-action
matching. A different meaning or parameter set needs its own stable template ID;
do not infer parameters by parsing the rendered English message. For example,
the ignored-expression variant uses `pbs.ignored-value.expression`, with no
callee. Diagnostic codes, severity, ranges and producer messages are not changed
when a translation is selected.

Translations currently live in the Studio UI UTF-8 bundles:

- `prometeu-studio-ui-javafx/src/main/resources/p/studio/ui/javafx/i18n/messages_en.properties`
- `prometeu-studio-ui-javafx/src/main/resources/p/studio/ui/javafx/i18n/messages_pt_BR.properties`

The key is `code.diagnostic.<language-id>.<template-id>`. For the example above,
the language ID is `pbs` and the template ID is `pbs.ignored-value.call`, so
the bundle entries are:

```properties
code.diagnostic.pbs.pbs.ignored-value.call=The return value of '{callee}' is unused
code.diagnostic.pbs.pbs.ignored-value.call=O valor de retorno de '{callee}' não é utilizado
```

Put the first entry in the English file and the second in the Brazilian
Portuguese file; do not put both in the same properties file. Diagnostic
templates are raw strings, not `MessageFormat` patterns: ordinary apostrophes
are literal, and `{callee}` names a producer-supplied parameter. Placeholder
names start with an ASCII letter and contain only ASCII letters, digits or
underscores. Parameter values are inserted literally. Keep the same required
parameters and meaning in each language.

If the current language has no matching entry, the structured issue is omitted
by the diagnostic payload budget, or a required parameter is missing, Problems
shows the original message. This is a per-diagnostic fallback; untranslated
diagnostics need not be translated to use the mechanism. Other producer
languages can use their own language ID and template IDs, with matching bundle
entries. This mechanism currently covers the Problems view; it does not
automatically translate every diagnostic emitted by the compiler, every other
Studio surface, or external LSP clients.

When adding a translation, check the emitted template and parameters, both
language bundles, the original-message fallback and any affected code action.
For an end-to-end check, open a PBS source containing `Color.rgb(1, 2, 3);` as
an expression statement, open Problems, and switch between English and Portuguese
in **Prometeu Studio > Preferences**. The warning text should change while its
code and location stay the same. The focused automated checks can be run with:

```sh
./gradlew :prometeu-compiler:frontends:prometeu-frontend-pbs:test \
  --tests p.studio.compiler.pbs.PbsDiagnosticsContractTest
./gradlew :prometeu-app:prepareDevClasspath
./gradlew -p ../integration-tests test \
  --tests p.studio.app.lsp.InProcessLanguageWorkspaceTest
./gradlew -p ../integration-tests test -Pprometeu.desktop=true \
  --tests 'p.studio.app.StudioLanguageDocumentationDesktopTest.builtinDocumentationHoverFollowsStudioLanguage'
```

## Native Runtime Installation and Qualification

Build the native umbrella distribution with `make -C ../tooling build-runtime`.
It packages `prometeu`, `prometeu-runtime` (desktop/Studio Play) and
`prometeu-headless` (deterministic automation). Select the extracted
installation path printed by the command in Studio. The run manifest records its
archive and executable hashes.
An unchanged dispatcher can belong to several releases: Studio selects a profile
only when all three executable hashes match the same qualified bundle.

After changing a native binary, qualify the actual installation before building
or launching Studio with its updated catalog:

```sh
make -C ../tooling venv
../tooling/.venv/bin/python ../tooling/scripts/qualify.py \
  --studio . \
  --runtime /absolute/path/to/the/printed/installation
```

This command executes the native glyph, scene and sound 16/17 preload boundary tests afresh, verifies
the evidence and executable identities, then writes standalone evidence under
`prometeu-app/build/qualification-resources`. It neither builds a replacement
runtime nor changes the execution guard. A failed qualification publishes no evidence.
The native build stays independent of the JVM; qualification is an explicit
consumer verification step, separate from pressing Play.

## Installation and IntelliJ Development

Build and stage the complete distribution, including its Java runtime:

```bash
./gradlew :prometeu-app:stageStudioInstallation
```

The macOS default is `~/Library/Application Support/Prometeu/Studio/current`.
Staging validates a new version before atomically changing `current`, retaining
older versions for rollback and running processes. Native client registration
uses absolute paths and argument arrays, independent of shell PATH:

```text
command: <installation>/current/runtime/bin/java
args: ["-cp", "<installation>/current/lib/*", "p.studio.app.StudioLauncher", "mcp", "--project", "<absolute-project-root>"]
```

For development, use an isolated installation:

```bash
./gradlew :prometeu-app:stageStudioInstallation -PstudioInstallationRoot=/absolute/dev-installation
```

In IntelliJ, run/debug `p.studio.app.StudioLauncher` with the `prometeu-app`
runtime classpath and VM option `-Dstudio.installationRoot=/absolute/dev-installation`.
The desktop and client-owned connector are separate JVMs. To debug the latter,
add the development-only VM argument
`-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005`
before `-cp` in the local MCP entry, restart that MCP process, then use IntelliJ's
**Remote JVM Debug** on localhost:5005. Do not commit this local configuration.
Because manual edits to the managed entry are protected, restore its original
content before using preparation again. Regular registration never enables JDWP.

## External Coding Agents (MCP)

Studio includes its own `mcp --project <absolute-root>` mode. Install/stage
Studio with its bundled Java runtime; project creation and opening prepare enabled
client integration without granting project control. The client-owned connector
uses protected, transient `.studio/mcp/connection.json`; the permanent
`.codex/config.toml` entry contains installed Java/classpath/root arguments, not
credentials. Unrelated client settings are preserved, and tracked or conflicting
Studio entries require deliberate resolution.

The current frontend has no DEV workspace or manual external grant/reclaim buttons.
Integrated AI activity uses project authority as described in the
[AI workspace contract](../specs/studio/15.%20AI%20Workspace%20Presentation%20Specification.md)
and [ACP integration contract](../specs/studio/16.%20Codex%20ACP%20Integration%20Specification.md).

Run the integrated agent scenario with its controlled MCP peer from `studio/` using
`./gradlew :prometeu-app:prepareDevClasspath`, then
`./gradlew -p ../integration-tests test --tests p.studio.app.mcp.IntegratedAiMcpTest`.
The explicit `./gradlew :prometeu-app:integratedAiLiveTest` task stages Studio and
runs the same scenario with the configured ACP adapter and an existing login.
Pass `-PstudioCodexAcp=/path/to/adapter` to select an adapter for that run.
The external task protocol retains its explicit authorization requirements; opening
a project or connecting a client alone does not grant access. Task identities and
operation receipts do not survive desktop restart.

### Source navigation

The **Learn** panel in the Code tab has two tabs. **Reference** groups the
documented public API by source. Select a colored folder such as SDK or Core to
browse its exported symbols. **Knowledge Trails** collects authored guides
such as *Mixing colors*. A guide can explain how several APIs work together or
describe an implementation detail.

Search covers both tabs and stays available while reading. Use **Back** after
opening a result to return to the query and its selected result. Select
**Learn** to return to the index. Use F1 in the editor for documentation on an
internal declaration.

The clock opens **Recent** documentation, with the most recently viewed articles
and symbols first. The bookmark opens the project's favorites. Use the bookmark
on an article or symbol to save the current destination, including its section.

The Studio Code workspace provides **Symbols in File** (`Ctrl/Cmd+Shift+O`) and
**Symbols in Project** (`Ctrl/Cmd+T`). File symbols show declarations and their
containing types; project search uses the current project's declarations,
including named editor buffers with unsaved changes. Select a result to navigate
and use Back/Forward to return. Results from changed editor revisions are refused;
reopen the picker to refresh them.

F12 navigates to declarations. SDK/core sources open as read-only consultations,
with hover, continued definition navigation, highlighting and file symbols.
SDK/core stay bundled; no editorial copies are created. Project symbol search
does not search installed SDK/core sources or external package roots. After a
source revision changes or a session ends, navigate again instead of reusing old
positions.

For MCP, use `studio_language_query` with `operation: "definition"`, then pass a
returned `prometeu-source:` URI to `operation: "readExternalSource"`. The response
contains `descriptor` and `text`; hover and definition accept the same URI within
the owning task. Another task cannot reuse it. MCP uses Studio's internal language
workspace independently of the editor's open buffers.
External or mixed edit proposals are refused in full. Library installation/cache
management is outside this feature. The former VS Code extension and its separate
TCP language server have been retired; Studio retains its embedded LSP services
and MCP integration.

The production tools cover context, references, task control, LSP,
build/pack, operation lookup/cancellation and headless execution.
Headless requires a runtime installation configured for the project; missing or
incompatible installations fail explicitly. Human Play and Debug remain subject
to the same project authority that protects admitted agent work. Edits are preserved on cancellation; Git/review/recovery
remain the developer's responsibility.

See the [MCP contract](../specs/studio/11.%20MCP%20Tools%20and%20Project%20Knowledge%20Contract.md)
for schemas, authorization, limits and delivery boundaries.

### Troubleshooting automation

| Symptom | Action |
| --- | --- |
| Waiting for access / desktop restarted | Open the project and obtain authority for a new admitted activity; the current UI has no manual external grant button. |
| Stale connection / incompatible catalog | Grant fresh access, or update the installed Studio when versions differ. Do not edit transient credentials. |
| Preparation conflict | Preserve the existing client settings; resolve a tracked/user-owned/edited Studio table explicitly, then prepare again. |
| Acquisition rejected or project busy | Resolve the active operation or manual Play/Debug first. Query an existing operation instead of starting another; serialize headless calls. |
| `RUNTIME_UNAVAILABLE` or handshake incompatibility | Check the project's configured runtime installation and its packaged headless command. Studio does not download a substitute. |
| `NO_FRAME_AVAILABLE` | Advance at least one frame before requesting a capture. |
| Advance/page limit rejected | Respect advertised limits and use reference pagination. Runtime's default maximum is 600 frames per advance; requests are not silently clamped. |
| Unknown language or missing reference | Inspect project context and the declared manifest language; use only advertised capabilities/reference IDs. PBS is a creation default, not an unknown-language fallback. |
| Returning control reports cleanup failure | Stop the external client's direct editing separately and use the available recovery action after owned-process cleanup. Do not bypass the lock or restore stale editor buffers. |

Language and SDK references are bundled locally; reading them does not require a
compiler checkout or network download. SDK/external-library changes remain outside
the game-authoring task, even when a reference exposes a limitation.

## Integration Checks

Unit tests run through `./gradlew test`. Process, network, desktop and actual
application/provider composition checks use separate integration tasks, including
fixture subprocesses. These suites remain in Studio; `../tooling` prepares their
environment and orchestrates selected commands.
Integration checks are excluded from the runtime and Studio pipelines.

### Installed Studio Connector

```bash
./gradlew :prometeu-app:installedConnectorTest
```

Checks bundled Java, upgrade/rollback, project paths with spaces, minimal
environment, scaffolding/preparation and JavaFX startup.

### Integrated Play

The product starts with a separate project launcher. Add selects a `prometeu.json`
and remembers the project without opening it; Forget removes only the reference.
New Project opens a five-step wizard using the language catalogue. Successful
creation opens the project through the same shield as an existing project. The
shield follows actual opening steps and remains visible for at least one second,
counted in parallel with preparation. Opening a project does not compile or start
the game. Closing its window stops execution and returns to the launcher.

The launcher inherits presentation preferences and offers **Prometeu Studio > Preferences**
instead of permanent appearance selectors. This dialog also sets the machine-local
runtime default; **Project > Settings** configures an optional override and save
media. Interactive Play freezes the effective runtime for both asset capacity
qualification and launch, leaving inherited project configuration null. Headless
and MCP configuration remains project-specific.

The global Play/Stop button and Pause/Resume toggle stay on the right above the
Gameplay tab, moving together onto a second right-aligned row when navigation
needs the space. State text
lives in the project header. The equal-height footer follows the selected tab and
shows Gameplay's effective scale. Native tabs use stepped upper corners and a flat,
open base joining the content, without a button's lower bevel. Studio identity
appears once in the launcher's menu. Gameplay automatically fits the native frame
to its surface; the optional manual slider
uses 25–400% scale, with scrolling for oversized images. Window geometry is stored
in `~/.prometeu-studio/window-state.json`; the runtime default is stored separately
in `~/.prometeu-studio/runtime-settings.json`. Neither is portable game metadata.
Closing the launcher exits Studio. `./gradlew run` at the root
launches only the product; the independent shell/gallery require their explicit
module commands and do not run after the product closes.

The active tab's gold outline encloses its content with an opening below the tab
header. The product workspace uses a plain surface and equal top/bottom margins;
there is no additional decorative frame around the tabs. The standalone foundation
shell retains its panel. Gameplay contains a vertical SplitPane: game/local scale controls above,
logs below, initially around 80/20. Drag its horizontal divider to prioritize logs
or game. Automatic fitting follows the resulting render area, including while
paused; manual mode preserves the chosen scale and uses scrolling. The split stays
with the open view and is not stored as a project preference. Header/footer stay
outside the split. The outline decoration does not participate in layout or hit testing.

Qualify these windows without a native runtime using disposable projects and
isolated presentation storage:

```bash
./gradlew :prometeu-app:prepareDevClasspath
./gradlew -p ../integration-tests test -Pprometeu.desktop=true --tests 'p.studio.app.Studio*DesktopTest'
```

Scene captures and environment metadata are written to
`../integration-tests/build/projects-desktop-captures`. These checks cover the catalogue,
wizard, appearance, geometry, failure feedback and late-session cleanup; the
separate Play gates below exercise the native process and game lifecycle.

Measure the large Assets and Banks desktop fixture with Python 3 and a display:

```bash
./gradlew :prometeu-app:prepareDevClasspath
./gradlew -p ../integration-tests test -Pprometeu.desktop=true --tests p.studio.app.assets.GlyphScaleDesktopTest
```

Check command position and painting with real Robot mouse events, screen captures
and a repaint reference across themes, locales and text scales:

```bash
./gradlew :prometeu-studio-ui-javafx:studioControlsDesktopTest
```

Captures and pixel comparisons are written to
`prometeu-studio-ui-javafx/build/controls-desktop-captures`. The diagnostic fixture retains the
old wrapping layout to measure displacement; the stable-layout gate exercises the
current execution bar. These checks do not replace human confirmation of a reported
artifact that cannot be reproduced on the qualification machine.

Requires a desktop environment and an installed native runtime:

```bash
../integration-tests/run.sh -PruntimeInstall=/absolute/runtime-install --tests p.studio.app.runtime.studio.PlayProcessSpec
./gradlew :prometeu-studio-ui-javafx:playComponentsDesktopTest
../integration-tests/run.sh -PruntimeInstall=/absolute/runtime-install -Pprometeu.desktop=true --tests p.studio.app.DesktopPlaySpec
```

Add `-PstudioPlayStress=true` for the 30-second presentation/FX-delay/20-cycle
check. Fixtures use a disposable copy of `test-projects/pong`. No external port
checkout is required. Changed native executables require renewed qualification
as described above.

### Code workspace and component gallery

Open a project window and select **Code**. The editor stays in the center while
the outside rails open and close independent panels. On the left, **Files** and
**Solution** use the upper slot, and **Dependencies** uses the lower slot. The
right rail opens two reserved panels. Below the editor, **Analysis** opens
Stack and Memory side by side. **Logs** opens a separate console alongside
Analysis, with the same project execution events as Gameplay and independent
filters, selection and scroll position. Drag the dividers to resize adjacent
panels. Each side defaults to 15% of the column area inside the rails. Studio
remembers the seven Code workspace divider ratios in the project's local
`.studio/state.json` and restores them on reopen.

The **Files** slot shows the project's basic folder and file hierarchy. Filter
by name or path and select an entry to see its relative path, type and status.
The root `assets`, `arenas` and `prefabs` folders and their contents, plus
`prometeu.json` at the project root, are Studio-managed and marked read-only in
Files. Studio workspaces author the managed project data. Use
**Refresh files** or press **F5** within Code while Files is active to rescan
after a filesystem change. Technical directories, build outputs, temporary
files and symbolic links are omitted.

The toolbar shows disabled command icons with explanatory tooltips. The project
window displays unavailable notices for Solution, document opening and dependency
operations. Stack and Memory are reserved views.

Launch the independent component gallery from the Studio repository root.

```bash
./gradlew :prometeu-studio-ui-javafx:gallery
```

Scroll to **Code preview** and select **Open documents** to exercise multi-tab
editing, source filtering and reveal, and the dependency inspector with
in-memory fixtures. **F6** moves focus between the left dock and document area.
**Ctrl+Tab** and **Ctrl+Shift+Tab** cycle open documents from the document area.
The preview selector also exposes empty, loading, error and unavailable states.
The gallery runs independently of a project, and its actions operate on local
presentation state. Its Logs panel is a placeholder.

### Headless Runtime and Application Composition

Use an extracted runtime distribution:

```bash
./gradlew :prometeu-app:headlessProcessTest -PstudioRuntimeInstall=/absolute/path/to/runtime
```

Exercises the real runtime, installed PBS examples, canonical PNGs, reset/reboot,
cancellation and process cleanup, plus saved-file LSP/build corrective loops.
The task requires the supplied runtime installation.

### MCP and DEV Desktop Integration

The current `headlessMcpDesktopTest` exercises authenticated MCP, project
sessions, the configured runtime and manual Play/Debug on a POSIX desktop:

```bash
./gradlew :prometeu-app:headlessMcpDesktopTest -PstudioRuntimeInstall=/absolute/path/to/runtime --max-workers=2
```

The former DEV presentation and its pixel-comparison tests are not part of the
current frontend. The integration test uses test-owned processes; it does not
establish an external client's behavior or human QA.
