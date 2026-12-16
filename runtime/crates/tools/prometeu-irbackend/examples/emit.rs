//! Compile an admitted IRBackend envelope into PBX.
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<_> = std::env::args_os().skip(1).collect();
    if args.len() != 2 {
        return Err("usage: emit <input.pb> <output.pbx>".into());
    }
    let bytes = std::fs::read(&args[0])?;
    let output = prometeu_irbackend::compile(&bytes, "core-v1")?;
    std::fs::write(&args[1], output)?;
    Ok(())
}
