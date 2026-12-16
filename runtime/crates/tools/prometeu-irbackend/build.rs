fn main() {
    let root =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../../contracts/compiler");
    let schema = root.join("irbackend.proto");
    println!("cargo:rerun-if-changed={}", schema.display());
    protobuf_codegen::Codegen::new()
        .pure()
        .cargo_out_dir("wire")
        .include(&root)
        .input(&schema)
        .run_from_script();
}
