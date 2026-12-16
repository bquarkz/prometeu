use std::{env, fs, path::PathBuf};

fn main() {
    let version_file = PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").unwrap())
        .join("../../../../product-version.txt");
    println!("cargo:rerun-if-changed={}", version_file.display());
    let base = fs::read_to_string(&version_file).expect("read product-version.txt");
    let base = base.trim();
    assert!(!base.is_empty() && !base.chars().any(char::is_whitespace), "invalid product version");
    let suffix = if env::var_os("CARGO_FEATURE_DEV_VERSION").is_some() { "-dev" } else { "" };
    println!("cargo:rustc-env=PROMETEU_PRODUCT_VERSION={base}{suffix}");
}
