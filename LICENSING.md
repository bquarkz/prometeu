# Licensing

The following grants apply only to original code controlled by the Prometeu
project owner. They do not grant rights in third-party material, including
third-party code, fonts, samples, music, images, or other assets.

| Component and source paths | License |
| --- | --- |
| Runtime, VM, firmware, OS, hosts, CLI and runtime development tools: `runtime/crates/` | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Studio application and editor: `studio/prometeu-app/`, `studio/prometeu-studio-api/`, `studio/prometeu-studio-core/`, `studio/prometeu-studio-ui-javafx/` and `studio/prometeu-architecture-tests/` | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Compiler and PBS frontend: `studio/prometeu-compiler/` | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| PBS SDK and game framework: `studio/prometeu-compiler/frontends/prometeu-frontend-pbs/src/main/resources/game/stdlib/` | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| Original runtime and Studio benchmark code: `tooling/benchmarks/runtime/`, `tooling/benchmarks/editor/` | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Compiler and asset toolchain: `studio/prometeu-packer/`, `studio/prometeu-lsp/`, `tooling/` | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| Shared authoring and compiler modules: `studio/prometeu-infra/`, `studio/prometeu-animation/`, `studio/prometeu-asset-contracts/`, `studio/prometeu-arena/`, `studio/prometeu-arena-contracts/` | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| Studio build and development scripts: `studio/buildSrc/`, `studio/scripts/`, `studio/tools/`, Studio root build files | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Runtime protocol definitions and tools: `runtime/devtools/` | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Original documentation for the compiler, PBS and packer: `docs/specs/compiler/`, `docs/specs/compiler-languages/`, `docs/specs/packer/` | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| Original machine and Studio specifications and architecture: `docs/specs/runtime/`, `docs/specs/cartridge/`, `docs/specs/studio/`, `docs/architecture/` | [MPL-2.0](LICENSE-MPL-2.0.txt) |
| Original remaining project documentation, including `docs/guides/`, `docs/engineering/`, and root Markdown | [Apache-2.0](LICENSE-Apache-2.0.txt) |
| Example and test games: `studio/test-projects/`, `runtime/test-cartridges/` and compiler examples | Defined by their authors; no blanket grant |
| Third-party fonts, icons, source code and other assets | Their existing licenses and notices |
| User games and cartridges | Defined by their authors |

These assignments cover original code controlled by the owner. Where paths
overlap, the more specific entry takes precedence. Existing third-party
licenses and notices apply to their own files, including the Gradle wrapper;
code generated from or embedding separately licensed inputs must be considered
with those inputs. No license for game code, game assets or other non-code assets
is inferred from the surrounding directory or from a game's use of Prometeu.
Third-party notices are maintained alongside the corresponding resources.

## Games and commercial use

Creators retain ownership of their original code, art, stories, music and
characters. Prometeu claims no ownership of user-created cartridges and charges
no royalties for games made with the platform. Creators may make free or paid,
open-source or proprietary games and distribute them independently, including
through Steam, itch.io or their own websites. Using Prometeu does not by itself
require disclosure of a game's source code.

Bundled runtime or framework components and third-party material remain subject
to their own licenses. For example, distribution of an MPL-covered runtime in
executable form carries obligations concerning the covered source files. A
game's own assets and code do not become MPL-covered solely because it runs on
Prometeu. Optional future services may have separate terms and fees.

## Name and visual identity

The software licenses do not grant rights to imply official endorsement or
affiliation. Accurate references such as “made with Prometeu” or “compatible
with Prometeu” are welcome. Community forks and distributions should identify
themselves clearly and avoid presenting themselves as official products.
Official names, logos and visual identity are separate from the software
licenses; this policy does not limit rights granted by those licenses. Trademark
registration and enforceable brand protection require separate review.

The runtime was previously distributed under the MIT license. The
[historical MIT license](runtime/LICENSE-MIT-HISTORICAL.txt) is retained, and earlier grants remain
in effect for material distributed under them.

