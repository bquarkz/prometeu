# Prometeu documentation

Start with the [repository README](../README.md) for setup and validation.

## Guides

- [PBS quickstart](specs/compiler-languages/pbs/README.md#installed-quickstart-informative):
  installed references and a small Game project.
- [Reading typed ROM assets from PBS](guides/typed-rom-assets.md): authoring,
  registering and reading cartridge data.
- [Pong](../studio/test-projects/pong/README.md): a playable Studio example.

## Specifications

- [Cartridge](specs/cartridge/13-cartridge.md): manifest, package forms and boot.
  The minimal manifest example also requires a valid `program.pbx`; see the
  [Dummy Boy](../runtime/test-cartridges/dummy-boy/) runtime example.
- [Machine](specs/runtime/README.md), [asset management](specs/runtime/15-asset-management.md),
  and [packer](specs/packer/README.md).
- [Studio, compiler and PBS specifications](specs/README.md).

## Architecture

- [Platform architecture](architecture/platform.md): how authored scenes,
  PBS, the runtime, native scene state and rendering fit together.
- [VM architecture](architecture/ARCHITECTURE.md).

## Engineering

- [Codex agents](engineering/codex-agents.md): profiles, skills and validation.
- [Studio development](engineering/studio-development.md): installation,
  runtime qualification and integration checks.
- [Tooling](../tooling/README.md): workspace validation and reports.
- [Engineering instructions](../AGENTS.md): the delivery gate and work protocol.

The linked specifications own their respective contracts; this index is a guide.

## Check documentation links

From the workspace root, generate the installed PBS reference index and check
the current documentation collections:

```sh
(cd studio && ./gradlew :prometeu-compiler:frontends:prometeu-frontend-pbs:generatePbsKnowledge)
python3 tooling/scripts/documentation/verify.py --root . \
  --collection README.md --collection docs \
  --reference-index studio/prometeu-compiler/frontends/prometeu-frontend-pbs/build/generated/pbsKnowledge/pbs-knowledge/index.json
```

The explicit collections cover the canonical documentation. Check other Studio
Markdown separately with `python3 tooling/scripts/documentation/verify.py
--root studio --runtime runtime`. Without `--reference-index`,
installed page resource IDs and anchors are counted as unverified. The index
check does not verify browser page registration or navigation. External URLs
are not fetched.
