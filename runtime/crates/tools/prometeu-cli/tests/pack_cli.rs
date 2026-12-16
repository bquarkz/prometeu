use serde_json::{Value, json};
use std::{fs, path::PathBuf, process::Command};

struct Project(PathBuf);
impl Project {
    fn new() -> Self {
        let root = std::env::temp_dir().join(format!(
            "prometeu-pack-cli-{}-{}",
            std::process::id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir_all(root.join("assets/.prometeu")).unwrap();
        Self(root)
    }
    fn run(&self, extra: &[&str]) -> (i32, Value) {
        let output = Command::new(env!("CARGO_BIN_EXE_prometeu"))
            .args(["pack", "--project"])
            .arg(&self.0)
            .arg("--output")
            .arg(self.0.join("build"))
            .args(extra)
            .output()
            .unwrap();
        (output.status.code().unwrap(), serde_json::from_slice(&output.stdout).unwrap())
    }
}
impl Drop for Project {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
#[test]
fn cli_emits_an_empty_pack_and_reports_invalid_input() {
    let project = Project::new();
    fs::write(
        project.0.join("assets/.prometeu/index.json"),
        json!({"schema_version":1,"assets":[]}).to_string(),
    )
    .unwrap();
    let (exit, report) = project.run(&[]);
    assert_eq!(exit, 0);
    assert_eq!(report["status"], "SUCCESS");
    for name in ["assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json"] {
        assert!(project.0.join("build").join(name).is_file());
    }
    let previous = fs::read(project.0.join("build/assets.pa")).unwrap();
    fs::write(project.0.join("assets/.prometeu/index.json"), "not json").unwrap();
    let (exit, report) = project.run(&[]);
    assert_eq!(exit, 4);
    assert_eq!(report["diagnostics"][0]["code"], "PACK_INPUT");
    assert_eq!(fs::read(project.0.join("build/assets.pa")).unwrap(), previous);
}
#[test]
fn cli_rejects_unqualified_capacity_limits() {
    let project = Project::new();
    let output = Command::new(env!("CARGO_BIN_EXE_prometeu"))
        .args(["pack", "--project"])
        .arg(&project.0)
        .arg("--output")
        .arg(project.0.join("build"))
        .args(["--capacity-limit", "GLYPH=4"])
        .output()
        .unwrap();
    assert_eq!(output.status.code(), Some(2));
    assert!(String::from_utf8_lossy(&output.stderr).contains("--capacity-profile"));
}
