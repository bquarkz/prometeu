# Shared contracts

`compiler/irbackend.proto` defines the experimental executable handoff. Its wire
format and API are not yet stable. The Java adapter and its tests live in
[`studio/prometeu-compiler/prometeu-irbackend-protobuf`](../studio/prometeu-compiler/prometeu-irbackend-protobuf/)
and are built through Studio Gradle using the task path
`:prometeu-compiler:prometeu-irbackend-protobuf`. See its
[dependency inventory](../studio/prometeu-compiler/prometeu-irbackend-protobuf/THIRD_PARTY.md)
for licenses.

The independent [Rust consumer](../runtime/crates/tools/prometeu-irbackend/README.md)
is a compiler tool in the runtime Cargo workspace. It does not participate in
the PVM execution path.
