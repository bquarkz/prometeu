use anyhow::{bail, Context, Result};
use pbxgen_stress::{Preset, DEFAULT_PRESET, DEFAULT_SEED};
use std::path::PathBuf;

fn main() -> Result<()> {
    let mut preset = DEFAULT_PRESET;
    let mut seed = DEFAULT_SEED;
    let mut output = None;
    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        if arg == "--help" {
            println!("pbxgen-stress [--preset light|normal|heavy] [--seed INT64] [--output DIR] (default: {})", DEFAULT_PRESET.name());
            return Ok(());
        }
        let value = args.next().context("option requires a value")?;
        match arg.as_str() {
            "--preset" => preset = Preset::parse(&value).context("unknown preset")?,
            "--seed" => seed = value.parse().context("seed must be Int64")?,
            "--output" => output = Some(PathBuf::from(value)),
            _ => bail!("unknown option {arg}"),
        }
    }
    pbxgen_stress::generate_with(preset, seed, output)
}
