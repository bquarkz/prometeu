use clap::Parser;
use prometeu_cli::{HeadlessArgs, run_headless};

#[derive(Parser)]
#[command(
    name = "prometeu-headless",
    version = prometeu_hal::PRODUCT_VERSION,
    about = "Deterministic headless JSONL automation host"
)]
struct Cli {
    #[command(flatten)]
    options: HeadlessArgs,
}

fn main() -> std::io::Result<()> {
    run_headless(Cli::parse().options)
}
