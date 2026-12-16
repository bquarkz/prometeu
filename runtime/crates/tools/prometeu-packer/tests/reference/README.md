# Historical Java Packer reference

The reference revision is `4160ae0b098b8b51fb0a172a3d20976dc4d60dee`.
The Java Packer at this revision predates native migration. Use a detached
worktree and a disposable project copy, because its workspace initialization can
write asset identities. From the repository root:

```sh
reference_dir="$(mktemp -d)/prometeu-java-packer-reference"
git worktree add --detach "$reference_dir" 4160ae0b098b8b51fb0a172a3d20976dc4d60dee
(cd "$reference_dir" && studio/gradlew -p studio :prometeu-app:installDist)
input_dir="$(mktemp -d)/beacon-workshop"
cp -R "$reference_dir/studio/test-projects/beacon-workshop" "$input_dir"
lib_dir="$reference_dir/studio/prometeu-app/build/install/prometeu-app/lib"
javac -cp "$lib_dir/*" -d "$input_dir" runtime/crates/tools/prometeu-packer/tests/reference/PackerOracle.java
java -cp "$input_dir:$lib_dir/*" PackerOracle "$input_dir"
shasum -a 256 "$input_dir/java-build/assets.pa"
```

On the documented input the SHA-256 is
`5879d4511e5280f0daf3d6442be260306b8cfd14b92d5a39a08edbfd3210a6ff`.
`tests/pack.rs` exercises that same input through the native packer. The audio
fixtures in `tests/fixtures/audio` are copies of the reference Java unit-test
inputs and expected bank bytes. They are qualification inputs, not a requirement
that all valid native output must forever match Java byte-for-byte. Generated
cartridges, logs and other execution evidence belong in ignored build
directories or CI artifacts, not in Git.
