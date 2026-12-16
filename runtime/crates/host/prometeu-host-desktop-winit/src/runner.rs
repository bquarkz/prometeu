use crate::audio::HostAudio;
use crate::debugger::HostDebugger;
use crate::fs_backend::HostDirBackend;
use crate::input::HostInputHandler;
use crate::log_sink::HostConsoleSink;
use crate::stats::HostStats;
use crate::utilities::{draw_owned_rgba8888_frame_to_rgba8, draw_rgba8888_to_rgba8};
use pixels::wgpu::PresentMode;
use pixels::{Pixels, PixelsBuilder, SurfaceTexture};
use prometeu_drivers::hardware::Hardware;
use prometeu_drivers::{LocalFramebufferRenderBackend, MemoryBanks};
use prometeu_firmware::{BootTarget, Firmware, FirmwareState};
use prometeu_hal::telemetry::CertificationConfig;
use prometeu_hal::{AudioBridge, OwnedRgba8888Frame, RenderOwnership, RuntimePlatform};
use prometeu_system::{
    LatestRenderFrameStore, PlayStopState, RenderWorkerConfig, discover_distribution_root,
};
use std::sync::Arc;
use std::time::{Duration, Instant};
use winit::application::ApplicationHandler;
use winit::dpi::LogicalSize;
use winit::event::{ElementState, WindowEvent};
use winit::event_loop::{ActiveEventLoop, ControlFlow};
use winit::keyboard::{KeyCode, PhysicalKey};
use winit::window::{Window, WindowAttributes, WindowId};

const IDLE_HOST_POLL_DT: Duration = Duration::from_millis(100);
type StudioDebugPosition = (usize, usize, Option<(u32, u32, u32)>, bool);

struct DiscoveryClock(u64);
impl prometeu_hal::WallClock for DiscoveryClock {
    fn utc_unix_seconds(&self) -> u64 {
        self.0
    }
}

#[derive(Debug)]
pub(crate) enum StudioStopError {
    Refused(String),
    Failed(String),
}

#[derive(Debug, Clone)]
struct PresentationState {
    latest_published_frame: Option<PresentationFrameMarker>,
    last_presented_frame: Option<PresentationFrameMarker>,
    host_invalidated: bool,
    redraw_requested: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct PresentationFrameMarker {
    ownership: RenderOwnership,
    frame_id: u64,
}

impl Default for PresentationState {
    fn default() -> Self {
        Self {
            latest_published_frame: None,
            last_presented_frame: None,
            host_invalidated: true,
            redraw_requested: false,
        }
    }
}

impl PresentationState {
    fn note_published_frame(&mut self, ownership: RenderOwnership, frame_id: u64) {
        let marker = PresentationFrameMarker { ownership, frame_id };
        if self.latest_published_frame != Some(marker) {
            self.latest_published_frame = Some(marker);
        }
    }

    fn invalidate_host_surface(&mut self) {
        self.host_invalidated = true;
    }

    fn needs_redraw(&self) -> bool {
        self.host_invalidated || self.last_presented_frame != self.latest_published_frame
    }

    fn should_request_redraw(&mut self) -> bool {
        if self.needs_redraw() && !self.redraw_requested {
            self.redraw_requested = true;
            return true;
        }

        false
    }

    fn mark_presented(&mut self) {
        self.redraw_requested = false;
        self.host_invalidated = false;
        self.last_presented_frame = self.latest_published_frame;
    }
}

fn desired_control_flow(
    now: Instant,
    machine_running: bool,
    accumulator: Duration,
    frame_target_dt: Duration,
) -> ControlFlow {
    if machine_running {
        let remaining = frame_target_dt.saturating_sub(accumulator);
        ControlFlow::WaitUntil(now + remaining)
    } else {
        ControlFlow::WaitUntil(now + IDLE_HOST_POLL_DT)
    }
}

fn should_present_worker_frame(
    state: &FirmwareState,
    frame: &OwnedRgba8888Frame,
    active_ownership: RenderOwnership,
) -> bool {
    matches!(state, FirmwareState::GameRunning(_)) && frame.ownership == active_ownership
}

fn verified_sync_identity(
    published: Option<(RenderOwnership, prometeu_hal::FrameId)>,
    active: RenderOwnership,
) -> Option<(RenderOwnership, u64)> {
    published.filter(|(owner, _)| *owner == active).map(|(owner, id)| (owner, id.get()))
}

/// The Desktop implementation of the PROMETEU Runtime.
///
/// This struct acts as the physical "chassis" of the virtual console. It is
/// responsible for:
/// - Creating and managing the OS window (via `winit`).
/// - Initializing the GPU-accelerated framebuffer (via `pixels`).
/// - Handling real keyboard/gamepad events and converting them to virtual signals.
/// - Providing a high-fidelity audio backend (via `cpal`).
/// - Implementing the DevTools Protocol for remote debugging.
/// - Maintaining a deterministic 60Hz timing loop.
pub struct HostRunner {
    /// The OS window handle.
    window: Option<&'static Window>,
    /// The pixel buffer interface for rendering to the GPU.
    pixels: Option<Pixels<'static>>,
    blit: Option<crate::presentation_blit::PresentationBlit>,

    /// The instance of the virtual hardware peripherals.
    hardware: Hardware,
    /// The instance of the system firmware and OS logic.
    firmware: Firmware,

    /// Helper to collect and normalize input signals.
    input: HostInputHandler,
    /// Root path for the virtual sandbox filesystem.
    fs_root: Option<String>,

    /// Sink for system and application logs (prints to console).
    log_sink: HostConsoleSink,

    /// Target duration for a single frame (nominally 16.66ms for 60Hz).
    frame_target_dt: Duration,
    /// Last recorded wall-clock time to calculate deltas.
    last_frame_time: Instant,
    /// Time accumulator used to guarantee exact 60Hz logic updates.
    accumulator: Duration,

    /// Performance metrics collector.
    stats: HostStats,
    /// Remote debugger interface. It consumes host-owned telemetry and runtime state
    /// directly instead of depending on guest-visible inspection syscalls.
    debugger: HostDebugger,

    /// The physical audio driver.
    audio: HostAudio,
    /// Worker-published frame store used as the single observable publication source.
    render_frame_store: LatestRenderFrameStore,
    /// Tracks whether a new logical frame or host-only surface invalidation requires presentation.
    presentation: PresentationState,
    studio_capture: bool,
    #[cfg(feature = "studio-frame-profile")]
    pub(crate) studio_profile: Option<crate::studio::profile::Profile>,
    studio_loaded_program_sha256: Option<[u8; 32]>,
    library_scan: Option<std::sync::mpsc::Receiver<prometeu_system::GameLibrary>>,
}

impl HostRunner {
    pub fn install_memcard(
        &mut self,
        path: std::path::PathBuf,
        create: bool,
    ) -> prometeu_system::memcard::image::Result<()> {
        self.firmware.os.memcard().mount_card_with(move || {
            use prometeu_drivers::memcard::FileMemcard;
            use prometeu_system::memcard::{image::IMAGE_BYTES, transaction::Card};
            let storage = if create {
                FileMemcard::create(&path, IMAGE_BYTES, |storage, id| {
                    Card::format(storage, id)
                        .map_err(|_| prometeu_hal::memcard::MemcardIoError::IoError)
                })?
            } else {
                FileMemcard::open(&path, false)?
            };
            Ok(Box::new(storage))
        })
    }

    /// Configures the boot target (Hub or specific Cartridge).
    pub(crate) fn set_boot_target(&mut self, boot_target: BootTarget) {
        self.firmware.boot_target = boot_target.clone();
        self.debugger.setup_boot_target(&boot_target, &mut self.firmware);
    }

    pub(crate) fn set_games_root(&mut self, games_root: String) {
        let sampled = self.hardware.wall_clock().utc_unix_seconds();
        let (sender, receiver) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            let library = discover_distribution_root(&games_root, &DiscoveryClock(sampled));
            let _ = sender.send(library);
        });
        self.library_scan = Some(receiver);
    }

    /// Creates a new desktop runner instance.
    pub(crate) fn new(fs_root: Option<String>, cap_config: Option<CertificationConfig>) -> Self {
        Self::with_studio_profile(fs_root, cap_config, false)
    }

    pub(crate) fn with_studio_profile(
        fs_root: Option<String>,
        cap_config: Option<CertificationConfig>,
        _profile_requested: bool,
    ) -> Self {
        let target_fps = prometeu_hal::graphics_contract::REFRESH_HZ;

        let mut firmware = Firmware::new(cap_config);
        if let Some(root) = &fs_root {
            let backend = HostDirBackend::new(root);
            firmware.os.fs().mount(Box::new(backend));
        }

        let memory_banks = Arc::new(MemoryBanks::new());
        let mut hardware = Hardware::new_with_memory_banks(
            Arc::clone(&memory_banks),
            Arc::new(crate::wall_clock::SystemWallClock),
        );
        hardware.gfx.set_blend_row(prometeu_host_raster::blend_row);
        let display_size = hardware.display_size();
        let worker_backend = LocalFramebufferRenderBackend::new_with_memory_banks(
            display_size.0,
            display_size.1,
            memory_banks,
            hardware.assets.glyph_asset_slot_index(),
        );
        worker_backend.set_blend_row(prometeu_host_raster::blend_row);
        let render_frame_store = LatestRenderFrameStore::default();
        let mut vm = firmware.os.vm();
        #[cfg(feature = "studio-frame-profile")]
        let studio_profile = _profile_requested.then(|| {
            let mut profile = crate::studio::profile::Profile::default();
            if std::env::var_os("PROMETEU_STUDIO_AUDIO_PROFILE").as_deref()
                == Some(std::ffi::OsStr::new("1"))
            {
                profile.enable_audio();
            }
            profile
        });
        #[cfg(feature = "studio-frame-profile")]
        if let Some(profile) = &studio_profile {
            vm.start_render_worker(
                RenderWorkerConfig::default(),
                profile.worker(worker_backend),
                render_frame_store.clone(),
            );
        } else {
            vm.start_render_worker(
                RenderWorkerConfig::default(),
                worker_backend,
                render_frame_store.clone(),
            );
        }
        #[cfg(not(feature = "studio-frame-profile"))]
        vm.start_render_worker(
            RenderWorkerConfig::default(),
            worker_backend,
            render_frame_store.clone(),
        );

        Self {
            window: None,
            pixels: None,
            blit: None,
            hardware,
            firmware,
            input: HostInputHandler::new(display_size),
            fs_root,
            log_sink: HostConsoleSink::new(),
            frame_target_dt: Duration::from_nanos(1_000_000_000 / u64::from(target_fps)),
            last_frame_time: Instant::now(),
            accumulator: Duration::ZERO,

            stats: HostStats::new(),
            debugger: HostDebugger::new(),
            audio: HostAudio::new(),
            render_frame_store,
            presentation: PresentationState::default(),
            studio_capture: false,
            #[cfg(feature = "studio-frame-profile")]
            studio_profile,
            studio_loaded_program_sha256: None,
            library_scan: None,
        }
    }

    /// One canonical interactive slice, shared by desktop and Studio pacing.
    fn tick_machine(&mut self) {
        self.audio.service();
        if !self.debugger.waiting_for_start {
            if self.stats.presentation_sampling_enabled() {
                let owner = if !self.studio_capture
                    && matches!(self.firmware.state, FirmwareState::GameRunning(_))
                {
                    Some(self.firmware.os.vm().active_render_ownership())
                } else {
                    None
                };
                self.hardware.arm_sync_timeline(owner, self.firmware.os.vm().logical_frame_index());
            }
            if self.studio_capture {
                let mut platform = crate::studio::platform::StudioPlatform {
                    hardware: &mut self.hardware,
                    store: &self.render_frame_store,
                    #[cfg(feature = "studio-frame-profile")]
                    profile: self.studio_profile.as_mut(),
                };
                self.firmware.tick(&self.input.signals, &mut platform);
            } else {
                self.firmware.tick(&self.input.signals, &mut self.hardware);
            }
            self.stats.record_host_cpu_time(self.firmware.os.vm().last_frame_cpu_time_us());
        }
        self.hardware.audio.set_paused(
            self.firmware.game_lifecycle_audio_paused()
                || self.firmware.os.vm().paused()
                || self.debugger.waiting_for_start,
        );
        self.audio.service();
    }

    pub(crate) fn studio_audio_init(&mut self) {
        #[cfg(feature = "studio-frame-profile")]
        if let Some(probe) = self.studio_profile.as_mut().and_then(|profile| profile.audio.as_ref())
        {
            let meter = crate::studio::audio_profile::CallbackMeter(probe.clone());
            if let Err(error) = self.audio.init_profiled(self.hardware.audio.transport(), meter) {
                eprintln!("[HostAudio] Disabled: {error}");
            }
            return;
        }
        if let Err(error) = self.audio.init(self.hardware.audio.transport()) {
            eprintln!("[HostAudio] Disabled: {error}");
        }
    }

    pub(crate) fn studio_start_background_io(&mut self) {
        // Mount admission may precede audio setup. Its worker must already run
        // while a platform audio driver initializes, without advancing the VM.
        self.firmware.os.poll_background_io(&mut self.hardware);
    }

    pub(crate) fn studio_boot_step(&mut self, disposable: bool) -> Result<bool, String> {
        self.studio_capture = true;
        if matches!(self.firmware.state, FirmwareState::GameRunning(_)) {
            return Ok(true);
        }
        if matches!(self.firmware.state, FirmwareState::AppCrashes(_)) {
            return Err("Cartridge failed during Studio boot".into());
        }
        self.firmware.os.memcard().poll(Instant::now());
        if let FirmwareState::LoadCartridge(step) = &mut self.firmware.state
            && step.needs_memcard_choice()
            && !self.firmware.os.memcard().preparation_active()
        {
            let choice = if disposable {
                prometeu_system::memcard::admission::Choice::MemoryFresh
            } else {
                prometeu_system::memcard::admission::Choice::Persistent
            };
            step.choose_memcard(
                &mut self.firmware.os,
                choice,
                self.hardware.wall_clock().utc_unix_seconds(),
            )
            .map_err(|e| format!("Studio save selection failed: {e:?}"))?;
        }
        self.tick_machine();
        Ok(matches!(self.firmware.state, FirmwareState::GameRunning(_)))
    }

    pub(crate) fn studio_step(
        &mut self,
        signals: prometeu_hal::InputSignals,
    ) -> Result<(), String> {
        self.input.signals = signals;
        self.tick_machine();
        if matches!(self.firmware.state, FirmwareState::AppCrashes(_)) {
            return Err("Cartridge faulted during Studio Play".into());
        }
        Ok(())
    }

    pub(crate) fn studio_crash_report(&self) -> Option<prometeu_system::CrashReport> {
        match &self.firmware.state {
            FirmwareState::AppCrashes(step) => Some(step.report.clone()),
            _ => None,
        }
    }

    pub(crate) fn studio_program_sha256(&mut self) -> Option<[u8; 32]> {
        // Firmware may remove the failed VM session when entering AppCrashes.
        // Keep the identity observed before READY for the final diagnostic.
        if let Some(digest) = self.firmware.os.vm().loaded_program_sha256() {
            self.studio_loaded_program_sha256 = Some(digest);
        }
        self.studio_loaded_program_sha256
    }

    pub(crate) fn studio_pause(&mut self, paused: bool) {
        self.input.clear_guest_signals();
        let mut vm = self.firmware.os.vm();
        vm.set_paused(paused);
        if paused {
            vm.clear_debug_step_request();
            vm.clear_debug_instruction();
        }
        self.hardware.audio.set_paused(paused);
        self.audio.service();
    }

    pub(crate) fn studio_debug_stop(
        &mut self,
    ) -> Option<(usize, prometeu_system::DebugPauseReason)> {
        let vm = self.firmware.os.vm();
        if vm.paused() { Some((vm.active_pc()?, vm.debug_pause_reason()?)) } else { None }
    }

    pub(crate) fn studio_step_frame(&mut self) {
        self.studio_pause(false);
        self.firmware.os.vm().request_debug_step();
    }

    pub(crate) fn studio_step_instruction(&mut self) {
        self.studio_pause(false);
        self.firmware.os.vm().request_debug_instruction();
    }

    pub(crate) fn studio_debug_position(&mut self) -> Option<StudioDebugPosition> {
        let vm = self.firmware.os.vm();
        let (depth, frames) = vm.active_inspection_frames(0, 1)?;
        let frame = frames.first()?;
        let span = frame.source.as_ref().map(|s| (s.file_id, s.start, s.end));
        let breakpoint = vm.active_breakpoints_list().contains(&frame.pc);
        Some((frame.pc, depth, span, breakpoint))
    }

    /// Execute a bounded read or breakpoint update on the VM owned by this Play session.
    pub(crate) fn studio_debug_request(
        &mut self,
        request: crate::studio::wire::DebugRequest,
        epoch: u64,
        state: u32,
    ) -> serde_json::Value {
        use crate::studio::wire::DebugRequest;
        use serde_json::json;
        let request_epoch = match &request {
            DebugRequest::Mappings { epoch, .. }
            | DebugRequest::Breakpoint { epoch, .. }
            | DebugRequest::Frames { epoch, .. }
            | DebugRequest::Globals { epoch, .. }
            | DebugRequest::Locals { epoch, .. }
            | DebugRequest::StepFrame { epoch }
            | DebugRequest::StepSource { epoch, .. }
            | DebugRequest::Breakpoints { epoch, .. }
            | DebugRequest::Write { epoch, .. } => *epoch,
        };
        if epoch != request_epoch {
            return json!({"epoch": epoch, "error": "stale_epoch"});
        }
        if state != 0
            && state != 2
            && !matches!(
                request,
                DebugRequest::Mappings { .. }
                    | DebugRequest::Breakpoint { .. }
                    | DebugRequest::Breakpoints { .. }
            )
        {
            return json!({"epoch": epoch, "error": "not_paused"});
        }
        let mut vm = self.firmware.os.vm();
        let page_json = |page: Option<prometeu_system::InspectionPage>,
                         start: u32,
                         requested: u16,
                         domain_available: bool| {
            match page {
                Some(page) => json!({"start":start,"requested":requested,"limit":16,
                    "values":page.values.into_iter().map(|v| json!({"type":v.kind,"value":v.value,"truncated":v.truncated})).collect::<Vec<_>>()}),
                None if domain_available => json!({"error":"invalid_range"}),
                None => json!({"error":"domain_unavailable"}),
            }
        };
        let mut value = match request {
            DebugRequest::Breakpoints { start, count, .. } => {
                let mut points = vm.active_breakpoints_list();
                points.sort_unstable();
                if vm.active_pc().is_none() {
                    json!({"error":"no_active_session"})
                } else if start as usize > points.len() {
                    json!({"error":"invalid_range"})
                } else {
                    let total = points.len();
                    let values = points
                        .into_iter()
                        .skip(start as usize)
                        .take(count.min(16) as usize)
                        .collect::<Vec<_>>();
                    json!({"start":start,"limit":16,"total":total,"breakpoints":values})
                }
            }
            DebugRequest::Breakpoint { pc, enabled, .. } => {
                if !vm.active_inspection_has_mapped_pc(pc as usize) {
                    json!({"error": "unmapped_or_ambiguous_pc"})
                } else if if enabled {
                    vm.insert_active_breakpoint(pc as usize)
                } else {
                    vm.remove_active_breakpoint(pc as usize)
                } {
                    json!({"pc": pc, "enabled": enabled})
                } else {
                    json!({"error": "no_active_session"})
                }
            }
            DebugRequest::Mappings { start, count, .. } => {
                let count = count.min(16);
                match vm.active_inspection_mappings(start as usize, count as usize) {
                    Some(items) => {
                        json!({"start":start,"limit":16,"mappings":items.into_iter().map(|m|
                        json!({"pc":m.pc,"file":m.span.file_id,"start":m.span.start,"end":m.span.end})).collect::<Vec<_>>()})
                    }
                    None if vm.active_inspection_mappings(0, 0).is_some() => {
                        json!({"error":"invalid_range"})
                    }
                    None => json!({"error":"symbols_unavailable"}),
                }
            }
            DebugRequest::Frames { start, count, .. } if state == 2 => {
                match vm.active_inspection_frames(start as usize, count.min(16) as usize) {
                    Some((total, frames)) => {
                        let items = frames.into_iter().map(|f| {
                            let span = f.source.map(|s| json!({"file":s.file_id,"start":s.start,"end":s.end}));
                            json!({"index":f.index,"function":f.function,"name":f.function_name,"nameTruncated":f.function_name_truncated,"pc":f.pc,"slots":f.slots,"span":span})
                        }).collect::<Vec<_>>();
                        json!({"start":start,"total":total,"limit":16,"frames":items})
                    }
                    None if vm.active_inspection_frames(0, 0).is_some() => {
                        json!({"error":"invalid_range"})
                    }
                    None => json!({"error":"domain_unavailable"}),
                }
            }
            DebugRequest::Globals { start, count, .. } if state == 2 => page_json(
                vm.active_inspection_globals(start as usize, count.min(16) as usize),
                start,
                count,
                vm.active_inspection_globals(0, 0).is_some(),
            ),
            DebugRequest::Locals { frame, start, count, .. } if state == 2 => {
                let mut page = page_json(
                    vm.active_inspection_locals(
                        frame as usize,
                        start as usize,
                        count.min(16) as usize,
                    ),
                    start,
                    count,
                    vm.active_inspection_locals(frame as usize, 0, 0).is_some(),
                );
                page["frame"] = json!(frame);
                page
            }
            DebugRequest::Write { local, frame, slot, kind, bits, .. } if state == 2 => {
                let value = match kind {
                    1 if bits <= u32::MAX as u64 => {
                        Some(prometeu_system::InspectionWrite::Int32(bits as u32 as i32))
                    }
                    2 => Some(prometeu_system::InspectionWrite::Int64(bits as i64)),
                    3 if f64::from_bits(bits).is_finite() => {
                        Some(prometeu_system::InspectionWrite::Float64(f64::from_bits(bits)))
                    }
                    4 if bits <= 1 => Some(prometeu_system::InspectionWrite::Boolean(bits == 1)),
                    _ => None,
                };
                match value {
                    Some(value) => match vm.active_inspection_write(
                        local.then_some(frame as usize),
                        slot as usize,
                        value,
                    ) {
                        Ok(()) => json!({"written":true,"local":local,"frame":frame,"slot":slot}),
                        Err(error) => json!({"error":error}),
                    },
                    None => json!({"error":"invalid_value"}),
                }
            }
            _ => json!({"error":"not_paused"}),
        };
        value["epoch"] = json!(epoch);
        value
    }

    pub(crate) fn studio_dimensions(&self) -> (usize, usize) {
        self.hardware.display_size()
    }
    pub(crate) fn studio_tick_index(&mut self) -> u64 {
        self.firmware.os.frame_index()
    }

    pub(crate) fn studio_frame(
        &mut self,
        previous: Option<(RenderOwnership, prometeu_hal::FrameId)>,
    ) -> Option<OwnedRgba8888Frame> {
        let active = self.firmware.os.vm().active_render_ownership();
        self.render_frame_store
            .latest_frame_after(previous)
            .filter(|frame| should_present_worker_frame(&self.firmware.state, frame, active))
    }

    pub(crate) fn studio_log_page(
        &self,
        session: &str,
        after: Option<u64>,
    ) -> Option<serde_json::Value> {
        self.firmware.os.log_wire_page(
            session,
            after,
            32,
            crate::studio::wire::LOG_PAGE_LIMIT - crate::studio::wire::HEADER_BYTES,
        )
    }

    pub(crate) fn studio_seal_logs(&mut self) -> Option<u64> {
        self.firmware.os.seal_logs()
    }

    pub(crate) fn studio_log_drops(&mut self, count: u64) {
        self.firmware.os.record_log_transport_drops(count);
    }

    pub(crate) fn studio_stop(&mut self, disposable: bool) -> Result<(), StudioStopError> {
        self.studio_pause(true);
        self.studio_wait_for_save(disposable, Instant::now() + Duration::from_secs(2))
            .map_err(StudioStopError::Refused)?;

        let deadline = Instant::now() + Duration::from_secs(2);
        let mut stop = self.firmware.os.vm().request_play_stop();
        let coordinated = stop != PlayStopState::Unregistered;
        while stop == PlayStopState::Requested {
            if Instant::now() >= deadline {
                return Err(StudioStopError::Failed("Guest Play cleanup timed out".into()));
            }
            self.studio_step(prometeu_hal::InputSignals::default())
                .map_err(StudioStopError::Failed)?;
            stop = self.firmware.os.vm().play_stop_state();
            if stop == PlayStopState::Requested {
                std::thread::sleep(self.frame_target_dt);
            }
        }
        if coordinated {
            if stop != PlayStopState::Completed {
                return Err(StudioStopError::Failed("Guest Play cleanup failed".into()));
            }
            self.studio_wait_for_save(disposable, deadline).map_err(StudioStopError::Failed)?;
        }
        self.firmware
            .os
            .stop_background_io()
            .map_err(|e| StudioStopError::Failed(format!("Save shutdown failed: {e:?}")))?;
        self.firmware.os.memcard().session.end_session();
        self.firmware.os.memcard().poll(Instant::now());
        self.firmware
            .os
            .memcard()
            .uninstall_card()
            .map_err(|e| StudioStopError::Failed(format!("Save detach failed: {e:?}")))?;
        self.firmware
            .os
            .vm()
            .stop_render_worker()
            .map_err(|e| StudioStopError::Failed(format!("Render shutdown failed: {e:?}")))?;
        self.studio_release_guest()
    }

    fn studio_wait_for_save(&mut self, disposable: bool, deadline: Instant) -> Result<(), String> {
        loop {
            let service = self.firmware.os.memcard();
            service.poll(Instant::now());
            if !service.session.io_active()
                && !service.session.has_deferred_write()
                && !service.preparation_active()
            {
                break;
            }
            if Instant::now() >= deadline {
                return Err("Save IO has not finished".into());
            }
            let lane = service.lane.clone();
            lane.wait_for_progress(lane.progress_stamp(), Duration::from_millis(5));
        }
        if self.firmware.os.memcard().session.unsaved() && !disposable {
            return Err("Unsaved game data; resume and save before stopping".into());
        }
        Ok(())
    }

    fn studio_release_guest(&mut self) -> Result<(), StudioStopError> {
        let termination = self.firmware.os.lifecycle().terminate_resident_game();
        self.hardware.audio.set_session(None);
        self.hardware.assets.shutdown();
        termination
            .map(|_| ())
            .map_err(|e| StudioStopError::Failed(format!("Guest shutdown failed: {e:?}")))
    }

    pub(crate) fn studio_abort(&mut self) {
        self.studio_pause(true);
        let _ = self.firmware.os.vm().stop_render_worker();
        let _ = self.studio_release_guest();
        let _ = self.firmware.os.stop_background_io();
    }

    fn window(&self) -> &'static Window {
        self.window.expect("window not created yet")
    }

    fn resize_surface(&mut self, width: u32, height: u32) {
        if let Some(p) = self.pixels.as_mut() {
            let _ = p.resize_surface(width, height);
        }
    }

    fn request_redraw(&self) {
        if let Some(w) = self.window.as_ref() {
            w.request_redraw();
        }
    }

    fn invalidate_host_surface(&mut self) {
        self.presentation.invalidate_host_surface();
    }

    fn request_redraw_if_needed(&mut self) {
        match self.firmware.state {
            FirmwareState::GameRunning(_) => {
                if self.presentation.should_request_redraw() {
                    self.request_redraw();
                }
            }
            _ => {
                self.request_redraw();
            }
        }
    }

    fn machine_running(&mut self) -> bool {
        !self.firmware.os.vm().paused() && !self.debugger.waiting_for_start
    }

    fn observe_latest_frame(&mut self) {
        let active_ownership = self.firmware.os.vm().active_render_ownership();
        if let Some(worker_frame) = self.render_frame_store.latest_frame()
            && should_present_worker_frame(&self.firmware.state, &worker_frame, active_ownership)
        {
            self.presentation
                .note_published_frame(worker_frame.ownership, worker_frame.frame_id.get());
        } else {
            // Observe the actual front-buffer swap, including native Hub/Shell
            // publications which do not execute a VM frame.
            let publication = self.hardware.gfx.publication_count();
            if publication > 0 {
                self.presentation.note_published_frame(active_ownership, publication);
            }
        }
    }
}

impl ApplicationHandler for HostRunner {
    fn resumed(&mut self, event_loop: &ActiveEventLoop) {
        let attrs = WindowAttributes::default()
            .with_title(format!(
                "PROMETEU | GFX: {:.1} KB | Host ticks/s: {:.1} | Load: {:.1}% (C) + {:.1}% (A) | Frame: tick {} logical {} done {}",
                0.0, 0.0, 0.0, 0, 0, 0, 0))
            .with_inner_size(LogicalSize::new((prometeu_hal::graphics_contract::WIDTH * 2) as f64, (prometeu_hal::graphics_contract::HEIGHT * 2) as f64))
            .with_min_inner_size(LogicalSize::new(320.0, 180.0));

        let window = event_loop.create_window(attrs).expect("failed to create window");

        // `pixels` stores a surface tied to the window lifetime. The current
        // winit runner owns one process-lifetime window, so we intentionally
        // promote it to a static reference for the duration of the host process.
        let window: &'static Window = Box::leak(Box::new(window));
        self.window = Some(window);

        let size = window.inner_size();
        let surface_texture = SurfaceTexture::new(size.width, size.height, window);

        let (display_w, display_h) = self.hardware.display_size();
        let mut pixels = PixelsBuilder::new(display_w as u32, display_h as u32, surface_texture)
            .present_mode(PresentMode::Fifo)
            .build()
            .expect("failed to create Pixels");

        pixels.frame_mut().fill(0);

        self.blit = Some(crate::presentation_blit::PresentationBlit::new(&pixels));
        self.pixels = Some(pixels);

        if let Err(err) = self.audio.init(self.hardware.audio.transport()) {
            eprintln!("[HostAudio] Disabled: {}", err);
        }

        self.invalidate_host_surface();
        self.request_redraw_if_needed();
        event_loop.set_control_flow(ControlFlow::Wait);
    }

    fn window_event(&mut self, event_loop: &ActiveEventLoop, _id: WindowId, event: WindowEvent) {
        self.input.handle_event(&event, self.window());

        match event {
            WindowEvent::CloseRequested => event_loop.exit(),

            WindowEvent::Resized(size) => {
                self.resize_surface(size.width, size.height);
                self.invalidate_host_surface();
                self.request_redraw_if_needed();
            }

            WindowEvent::ScaleFactorChanged { .. } => {
                let size = self.window().inner_size();
                self.resize_surface(size.width, size.height);
                self.invalidate_host_surface();
                self.request_redraw_if_needed();
            }

            WindowEvent::Occluded(false) => {
                self.invalidate_host_surface();
                self.request_redraw_if_needed();
            }

            WindowEvent::RedrawRequested => {
                let pixels = self.pixels.as_mut().expect("pixels not initialized");

                let mut presented_worker = None;
                let mut presented_frame = None;
                let sampling_enabled = self.stats.presentation_sampling_enabled();
                let mut sample_identity = None;
                let mut sample_verified = false;
                let mut sync_timeline = None;
                let mut staging_start = None;
                {
                    let frame = pixels.frame_mut();

                    let active_ownership = self.firmware.os.vm().active_render_ownership();
                    if let Some(worker_frame) = self.render_frame_store.latest_frame()
                        && should_present_worker_frame(
                            &self.firmware.state,
                            &worker_frame,
                            active_ownership,
                        )
                    {
                        presented_worker = Some((worker_frame.ownership, worker_frame.frame_id));
                        presented_frame =
                            Some((worker_frame.ownership, worker_frame.frame_id.get()));
                        if sampling_enabled {
                            sample_identity = presented_frame;
                            sample_verified = true;
                        }
                        draw_owned_rgba8888_frame_to_rgba8(&worker_frame, frame);
                    } else {
                        if sampling_enabled {
                            sync_timeline = self
                                .hardware
                                .sync_timeline()
                                .filter(|t| t.ownership == active_ownership);
                            if sync_timeline.is_some() {
                                staging_start = Some(Instant::now());
                            }
                        }
                        let src = self.hardware.gfx.front_buffer();
                        draw_rgba8888_to_rgba8(src, frame);
                        let publication = self.hardware.gfx.publication_count();
                        if publication > 0 {
                            presented_frame = Some((active_ownership, publication));
                        }
                        if sampling_enabled {
                            if let Some(identity) = verified_sync_identity(
                                self.hardware.gfx.publication_identity(),
                                active_ownership,
                            ) {
                                sample_identity = Some(identity);
                                sample_verified = true;
                            } else {
                                sample_identity = presented_frame;
                            }
                        }
                    }
                }

                let size = self.window.expect("window").inner_size();
                let rendered = std::cell::Cell::new(false);
                let viewport = crate::viewport::Viewport::new(
                    (size.width, size.height),
                    self.hardware.display_size(),
                );
                let present_start = Instant::now();
                let result = pixels.render_with(|encoder, target, _| {
                    if let Some(viewport) = viewport {
                        self.blit.as_ref().expect("blit").render(encoder, target, viewport);
                        rendered.set(true);
                    }
                    Ok(())
                });
                let timeline_end = sync_timeline.map(|_| Instant::now());
                let present_elapsed = present_start.elapsed();
                self.stats.record_present_time(present_elapsed);
                if sampling_enabled {
                    let recorded = self.stats.record_sample_attempt(
                        present_elapsed,
                        result.is_ok(),
                        rendered.get(),
                        sample_identity,
                        presented_worker.is_some(),
                        sample_verified,
                    );
                    if let Some(repeat) = recorded {
                        self.stats.record_sync_timeline(
                            repeat,
                            sync_timeline,
                            staging_start,
                            present_start,
                            timeline_end,
                        );
                    }
                    if result.is_ok()
                        && rendered.get()
                        && sample_verified
                        && let Some(t) = sync_timeline
                    {
                        self.hardware.acknowledge_sync_timeline(t.ownership, t.frame_id);
                    }
                }
                if result.is_err() {
                    event_loop.exit();
                } else if rendered.get() {
                    if let Some((ownership, frame_id)) = presented_frame {
                        self.stats.record_presented(ownership, frame_id);
                    }
                    if let Some((ownership, frame_id)) = presented_worker {
                        self.firmware
                            .os
                            .vm()
                            .record_presented_render_worker_frame(ownership, frame_id);
                    }
                    self.presentation.mark_presented();
                }
            }

            WindowEvent::KeyboardInput { event, .. } => {
                if let PhysicalKey::Code(code) = event.physical_key {
                    let is_down = event.state == ElementState::Pressed;

                    if is_down && code == KeyCode::KeyD && self.debugger.waiting_for_start {
                        self.debugger.waiting_for_start = false;
                        self.invalidate_host_surface();
                        self.request_redraw_if_needed();
                        println!("[Debugger] Execution started!");
                    }
                }
            }

            _ => {}
        }
    }

    /// Called by `winit` when the application is idle and ready to perform updates.
    /// This is where the core execution loop lives.
    fn about_to_wait(&mut self, event_loop: &ActiveEventLoop) {
        if let Some(library) = self.library_scan.as_ref().and_then(|scan| scan.try_recv().ok()) {
            for diagnostic in library.diagnostics() {
                eprintln!(
                    "games-root: omitted candidate {}: {:?}",
                    diagnostic.path.display(),
                    diagnostic.reason
                );
            }
            self.firmware.hub.set_game_library(library);
            self.library_scan = None;
            self.invalidate_host_surface();
            self.request_redraw_if_needed();
        }
        let was_debugger_connected = self.debugger.stream.is_some();
        let was_waiting_for_start = self.debugger.waiting_for_start;
        let was_paused = self.firmware.os.vm().paused();

        // 1. Process pending debug commands from the network.
        self.debugger.check_commands(&mut self.firmware, &mut self.hardware);

        // Sync debugger inspection state; this is not a guest-visible debug ABI switch.
        self.firmware.os.vm().set_inspection_active(self.debugger.stream.is_some());

        // 2. Maintain a filesystem connection if it was lost (e.g., directory removed).
        if let Some(root) = &self.fs_root
            && self.firmware.os.fs().needs_mount()
            && std::path::Path::new(root).exists()
        {
            let backend = HostDirBackend::new(root);
            self.firmware.os.fs().mount(Box::new(backend));
        }

        if self.input.take_home_requested() {
            self.input.clear_guest_signals();
            self.firmware.request_home_from_host();
            self.invalidate_host_surface();
            self.request_redraw_if_needed();
        }

        // 3. Timing Management (The heart of determinism).
        // We measure the elapsed time since the last iteration and add it to an
        // accumulator. We then execute exactly as many 60Hz slices as the
        // accumulator allows.
        let now = Instant::now();
        let mut frame_delta = now.duration_since(self.last_frame_time);

        // Safety cap: if the OS freezes or we fall behind too much, we don't try
        // to catch up indefinitely (avoiding the "death spiral").
        if frame_delta > Duration::from_millis(100) {
            frame_delta = Duration::from_millis(100);
        }

        self.last_frame_time = now;
        self.accumulator += frame_delta;

        // Consume time in exact 60Hz slices.
        while self.accumulator >= self.frame_target_dt {
            // Reclaim returned audio owners before another guest attempt, even
            // when the previous attempt paused or stopped at backpressure.
            self.tick_machine();

            self.accumulator -= self.frame_target_dt;
            self.stats.record_frame();
        }

        if was_debugger_connected != self.debugger.stream.is_some()
            || was_waiting_for_start != self.debugger.waiting_for_start
            || was_paused != self.firmware.os.vm().paused()
        {
            self.invalidate_host_surface();
        }

        // 4. Feedback and Synchronization.
        self.observe_latest_frame();
        self.audio.update_stats(&mut self.stats);

        // Update technical statistics displayed in the window title.
        self.stats.update(now, self.window, &mut self.firmware);

        // Synchronize system logs to the host console.
        let last_seq = self.log_sink.last_seq().unwrap_or(u64::MAX);
        let new_events = if last_seq == u64::MAX {
            self.firmware.os.recent_logs(4096)
        } else {
            self.firmware.os.logs_after(last_seq)
        };
        self.log_sink.process_events(new_events);

        // 5. Request redraw only when a new logical frame was published or the
        // host-owned presentation surface became invalid.
        self.request_redraw_if_needed();
        event_loop.set_control_flow(desired_control_flow(
            Instant::now(),
            self.machine_running(),
            self.accumulator,
            self.frame_target_dt,
        ));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn synchronous_sample_identity_requires_current_ownership() {
        use prometeu_hal::{FrameId, app_mode::AppMode};
        let app = "00000000-0000-4000-8000-000000000002".parse().unwrap();
        let a = RenderOwnership::new(1, AppMode::Game, app);
        let b = RenderOwnership::new(2, AppMode::Game, app);
        assert_eq!(verified_sync_identity(Some((a, FrameId::ZERO)), a), Some((a, 0)));
        assert_eq!(verified_sync_identity(Some((a, FrameId::ZERO)), b), None);
        assert_eq!(verified_sync_identity(None, a), None);
    }

    #[test]
    fn studio_background_io_runs_admitted_mount_before_any_firmware_tick() {
        for start_worker in [false, true] {
            let mut host = HostRunner::new(None, None);
            let (entered, receiver) = std::sync::mpsc::channel();
            host.firmware
                .os
                .memcard()
                .mount_card_with(move || {
                    entered.send(()).unwrap();
                    Err(prometeu_system::memcard::image::Error::InvalidState)
                })
                .unwrap();
            if start_worker {
                host.studio_start_background_io();
                receiver
                    .recv_timeout(Duration::from_secs(2))
                    .expect("mount worker did not run before firmware");
                let deadline = Instant::now() + Duration::from_secs(2);
                while host.firmware.os.memcard().preparation_active() {
                    assert!(Instant::now() < deadline);
                    host.firmware.os.memcard().poll(Instant::now());
                    std::thread::yield_now();
                }
            }
            host.firmware.os.memcard().poll(Instant::now() + Duration::from_secs(2));
            assert_eq!(host.firmware.os.memcard().host_faulted(), !start_worker);
            assert!(matches!(host.firmware.state, FirmwareState::Reset(_)));
            host.studio_abort();
        }
    }

    #[test]
    fn studio_stress_demoscene_publishes_graphics_and_native_music() {
        let cart = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-cartridges/stress-console");
        let mut host = HostRunner::new(None, None);
        host.set_boot_target(BootTarget::Cartridge {
            path: cart.to_string_lossy().into_owned(),
            debug: false,
            debug_port: 0,
        });
        let deadline = Instant::now() + Duration::from_secs(5);
        while !host.studio_boot_step(true).unwrap() {
            assert!(Instant::now() < deadline);
            std::thread::sleep(Duration::from_millis(1));
        }
        let (mut callback, mut reclaimer) = crate::audio::AudioCallback::new();
        let transport = host.hardware.audio.transport();
        let mut pcm = [0.0; 1600];
        let mut audible = false;
        while host.studio_frame(None).is_none() || !audible {
            assert!(Instant::now() < deadline, "demo did not publish graphics/music");
            host.studio_step(Default::default()).unwrap();
            callback.render(&transport, &mut pcm);
            audible |= pcm.iter().any(|x| x.abs() > 0.001);
            reclaimer.service(&transport);
            std::thread::sleep(Duration::from_millis(2));
        }
        assert!(callback.diagnostics().maximum_voices > 0);
        assert_eq!(
            host.studio_frame(None).unwrap().ownership.app_id,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap()
        );
        let before_pause = callback.diagnostics().frames;
        host.studio_pause(true);
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().all(|x| *x == 0.0));
        assert_eq!(callback.diagnostics().frames, before_pause);
        reclaimer.service(&transport);
        host.studio_pause(false);
        callback.render(&transport, &mut pcm);
        assert!(callback.diagnostics().frames > before_pause);
        reclaimer.service(&transport);
        host.studio_stop(true).unwrap();
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().all(|x| *x == 0.0));
    }

    #[test]
    fn studio_can_boot_and_publish_without_a_window() {
        let cart = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-cartridges/dummy-boy");
        let mut host = HostRunner::new(None, None);
        host.set_boot_target(BootTarget::Cartridge {
            path: cart.to_string_lossy().into_owned(),
            debug: false,
            debug_port: 0,
        });
        let deadline = Instant::now() + Duration::from_secs(5);
        while !host.studio_boot_step(true).unwrap() {
            assert!(Instant::now() < deadline);
            std::thread::sleep(Duration::from_millis(1));
        }
        host.studio_pause(true);
        host.studio_pause(false);
        for _ in 0..60 {
            host.studio_step(Default::default()).unwrap();
            std::thread::sleep(Duration::from_millis(2));
        }
        let frame = host.studio_frame(None);
        let published = host.render_frame_store.latest_frame().map(|f| (f.frame_id, f.ownership));
        let active = host.firmware.os.vm().active_render_ownership();
        assert!(
            frame.is_some(),
            "store {published:?}, owner {active:?}, state {:?}, frame {}",
            host.firmware.state,
            host.firmware.os.frame_index()
        );
        let frame = frame.unwrap();
        assert!(host.studio_frame(Some((frame.ownership, frame.frame_id))).is_none());
        // Exercise the same audio transport/callback through Studio lifecycle,
        // without requiring a physical output device in this contract test.
        use prometeu_hal::{AudioBridge, LoopMode, sample::Sample};
        let (mut callback, mut reclaimer) = crate::audio::AudioCallback::new();
        assert_eq!(
            host.hardware.audio.play_sample(
                Arc::new(Sample::new(48000, vec![1000; 32])),
                0,
                255,
                0,
                1.0,
                0,
                LoopMode::On,
            ),
            prometeu_hal::AudioOpStatus::Ok
        );
        host.hardware.audio.finish_frame();
        let transport = host.hardware.audio.transport();
        let mut pcm = [0.0; 64];
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().any(|sample| *sample != 0.0));
        reclaimer.service(&transport);
        host.studio_pause(true);
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().all(|sample| *sample == 0.0));
        reclaimer.service(&transport);
        host.studio_pause(false);
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().any(|sample| *sample != 0.0));
        reclaimer.service(&transport);
        host.studio_stop(true).unwrap();
        callback.render(&transport, &mut pcm);
        assert!(pcm.iter().all(|sample| *sample == 0.0));
    }
    use prometeu_firmware::BootTarget;
    use prometeu_firmware::firmware::firmware_state::{
        GameRunningStep, HubHomeStep, ShellRunningStep,
    };
    use prometeu_hal::app_mode::AppMode;
    use prometeu_hal::debugger_protocol::DEVTOOLS_PROTOCOL_VERSION;
    use prometeu_hal::telemetry::{CertificationConfig, TelemetryFrame};
    use prometeu_hal::{FrameId, OwnedRgba8888Frame, RenderOwnership, RenderWorkerFrameSink};
    use prometeu_system::task::TaskId;
    use std::io::{Read, Write};
    use std::net::TcpStream;

    #[test]
    fn desktop_worker_survives_repeated_home_resume_and_cold_reset() {
        use prometeu_firmware::firmware::firmware_state::ResetStep;
        use prometeu_hal::InputSignals;
        let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-cartridges/dummy-boy");
        let mut runner = HostRunner::new(None, None);
        runner.set_boot_target(BootTarget::Cartridge {
            path: path.to_string_lossy().into_owned(),
            debug: false,
            debug_port: 0,
        });
        let signals = InputSignals::default();
        for cycle in 0..32 {
            runner.firmware.change_state(
                FirmwareState::Reset(ResetStep),
                &signals,
                &mut runner.hardware,
            );
            assert_eq!(runner.firmware.os.sessions().vm_session_count(), 0);
            for _ in 0..6000 {
                runner.firmware.tick(&signals, &mut runner.hardware);
                if matches!(runner.firmware.state, FirmwareState::GameRunning(_)) {
                    break;
                }
                assert!(!matches!(runner.firmware.state, FirmwareState::AppCrashes(_)));
                std::thread::sleep(Duration::from_millis(1));
            }
            assert!(matches!(runner.firmware.state, FirmwareState::GameRunning(_)), "boot {cycle}");
            for _ in 0..8 {
                runner.firmware.tick(&signals, &mut runner.hardware);
            }
            // Successful session publications must drive redraw even when the
            // physical surface has not otherwise been invalidated.
            let completed = runner.firmware.os.vm().logical_frame_index();
            assert!(completed > 0, "session published a frame in boot {cycle}");
            runner.observe_latest_frame();
            runner.presentation.mark_presented();
            runner.firmware.tick(&signals, &mut runner.hardware);
            runner.observe_latest_frame();
            assert!(runner.presentation.needs_redraw(), "new session frame must redraw");
            runner.firmware.request_home_from_host();
            for _ in 0..32 {
                runner.firmware.tick(&signals, &mut runner.hardware);
                if matches!(runner.firmware.state, FirmwareState::HubHome(_)) {
                    break;
                }
            }
            assert!(matches!(runner.firmware.state, FirmwareState::HubHome(_)), "home {cycle}");
            runner.observe_latest_frame();
            runner.presentation.mark_presented();
            let vm_frame = runner.firmware.os.vm().logical_frame_index();
            runner.firmware.tick(&signals, &mut runner.hardware);
            assert_eq!(runner.firmware.os.vm().logical_frame_index(), vm_frame);
            runner.observe_latest_frame();
            assert!(
                runner.presentation.needs_redraw(),
                "native Hub publication must redraw without a VM frame"
            );
            assert!(runner.firmware.resume_resident_game_from_home());
            for _ in 0..8 {
                runner.firmware.tick(&signals, &mut runner.hardware);
            }
            assert!(
                matches!(runner.firmware.state, FirmwareState::GameRunning(_)),
                "resume {cycle}"
            );
            assert_eq!(runner.firmware.os.sessions().vm_session_count(), 1);
        }
        runner.firmware.change_state(
            FirmwareState::Reset(ResetStep),
            &signals,
            &mut runner.hardware,
        );
        assert_eq!(runner.firmware.os.sessions().vm_session_count(), 0);
    }

    #[test]
    fn presentation_state_requires_initial_redraw_only_once() {
        let mut state = PresentationState::default();

        assert!(state.should_request_redraw());
        assert!(!state.should_request_redraw());

        state.mark_presented();

        assert!(!state.should_request_redraw());
    }

    #[test]
    fn presentation_state_requests_redraw_for_new_frame_publication() {
        let ownership = RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let mut state = PresentationState::default();
        state.mark_presented();

        state.note_published_frame(ownership, 1);

        assert!(state.should_request_redraw());
        state.mark_presented();
        assert_eq!(
            state.last_presented_frame,
            Some(PresentationFrameMarker { ownership, frame_id: 1 })
        );
    }

    #[test]
    fn presentation_state_requests_redraw_when_ownership_changes_with_lower_frame_id() {
        let first = RenderOwnership::new(
            3,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let next = RenderOwnership::new(
            4,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let mut state = PresentationState::default();

        state.note_published_frame(first, 120);
        state.mark_presented();

        state.note_published_frame(next, 0);

        assert!(state.should_request_redraw());
        state.mark_presented();
        assert_eq!(
            state.last_presented_frame,
            Some(PresentationFrameMarker { ownership: next, frame_id: 0 })
        );
    }

    #[test]
    fn presentation_state_requests_redraw_for_host_invalidation_without_new_frame() {
        let mut state = PresentationState::default();
        state.mark_presented();

        state.invalidate_host_surface();

        assert!(state.should_request_redraw());
        state.mark_presented();
        assert!(!state.needs_redraw());
    }

    #[test]
    fn desired_control_flow_waits_until_next_logical_deadline_while_running() {
        let now = Instant::now();
        let flow =
            desired_control_flow(now, true, Duration::from_millis(5), Duration::from_millis(16));

        match flow {
            ControlFlow::WaitUntil(deadline) => {
                assert_eq!(deadline.duration_since(now), Duration::from_millis(11));
            }
            other => panic!("unexpected control flow: {:?}", other),
        }
    }

    #[test]
    fn desired_control_flow_uses_idle_poll_when_machine_is_not_running() {
        let now = Instant::now();
        let flow =
            desired_control_flow(now, false, Duration::from_millis(5), Duration::from_millis(16));

        match flow {
            ControlFlow::WaitUntil(deadline) => {
                assert_eq!(deadline.duration_since(now), IDLE_HOST_POLL_DT);
            }
            other => panic!("unexpected control flow: {:?}", other),
        }
    }

    #[test]
    fn worker_frame_presentation_requires_game_state_and_current_ownership() {
        let active = RenderOwnership::new(
            3,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000001"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        let current = OwnedRgba8888Frame::packed(FrameId::new(9), active, 1, 1, vec![0xFF00FFFF])
            .expect("test frame");
        let stale = OwnedRgba8888Frame::packed(
            FrameId::new(8),
            RenderOwnership::new(
                2,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            1,
            1,
            vec![0xFF00FFFF],
        )
        .expect("test frame");

        assert!(should_present_worker_frame(
            &FirmwareState::GameRunning(GameRunningStep::new(TaskId(1))),
            &current,
            active,
        ));
        assert!(!should_present_worker_frame(
            &FirmwareState::GameRunning(GameRunningStep::new(TaskId(1),)),
            &stale,
            active,
        ));
        assert!(!should_present_worker_frame(
            &FirmwareState::ShellRunning(ShellRunningStep::new(TaskId(2))),
            &current,
            active,
        ));
        assert!(!should_present_worker_frame(
            &FirmwareState::HubHome(HubHomeStep),
            &current,
            active,
        ));
    }

    #[test]
    fn host_presentation_observes_worker_publication_store() {
        let store = LatestRenderFrameStore::default();
        let frame = OwnedRgba8888Frame::packed(
            FrameId::new(9),
            RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000001"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            1,
            1,
            vec![0xFF00FFFF],
        )
        .expect("test frame");

        store.publish(frame).expect("store publish");

        let mut presentation = PresentationState::default();
        presentation.mark_presented();
        let published = store.latest_frame().expect("published frame");
        presentation.note_published_frame(published.ownership, published.frame_id.get());

        assert!(presentation.should_request_redraw());
        presentation.mark_presented();
        assert_eq!(
            presentation.last_presented_frame,
            Some(PresentationFrameMarker { ownership: published.ownership, frame_id: 9 })
        );
    }

    #[test]
    fn host_debugger_maps_cert_events_from_host_owned_sources() {
        let telemetry = TelemetryFrame {
            glyph_slots_used: 3,
            heap_used_bytes: 4096,
            logs_count: 7,
            ..Default::default()
        };
        let config = CertificationConfig {
            enabled: true,
            max_glyph_slots_used: Some(2),
            max_heap_bytes: Some(2048),
            max_logs_per_frame: Some(5),
            ..Default::default()
        };

        match HostDebugger::cert_event_from_snapshot(0xCA04, telemetry, &config, 12) {
            Some(prometeu_hal::debugger_protocol::DebugEvent::Cert {
                rule,
                used,
                limit,
                frame_index,
            }) => {
                assert_eq!(rule, "max_glyph_slots_used");
                assert_eq!(used, 3);
                assert_eq!(limit, 2);
                assert_eq!(frame_index, 12);
            }
            other => panic!("unexpected glyph cert event: {:?}", other),
        }
        match HostDebugger::cert_event_from_snapshot(0xCA06, telemetry, &config, 12) {
            Some(prometeu_hal::debugger_protocol::DebugEvent::Cert {
                rule,
                used,
                limit,
                frame_index,
            }) => {
                assert_eq!(rule, "max_heap_bytes");
                assert_eq!(used, 4096);
                assert_eq!(limit, 2048);
                assert_eq!(frame_index, 12);
            }
            other => panic!("unexpected heap cert event: {:?}", other),
        }
        match HostDebugger::cert_event_from_snapshot(0xCA07, telemetry, &config, 12) {
            Some(prometeu_hal::debugger_protocol::DebugEvent::Cert {
                rule,
                used,
                limit,
                frame_index,
            }) => {
                assert_eq!(rule, "max_logs_per_frame");
                assert_eq!(used, 7);
                assert_eq!(limit, 5);
                assert_eq!(frame_index, 12);
            }
            other => panic!("unexpected logs cert event: {:?}", other),
        }
    }

    #[test]
    fn host_debugger_maps_telemetry_from_atomic_snapshot_fields() {
        let telemetry = TelemetryFrame {
            frame_index: 8,
            vm_steps: 123,
            syscalls: 9,
            cycles_used: 456,
            cycles_budget: 789,
            host_cpu_time_us: 321,
            violations: 2,
            glyph_slots_used: 1,
            glyph_slots_total: 16,
            sound_slots_used: 0,
            sound_slots_total: 8,
            tilemap_slots_used: 2,
            tilemap_slots_total: 16,
            ..Default::default()
        };

        match HostDebugger::telemetry_event_from_snapshot(telemetry) {
            prometeu_hal::debugger_protocol::DebugEvent::Telemetry {
                frame_index,
                vm_steps,
                syscalls,
                cycles,
                cycles_budget,
                host_cpu_time_us,
                violations,
                glyph_slots_used,
                glyph_slots_total,
                sound_slots_used,
                sound_slots_total,
                tilemap_slots_used,
                tilemap_slots_total,
            } => {
                assert_eq!(frame_index, 8);
                assert_eq!(vm_steps, 123);
                assert_eq!(syscalls, 9);
                assert_eq!(cycles, 456);
                assert_eq!(cycles_budget, 789);
                assert_eq!(host_cpu_time_us, 321);
                assert_eq!(violations, 2);
                assert_eq!(glyph_slots_used, 1);
                assert_eq!(glyph_slots_total, 16);
                assert_eq!(sound_slots_used, 0);
                assert_eq!(sound_slots_total, 8);
                assert_eq!(tilemap_slots_used, 2);
                assert_eq!(tilemap_slots_total, 16);
            }
            other => panic!("unexpected telemetry event: {:?}", other),
        }
    }

    // These ignored tests intentionally cover host-dependent behavior that requires
    // real socket bind/connect coordination. Deterministic debugger state changes
    // are covered below the host layer in `debugger.rs`.
    #[test]
    #[ignore = "requires localhost TCP bind/connect; run via `make test-debugger-socket`"]
    fn test_debug_port_opens() {
        let mut runner = HostRunner::new(None, None);
        let port = 9999;
        runner.set_boot_target(BootTarget::Cartridge {
            path: "dummy.bin".to_string(),
            debug: true,
            debug_port: port,
        });

        assert!(runner.debugger.waiting_for_start);
        assert!(runner.debugger.listener.is_some());

        // Check if we can connect
        {
            let mut stream =
                TcpStream::connect(format!("127.0.0.1:{}", port)).expect("Should connect");
            // Short sleep to ensure the OS processes
            std::thread::sleep(std::time::Duration::from_millis(100));

            // Simulates the loop to accept the connection
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
            assert!(runner.debugger.stream.is_some(), "Stream should have been kept open");

            // Handshake Check
            let mut buf = [0u8; 2048];
            let n = stream.read(&mut buf).expect("Should read handshake");
            let resp: serde_json::Value =
                serde_json::from_slice(&buf[..n]).expect("Handshake should be valid JSON");
            assert_eq!(resp["type"], "handshake");
            assert_eq!(resp["protocol_version"], DEVTOOLS_PROTOCOL_VERSION);

            // Send start via JSON
            stream
                .write_all(b"{\"type\":\"start\"}\n")
                .expect("Connection should be open for writing");
            std::thread::sleep(std::time::Duration::from_millis(50));

            // Process the received command
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
            assert!(
                !runner.debugger.waiting_for_start,
                "Execution should have started after start command"
            );
            assert!(
                runner.debugger.listener.is_some(),
                "Listener should remain open for reconnections"
            );
        }

        // Now that the stream is out of the test scope, the runner should detect closure on next check
        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
        assert!(
            runner.debugger.stream.is_none(),
            "Stream should have been closed after client disconnected"
        );
    }

    #[test]
    #[ignore = "requires localhost TCP bind/connect; run via `make test-debugger-socket`"]
    fn test_debug_reconnection() {
        let mut runner = HostRunner::new(None, None);
        let port = 9998;
        runner.set_boot_target(BootTarget::Cartridge {
            path: "dummy.bin".to_string(),
            debug: true,
            debug_port: port,
        });

        // 1. Connect and start
        {
            let mut stream =
                TcpStream::connect(format!("127.0.0.1:{}", port)).expect("Should connect 1");
            std::thread::sleep(std::time::Duration::from_millis(50));
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
            assert!(runner.debugger.stream.is_some());

            stream.write_all(b"{\"type\":\"start\"}\n").expect("Should write start");
            std::thread::sleep(std::time::Duration::from_millis(50));
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
            assert!(!runner.debugger.waiting_for_start);
            // Currently the listener is closed here.
        }

        // 2. Disconnect (clears stream in runner)
        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
        assert!(runner.debugger.stream.is_none());

        // 3. Try to reconnect - SHOULD FAIL currently, but we want it to WORK
        let stream2 = TcpStream::connect(format!("127.0.0.1:{}", port));
        assert!(stream2.is_ok(), "Should accept new connection even after start");

        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
        assert!(
            runner.debugger.stream.is_some(),
            "Stream should have been accepted on reconnection"
        );
    }

    #[test]
    #[ignore = "requires localhost TCP bind/connect; run via `make test-debugger-socket`"]
    fn test_debug_refuse_second_connection() {
        let mut runner = HostRunner::new(None, None);
        let port = 9997;
        runner.set_boot_target(BootTarget::Cartridge {
            path: "dummy.bin".to_string(),
            debug: true,
            debug_port: port,
        });

        // 1. First connection
        let mut _stream1 =
            TcpStream::connect(format!("127.0.0.1:{}", port)).expect("Should connect 1");
        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
        assert!(runner.debugger.stream.is_some());

        // 2. Second connection
        let mut stream2 = TcpStream::connect(format!("127.0.0.1:{}", port))
            .expect("Should connect 2 (OS accepts)");
        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware); // Should accept and close stream2

        // Check if stream2 was closed by the server
        let mut buf = [0u8; 10];
        stream2.set_read_timeout(Some(std::time::Duration::from_millis(100))).unwrap();
        let res = stream2.read(&mut buf);
        assert!(
            matches!(res, Ok(0)) || res.is_err(),
            "Second connection should be closed by server"
        );

        assert!(runner.debugger.stream.is_some(), "First connection should continue active");
    }

    #[test]
    #[ignore = "requires localhost TCP bind/connect; run via `make test-debugger-socket`"]
    fn test_get_state_returns_response() {
        let mut runner = HostRunner::new(None, None);
        let port = 9996;
        runner.set_boot_target(BootTarget::Cartridge {
            path: "dummy.bin".to_string(),
            debug: true,
            debug_port: port,
        });

        let stream = TcpStream::connect(format!("127.0.0.1:{}", port)).expect("Should connect");
        std::thread::sleep(std::time::Duration::from_millis(100));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);

        use std::io::BufRead;
        let mut reader = std::io::BufReader::new(stream);

        let mut line = String::new();
        reader.read_line(&mut line).expect("Should read handshake");
        assert!(line.contains("handshake"));

        // Send getState
        reader.get_mut().write_all(b"{\"type\":\"getState\"}\n").expect("Should write getState");
        std::thread::sleep(std::time::Duration::from_millis(100));

        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);

        // Check if response received (may have events/logs before)
        loop {
            line.clear();
            reader.read_line(&mut line).expect("Should read line");
            if line.is_empty() {
                break;
            }

            if let Ok(resp) = serde_json::from_str::<serde_json::Value>(&line)
                && resp["type"] == "getState"
            {
                return;
            }
        }
        panic!("Did not receive getState response");
    }

    #[test]
    #[ignore = "requires localhost TCP bind/connect; run via `make test-debugger-socket`"]
    fn test_debug_resume_on_disconnect() {
        let mut runner = HostRunner::new(None, None);
        let port = 9995;
        runner.set_boot_target(BootTarget::Cartridge {
            path: "dummy.bin".to_string(),
            debug: true,
            debug_port: port,
        });

        // 1. Connect and pause
        {
            let mut stream =
                TcpStream::connect(format!("127.0.0.1:{}", port)).expect("Should connect");
            std::thread::sleep(std::time::Duration::from_millis(50));
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);

            stream.write_all(b"{\"type\":\"pause\"}\n").expect("Should write pause");
            std::thread::sleep(std::time::Duration::from_millis(50));
            runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);
            assert!(runner.firmware.os.vm().paused(), "VM should be paused");
        }

        // 2. Disconnect (stream goes out of scope)
        std::thread::sleep(std::time::Duration::from_millis(50));
        runner.debugger.check_commands(&mut runner.firmware, &mut runner.hardware);

        // 3. Check if unpaused
        assert!(!runner.firmware.os.vm().paused(), "VM should have unpaused after disconnect");
        assert!(!runner.debugger.waiting_for_start, "VM should have left waiting_for_start state");
    }
}
