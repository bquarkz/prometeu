# Historical Java manifest reference

The Java manifest producer is preserved in repository revision
`2a7b950fc910764be279ee26780a00717fb61fa8`, also the checkpoint of the
native Packer migration. That revision delegates PGC publication to the existing
Rust CLI; its Studio `writeManifest` method remains the manifest oracle.

To reproduce, build the Studio distribution in a detached worktree at that
revision and run `ManifestOracle.java` against a disposable project directory.
The oracle invokes the original `writeManifest` method with title `Oracle Game`,
version `1.2.3`, mode `Game`, and capabilities `asset`, `scene`, `asset`. The
project must contain an existing version 2 `prometeu.json` and may have
`build/asset_table.json` and `build/preload.json`. For example:

```sh
reference_dir="$(mktemp -d)/prometeu-java-shipper-reference"
git worktree add --detach "$reference_dir" 2a7b950fc910764be279ee26780a00717fb61fa8
(cd "$reference_dir" && studio/gradlew -p studio :prometeu-app:installDist)
lib_dir="$reference_dir/studio/prometeu-app/build/install/prometeu-app/lib"
oracle_dir="$(mktemp -d)"
javac -cp "$lib_dir/*" -d "$oracle_dir" runtime/crates/tools/prometeu-cli/tests/reference/ManifestOracle.java
java -cp "$oracle_dir:$lib_dir/*" ManifestOracle /absolute/path/to/disposable/project
```

Compare the resulting `build/manifest.json` as JSON with the current native
`prepare-cartridge` output from the same project and arrays. PGC assembly was
already native at the reference revision; `prometeu-hal` contains independent
PGC reader/writer vectors. Generated manifests and cartridges are execution
evidence; retain them under ignored build directories or CI artifacts.
