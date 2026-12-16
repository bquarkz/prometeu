fn main() {
    if std::env::args().nth(1).as_deref() == Some("constants") {
        print!("{}", prometeu_vm::builtin_constant_catalog_csv());
    } else {
        print!("{}", prometeu_vm::intrinsic_catalog_csv());
    }
}
