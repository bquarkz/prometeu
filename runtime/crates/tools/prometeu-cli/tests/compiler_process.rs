use std::{fs, process::Command};

#[test]
fn failures_are_structured_and_leave_existing_output_untouched() {
    let dir = std::env::temp_dir().join(format!("prometeu-cli-test-{}", std::process::id()));
    fs::create_dir_all(&dir).unwrap();
    let input = dir.join("input");
    let output = dir.join("output");
    fs::write(&input, b"invalid").unwrap();
    fs::write(&output, b"previous").unwrap();
    let result = Command::new(env!("CARGO_BIN_EXE_prometeu"))
        .args([
            "compile",
            "--input",
            input.to_str().unwrap(),
            "--output",
            output.to_str().unwrap(),
            "--profile",
            "core-v1",
        ])
        .output()
        .unwrap();
    assert_eq!(result.status.code(), Some(4));
    assert!(result.stdout.is_empty());
    let error: serde_json::Value = serde_json::from_slice(&result.stderr).unwrap();
    assert_eq!(error["version"], 1);
    assert!(error["code"].is_string());
    assert_eq!(fs::read(&output).unwrap(), b"previous");
    let bad_args = Command::new(env!("CARGO_BIN_EXE_prometeu")).arg("compile").output().unwrap();
    assert_eq!(bad_args.status.code(), Some(2));
    assert_eq!(
        serde_json::from_slice::<serde_json::Value>(&bad_args.stderr).unwrap()["code"],
        "arguments"
    );
    fs::remove_dir_all(dir).unwrap();
}

#[test]
fn compile_help_is_available_and_bad_arguments_are_structured() {
    let binary = env!("CARGO_BIN_EXE_prometeu");
    let help = Command::new(binary).args(["compile", "--help"]).output().unwrap();
    assert!(help.status.success());
    assert!(String::from_utf8_lossy(&help.stdout).contains("--profile"));
    let bad = Command::new(binary)
        .args(["compile", "--input", "a", "--input", "b", "--output", "c", "--profile", "core-v1"])
        .output()
        .unwrap();
    assert_eq!(bad.status.code(), Some(2));
    assert_eq!(
        serde_json::from_slice::<serde_json::Value>(&bad.stderr).unwrap()["code"],
        "arguments"
    );
}
