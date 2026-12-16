//! Headless Prometeu host.
//!
//! This crate boots a directory cartridge and steps logical frames in process.
//! It does not open a window, a display surface, or an audio device.
//!
//! The desktop host's `stepFrame` command still advances on the 60 Hz winit loop.
//! That pacing stays in `prometeu-host-desktop-winit` until a later protocol agenda.

pub mod automation;
mod host;

pub use host::{
    AdvanceFrameOutcome, AdvanceFramesOutcome, AdvanceFramesStop, CapturedFrame, HeadlessHost,
    HostError, HostExecutionStatus, HostState, MediaAccess, MediaAction, MemcardChoice,
    MemcardFailure, MemcardMount, MemcardState, PendingWrites, TeardownPolicy,
};
