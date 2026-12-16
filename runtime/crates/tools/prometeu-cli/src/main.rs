use clap::{Parser, Subcommand};
use std::env;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitStatus};

mod prepare_cartridge;
mod verify;

/// PROMETEU Dispatcher (CLI).
///
/// The main entry point for the user. This binary does not implement
/// compilation or execution logic itself; instead, it acts as a smart
/// front-end that locates and dispatches commands to specialized
/// components like `prometeu-host-desktop-winit` or `prometeu-build-pipeline`.
#[derive(Parser)]
#[command(name = "prometeu", version = prometeu_hal::PRODUCT_VERSION)]
#[command(about = "Dispatcher for the Prometeu ecosystem", long_about = None)]
struct Cli {
    #[command(subcommand)]
    command: Option<Commands>,
}

#[derive(Subcommand)]
enum Commands {
    /// Pack the published assets of a project into a build directory.
    Pack {
        #[arg(long)]
        project: PathBuf,
        #[arg(long)]
        output: PathBuf,
        #[arg(long, requires = "capacity_executable_sha256")]
        capacity_profile: Option<String>,
        #[arg(long, requires = "capacity_profile")]
        capacity_executable_sha256: Option<String>,
        #[arg(long, requires = "capacity_profile")]
        capacity_limit: Vec<String>,
        #[arg(long)]
        sound_decoded_byte_limit: Option<u64>,
    },
    /// Prepare a directory cartridge manifest from existing project artifacts.
    PrepareCartridge {
        #[arg(long)]
        project: PathBuf,
        #[arg(long)]
        output: PathBuf,
        #[arg(long)]
        title: String,
        #[arg(long)]
        app_version: String,
        #[arg(long)]
        app_mode: String,
        #[arg(long)]
        capability: Vec<String>,
    },
    /// Audit a PBX without binding or executing its host imports.
    Verify {
        /// PBX artifact to inspect.
        input: PathBuf,
        /// Target ISA profile. PBX v0 does not record its producer's profile.
        #[arg(long, default_value = "core-v1", value_parser = ["core-v1", "experimental-v1"])]
        profile: String,
        /// Maximum verification work units, at most the runtime ceiling.
        #[arg(long)]
        work_limit: Option<u64>,
        /// Maximum temporary verification bytes, at most the runtime ceiling.
        #[arg(long)]
        memory_limit: Option<u64>,
    },
    /// Compile an IRBackend envelope to PBX.
    Compile {
        #[arg(long)]
        input: PathBuf,
        #[arg(long)]
        output: PathBuf,
        #[arg(long)]
        profile: String,
    },
    /// Publish a prepared build as a PGC cartridge.
    Ship {
        /// Directory containing manifest.json, program.pbx and optional assets.pa.
        build: PathBuf,
        /// Destination .pgc file.
        output: PathBuf,
        /// Minimum cumulative machine revision.
        #[arg(long)]
        machine_revision: u32,
        /// Developer name for a collection cartridge.
        #[arg(long, requires_all = ["description", "cover_rgb"])]
        developer: Option<String>,
        /// Description for a collection cartridge.
        #[arg(long, requires_all = ["developer", "cover_rgb"])]
        description: Option<String>,
        /// File containing opaque 192 × 256 RGB8 cover pixels.
        #[arg(long, requires_all = ["developer", "description"])]
        cover_rgb: Option<PathBuf>,
    },
    /// Starts the versioned headless automation process (no native window).
    Headless(prometeu_cli::HeadlessArgs),
    /// Executes a cartridge using the available runtime.
    Run {
        /// Path to a cartridge directory or .pgc file.
        cart: String,
        #[command(flatten)]
        media: prometeu_cli::DesktopMediaArgs,
    },
    /// Executes a cartridge in Assisted Mode (Debug).
    /// The runtime will wait for a DevTools connection before starting.
    Debug {
        /// Path to the cartridge.
        cart: String,
        /// TCP port for the DevTools server (default: 7777).
        #[arg(long, default_value_t = 7777)]
        port: u16,
        #[command(flatten)]
        media: prometeu_cli::DesktopMediaArgs,
    },
}

#[derive(Subcommand)]
enum VerifyCommands {
    /// Verifies a project
    C {
        /// Project directory
        project_dir: String,

        /// Whether to explain the dependency resolution process.
        #[arg(long)]
        explain_deps: bool,
    },
    /// Verifies a cartridge or PMC file
    P {
        /// Path to the cartridge or PMC
        cart_or_pmc: String,
    },
}

fn main() {
    let cli = match Cli::try_parse() {
        Ok(cli) => cli,
        Err(error) => {
            if std::env::args_os().nth(1).is_some_and(|arg| arg == "verify")
                && !matches!(
                    error.kind(),
                    clap::error::ErrorKind::DisplayHelp | clap::error::ErrorKind::DisplayVersion
                )
            {
                eprintln!(
                    "{{\"version\":1,\"code\":\"arguments\",\"message\":\"invalid verify arguments\"}}"
                );
                std::process::exit(2);
            }
            if std::env::args_os().nth(1).is_some_and(|arg| arg == "compile")
                && !matches!(
                    error.kind(),
                    clap::error::ErrorKind::DisplayHelp | clap::error::ErrorKind::DisplayVersion
                )
            {
                eprintln!(
                    "{{\"version\":1,\"code\":\"arguments\",\"message\":\"expected --input FILE --output FILE --profile PROFILE\",\"path\":\"\",\"diagnostic\":null}}"
                );
                std::process::exit(2);
            }
            error.exit();
        }
    };

    let exe_dir = match env::current_exe() {
        Ok(exe_path) => exe_path.parent().unwrap_or_else(|| Path::new("../../../..")).to_path_buf(),
        Err(e) => {
            eprintln!("Error obtaining executable path: {}", e);
            std::process::exit(1);
        }
    };

    match cli.command {
        Some(Commands::Pack {
            project,
            output,
            capacity_profile,
            capacity_executable_sha256,
            capacity_limit,
            sound_decoded_byte_limit,
        }) => {
            let result = (|| {
                let capacity = match (capacity_profile, capacity_executable_sha256) {
                    (Some(profile_id), Some(executable_sha256)) => {
                        if profile_id.is_empty()
                            || executable_sha256.len() != 64
                            || !executable_sha256
                                .bytes()
                                .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
                        {
                            return Err("invalid capacity identity".to_owned());
                        }
                        let mut limits = std::collections::BTreeMap::new();
                        for item in capacity_limit {
                            let (kind, raw) =
                                item.split_once('=').ok_or("invalid capacity limit")?;
                            let count = raw
                                .parse::<u32>()
                                .ok()
                                .filter(|n| *n > 0)
                                .ok_or("invalid capacity limit")?;
                            if kind.is_empty() || limits.insert(kind.to_owned(), count).is_some() {
                                return Err("duplicate or invalid capacity limit".to_owned());
                            }
                        }
                        if limits.is_empty() {
                            return Err("missing capacity limits".to_owned());
                        }
                        Some(prometeu_packer::Capacity { profile_id, executable_sha256, limits })
                    }
                    (None, None) if capacity_limit.is_empty() => None,
                    _ => return Err("invalid capacity identity".to_owned()),
                };
                Ok(prometeu_packer::PackOptions {
                    project,
                    output,
                    capacity,
                    sound_decoded_byte_limit,
                })
            })();
            let result = result
                .map_err(|message| prometeu_packer::PackFailure {
                    code: "PACK_ARGUMENTS",
                    category: "BUILD",
                    message,
                    context: serde_json::json!({}),
                    evidence_path: None,
                })
                .and_then(|options| prometeu_packer::pack(&options));
            match result {
                Ok(count) => println!(
                    "{}",
                    serde_json::json!({"status":"SUCCESS","summary":"Pack workspace completed successfully.","packedAssetCount":count,"diagnostics":[]})
                ),
                Err(error) => {
                    let status = if error.category == "STRUCTURAL" { "PARTIAL" } else { "FAILED" };
                    println!(
                        "{}",
                        serde_json::json!({"status":status,"summary":error.message,"packedAssetCount":0,"diagnostics":[{"severity":"ERROR","category":error.category,"code":error.code,"message":error.message,"evidencePath":error.evidence_path,"blocking":true,"context":error.context}]})
                    );
                    std::process::exit(4);
                }
            }
        }
        Some(Commands::PrepareCartridge {
            project,
            output,
            title,
            app_version,
            app_mode,
            capability,
        }) => {
            if let Err(error) = prepare_cartridge::prepare(
                &project,
                &output,
                &title,
                &app_version,
                &app_mode,
                &capability,
            ) {
                eprintln!("prometeu prepare-cartridge: {error}");
                std::process::exit(1);
            }
            println!("{}", output.join("manifest.json").display());
        }
        Some(Commands::Verify { input, profile, work_limit, memory_limit }) => {
            if let Err((status, diagnostic)) =
                verify::run(&input, &profile, work_limit, memory_limit)
            {
                eprintln!("{diagnostic}");
                std::process::exit(status);
            }
        }
        Some(Commands::Compile { input, output, profile }) => {
            if let Err(error) = prometeu_irbackend::cli::compile_file(&input, &output, &profile) {
                eprintln!("{}", error.body);
                std::process::exit(error.exit);
            }
        }
        Some(Commands::Ship {
            build,
            output,
            machine_revision,
            developer,
            description,
            cover_rgb,
        }) => {
            let result = (|| -> std::io::Result<()> {
                let cover = cover_rgb.map(std::fs::read).transpose()?;
                let collection = match (&developer, &description, &cover) {
                    (Some(developer), Some(description), Some(cover)) => {
                        Some(prometeu_hal::pgc_writer::Collection {
                            developer,
                            description,
                            cover_rgb: cover,
                        })
                    }
                    (None, None, None) => None,
                    _ => return Err(std::io::Error::other("incomplete collection metadata")),
                };
                prometeu_hal::pgc_writer::publish(&build, &output, machine_revision, collection)
            })();
            if let Err(error) = result {
                eprintln!("prometeu ship: {error}");
                std::process::exit(1);
            }
            println!("{}", output.display());
        }
        Some(Commands::Headless(options)) => {
            let args = options.forwarded_args();
            let borrowed: Vec<&str> = args.iter().map(String::as_str).collect();
            dispatch(&exe_dir, "prometeu-headless", &borrowed);
        }
        Some(Commands::Run { cart, media }) => {
            let mut args = vec!["--run".into(), cart];
            args.extend(media.forwarded_args());
            let borrowed: Vec<&str> = args.iter().map(String::as_str).collect();
            dispatch(&exe_dir, "prometeu-runtime", &borrowed);
        }
        Some(Commands::Debug { cart, port, media }) => {
            let mut args = vec!["--debug".into(), cart, "--port".into(), port.to_string()];
            args.extend(media.forwarded_args());
            let borrowed: Vec<&str> = args.iter().map(String::as_str).collect();
            dispatch(&exe_dir, "prometeu-runtime", &borrowed);
        }
        None => {
            use clap::CommandFactory;
            Cli::command().print_help().unwrap();
            println!();
        }
    }
}

fn get_binary_path(dir: &Path, name: &str) -> PathBuf {
    let mut path = dir.join(name);
    if cfg!(target_os = "windows") {
        path.set_extension("exe");
    }
    path
}

fn dispatch(exe_dir: &Path, bin_name: &str, args: &[&str]) {
    let bin_path = get_binary_path(exe_dir, bin_name);

    if !bin_path.exists() {
        eprintln!(
            "prometeu: command '{}' is not yet available in this distribution on {}",
            match bin_name {
                "prometeu-runtime" => "run/debug",
                "prometeu-headless" => "headless",
                "prometeuc" => "build/verify c",
                "prometeup" => "pack/verify p",
                _ => bin_name,
            },
            exe_dir.display()
        );
        std::process::exit(1);
    }
    execute_bin(&bin_path, args);
}

fn execute_bin(bin_path: &Path, args: &[&str]) {
    let status = Command::new(bin_path)
        .args(args)
        .stdin(std::process::Stdio::inherit())
        .stdout(std::process::Stdio::inherit())
        .stderr(std::process::Stdio::inherit())
        .status();

    match status {
        Ok(status) => match child_exit_code(status) {
            Ok(code) => std::process::exit(code),
            Err(message) => {
                eprintln!("Error: {} ({})", message, bin_path.display());
                std::process::exit(1);
            }
        },
        Err(e) => {
            eprintln!("Error executing {}: {}", bin_path.display(), e);
            std::process::exit(1);
        }
    }
}

fn child_exit_code(status: ExitStatus) -> Result<i32, &'static str> {
    status.code().ok_or("child process terminated without a numeric exit code")
}

#[cfg(test)]
mod tests {
    use super::child_exit_code;
    use std::process::ExitStatus;

    #[test]
    fn child_exit_code_preserves_zero() {
        let status = exit_status_with_code(0);
        assert_eq!(child_exit_code(status), Ok(0));
    }

    #[test]
    fn child_exit_code_preserves_non_zero_one() {
        let status = exit_status_with_code(1);
        assert_eq!(child_exit_code(status), Ok(1));
    }

    #[test]
    fn child_exit_code_preserves_non_zero_other() {
        let status = exit_status_with_code(42);
        assert_eq!(child_exit_code(status), Ok(42));
    }

    #[cfg(unix)]
    #[test]
    fn child_exit_code_rejects_status_without_numeric_code() {
        use std::os::unix::process::ExitStatusExt;

        let status = ExitStatus::from_raw(9);
        assert_eq!(
            child_exit_code(status),
            Err("child process terminated without a numeric exit code")
        );
    }

    #[cfg(unix)]
    fn exit_status_with_code(code: i32) -> ExitStatus {
        use std::os::unix::process::ExitStatusExt;

        ExitStatus::from_raw(code << 8)
    }

    #[cfg(windows)]
    fn exit_status_with_code(code: i32) -> ExitStatus {
        use std::os::windows::process::ExitStatusExt;

        ExitStatus::from_raw(code as u32)
    }
}
