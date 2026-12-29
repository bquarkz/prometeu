//! Interactive Play integration, separate from the automation host.
#[cfg(feature = "studio-frame-profile")]
pub(crate) mod audio_profile;
mod diagnostic;
pub(crate) mod platform;
#[cfg(feature = "studio-frame-profile")]
pub(crate) mod profile;
mod transport;
pub mod wire;

use crate::runner::HostRunner;
use prometeu_hal::InputSignals;
use std::{
    io,
    time::{Duration, Instant},
};
use transport::Transport;
use wire::pb::{self, envelope::Payload};

#[derive(Debug, PartialEq, Eq)]
enum ControlAction {
    Start,
    Arm,
    Pause,
    Resume,
    Stop,
    Noop,
    Invalid,
}

fn control_action(command: u16, state: u32, started: bool) -> ControlAction {
    match command {
        STOP => ControlAction::Stop,
        START if state == 0 => ControlAction::Start,
        START if state == 2 && !started => ControlAction::Arm,
        PAUSE if state == 0 || state == 1 => ControlAction::Pause,
        RESUME if state == 2 && started => ControlAction::Resume,
        PAUSE if state == 2 => ControlAction::Noop,
        RESUME if state == 1 => ControlAction::Noop,
        _ => ControlAction::Invalid,
    }
}
use wire::*;

fn result(
    transport: &Transport,
    command: u16,
    request: u64,
    status: u16,
    epoch: u64,
    tick: u64,
    text: &str,
) -> io::Result<()> {
    transport.send(
        request,
        Payload::Result(pb::Result {
            command: command.into(),
            status: status.into(),
            epoch,
            tick,
            diagnostic: text.to_owned(),
            ..Default::default()
        }),
    )
}
fn input(p: &pb::Input, width: usize, height: usize) -> io::Result<(u64, InputSignals)> {
    let mask = p.buttons;
    if mask & !0x1fff != 0 {
        return Err(invalid("Invalid Studio input bits"));
    }
    let x = p.touch_x;
    let y = p.touch_y;
    if mask & 0x1000 != 0 && (x < 0 || y < 0 || x as usize >= width || y as usize >= height) {
        return Err(invalid("Studio touch outside display"));
    }
    let bit = |n: u32| mask & (1u32 << n) != 0;
    Ok((
        p.epoch,
        InputSignals {
            up_signal: bit(0),
            down_signal: bit(1),
            left_signal: bit(2),
            right_signal: bit(3),
            a_signal: bit(4),
            b_signal: bit(5),
            x_signal: bit(6),
            y_signal: bit(7),
            l_signal: bit(8),
            r_signal: bit(9),
            start_signal: bit(10),
            select_signal: bit(11),
            f_signal: bit(12),
            x_pos: x,
            y_pos: y,
        },
    ))
}

const TERMINAL_BUDGET: Duration = Duration::from_secs(2);
const LOG_DRAIN_BUDGET: Duration = Duration::from_millis(500);

fn flush_deadline(terminal_deadline: Instant) -> Instant {
    terminal_deadline - LOG_DRAIN_BUDGET
}

fn drain_deadline(terminal_deadline: Instant, flushed_at: Instant) -> Instant {
    terminal_deadline.min(flushed_at + LOG_DRAIN_BUDGET)
}

const LOG_POLL_INTERVAL: Duration = Duration::from_millis(50);

struct SourceStep {
    mode: u8,
    depth: usize,
    span: (u32, u32, u32),
}

impl SourceStep {
    fn reached(&self, depth: usize, span: Option<(u32, u32, u32)>) -> bool {
        let Some(span) = span else { return false };
        match self.mode {
            1 => depth != self.depth || span != self.span,
            2 => depth < self.depth || (depth == self.depth && span != self.span),
            3 => depth < self.depth,
            _ => false,
        }
    }
}

fn next_log_poll(previous: Instant) -> Instant {
    let now = Instant::now();
    let next = previous + LOG_POLL_INTERVAL;
    if next <= now { now + LOG_POLL_INTERVAL } else { next }
}

fn service_log_read(
    runner: &mut HostRunner,
    transport: &Transport,
    session: &str,
) -> io::Result<bool> {
    runner.studio_log_drops(transport.take_log_drops());
    let Some(message) = transport.log_request() else {
        return Ok(false);
    };
    let page = runner
        .studio_log_page(
            session,
            match message.payload {
                Some(Payload::LogRead(cursor)) => cursor.sequence,
                _ => return Err(invalid("Invalid log request")),
            },
        )
        .ok_or_else(|| invalid("Studio log cursor exceeds native stream"))?;
    let payload = serde_json::to_vec(&page).map_err(io::Error::other)?;
    transport.reply_log(message.request, payload);
    Ok(true)
}

fn drain_logs(
    runner: &mut HostRunner,
    transport: &Transport,
    session: &str,
    watermark: Option<u64>,
    epoch: u64,
    deadline: Instant,
) -> io::Result<()> {
    let mut next_read = Instant::now();
    while Instant::now() < deadline && transport.failure().is_none() {
        for _ in 0..64 {
            let Some(message) = transport.next() else {
                break;
            };
            if let Some(Payload::LogDrained(drained)) = &message.payload {
                if message.request == 0 {
                    return Err(invalid("Invalid Studio drain acknowledgement"));
                }
                let cursor = drained.sequence;
                let outcome = drained.outcome;
                if cursor > watermark || outcome > 2 || (outcome == 0 && cursor != watermark) {
                    return Err(invalid("Inconsistent Studio drain acknowledgement"));
                }
                return Ok(());
            }
            if matches!(message.payload, Some(Payload::Ping(_))) {
                transport.send(
                    message.request,
                    Payload::Pong(pb::Pong {
                        epoch,
                        tick: runner.studio_tick_index(),
                        state: 2,
                        ..Default::default()
                    }),
                )?;
            }
        }
        if Instant::now() >= next_read && service_log_read(runner, transport, session)? {
            next_read = next_log_poll(next_read);
        }
        std::thread::sleep(Duration::from_millis(1));
    }
    Ok(())
}

pub(crate) fn run(mut runner: HostRunner, boot: Bootstrap) -> io::Result<()> {
    let session = diagnostic::hex(&boot.session);
    let transport = Transport::connect(&boot)?;
    let mut next_log_read = Instant::now();
    runner.studio_start_background_io();
    runner.studio_audio_init();
    let (width, height) = runner.studio_dimensions();
    frame_bytes(width as u32, height as u32, width as u32)?;
    let mut ready = false;
    let mut started = false;
    let mut state = 0u32;
    let mut epoch = 1u64;
    let mut signals = InputSignals::default();
    let mut next_tick = Instant::now();
    let boot_deadline = Instant::now() + Duration::from_secs(10);
    let slice = Duration::from_nanos(
        1_000_000_000 / u64::from(prometeu_hal::graphics_contract::REFRESH_HZ),
    );
    let mut last_request = 0;
    let mut debug_client = false;
    let mut debug_step_deadline: Option<Instant> = None;
    let mut source_step: Option<SourceStep> = None;
    let mut last_frame = None;
    let mut camera_cache: Option<(u64, Vec<prometeu_system::CameraSnapshotEntry>)> = None;
    let mut error_kind = "host";
    let mut stop_deadline = None;
    let outcome = (|| -> io::Result<()> {
        loop {
            if let Some(error) = transport.failure() {
                error_kind = "transport";
                return Err(invalid(&error));
            }
            if ready && transport.idle() > Duration::from_secs(5) {
                error_kind = "watchdog";
                return Err(invalid("Studio control heartbeat expired"));
            }
            for _ in 0..64 {
                let Some(message) = transport.next() else {
                    break;
                };
                let request_id = message.request;
                if let Some(Payload::Input(payload)) = &message.payload {
                    let (received, input) = input(payload, width, height)?;
                    if received == epoch && state == 1 && debug_step_deadline.is_none() {
                        signals = input;
                    }
                    continue;
                }
                if matches!(message.payload, Some(Payload::Ping(_))) {
                    transport.send(
                        request_id,
                        Payload::Pong(pb::Pong {
                            epoch,
                            tick: runner.studio_tick_index(),
                            state,
                            ..Default::default()
                        }),
                    )?;
                    continue;
                }
                if let Some(Payload::CameraRead(payload)) = &message.payload {
                    if request_id == 0 || request_id <= last_request || !ready {
                        return Err(invalid("Invalid camera observation request"));
                    }
                    last_request = request_id;
                    let revision = runner.studio_camera_revision();
                    if camera_cache.as_ref().is_none_or(|(cached, _)| *cached != revision) {
                        camera_cache = Some(runner.studio_cameras());
                    }
                    let (revision, cameras) =
                        camera_cache.as_ref().expect("camera snapshot cached");
                    transport.send(
                        request_id,
                        Payload::CameraPage(camera_page(*revision, cameras, payload)),
                    )?;
                    continue;
                }
                if let Some(Payload::DebugRequest(payload)) = &message.payload {
                    if request_id == 0 {
                        return Err(invalid("Invalid debug request ID"));
                    }
                    let request = DebugRequest::decode(payload)?;
                    debug_client = true;
                    let response = if request_id <= last_request {
                        debug_error(epoch, "stale_request")
                    } else if !ready {
                        last_request = request_id;
                        debug_error(epoch, "not_ready")
                    } else if let DebugRequest::StepFrame { epoch: requested } = request {
                        last_request = request_id;
                        if requested != epoch {
                            debug_error(epoch, "stale_epoch")
                        } else if state != 2 || !started {
                            debug_error(epoch, "not_paused")
                        } else {
                            let accepted_epoch = epoch;
                            epoch =
                                epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                            signals = InputSignals::default();
                            state = 1;
                            runner.studio_step_frame();
                            next_tick = Instant::now();
                            debug_step_deadline = Some(Instant::now() + Duration::from_secs(5));
                            debug_accepted(accepted_epoch)
                        }
                    } else if let DebugRequest::StepSource { epoch: requested, mode } = request {
                        last_request = request_id;
                        if requested != epoch {
                            debug_error(epoch, "stale_epoch")
                        } else if state != 2 || !started {
                            debug_error(epoch, "not_paused")
                        } else if let Some((_, depth, Some(span), _)) =
                            runner.studio_debug_position()
                        {
                            if mode == 3 && depth < 2 {
                                debug_error(epoch, "no_caller")
                            } else {
                                let accepted_epoch = epoch;
                                epoch = epoch
                                    .checked_add(1)
                                    .ok_or_else(|| invalid("epoch exhausted"))?;
                                signals = InputSignals::default();
                                state = 1;
                                source_step = Some(SourceStep { mode, depth, span });
                                runner.studio_step_instruction();
                                next_tick = Instant::now();
                                debug_step_deadline = Some(Instant::now() + Duration::from_secs(5));
                                debug_accepted(accepted_epoch)
                            }
                        } else {
                            debug_error(epoch, "source_mapping_unavailable")
                        }
                    } else {
                        last_request = request_id;
                        runner.studio_debug_request(request, epoch, state)
                    };
                    transport.send(request_id, Payload::DebugResponse(response))?;
                    continue;
                }
                let command_kind = match message.payload {
                    Some(Payload::Start(_)) => START,
                    Some(Payload::Pause(_)) => PAUSE,
                    Some(Payload::Resume(_)) => RESUME,
                    Some(Payload::Stop(_)) => STOP,
                    _ => return Err(invalid("Invalid Studio control command")),
                };
                if request_id == 0 {
                    return Err(invalid("Invalid Studio control command"));
                }
                if request_id <= last_request {
                    result(
                        &transport,
                        command_kind,
                        request_id,
                        1,
                        epoch,
                        runner.studio_tick_index(),
                        "Stale or duplicate request",
                    )?;
                    continue;
                }
                last_request = request_id;
                if control_action(command_kind, state, started) == ControlAction::Stop {
                    debug_step_deadline = None;
                    source_step = None;
                    signals = InputSignals::default();
                    state = 2;
                    epoch = epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                    match runner.studio_stop(boot.disposable) {
                        Ok(()) => {
                            let terminal_deadline = Instant::now() + TERMINAL_BUDGET;
                            stop_deadline = Some(terminal_deadline);
                            result(
                                &transport,
                                STOP,
                                request_id,
                                0,
                                epoch,
                                runner.studio_tick_index(),
                                "",
                            )?;
                            let watermark = runner.studio_seal_logs();
                            transport.send_flushed_until(
                                request_id,
                                Payload::Stopped(pb::Cursor {
                                    sequence: watermark,
                                    ..Default::default()
                                }),
                                flush_deadline(terminal_deadline),
                            )?;
                            return drain_logs(
                                &mut runner,
                                &transport,
                                &session,
                                watermark,
                                epoch,
                                drain_deadline(terminal_deadline, Instant::now()),
                            );
                        }
                        Err(crate::runner::StudioStopError::Refused(error)) => {
                            result(
                                &transport,
                                STOP,
                                request_id,
                                2,
                                epoch,
                                runner.studio_tick_index(),
                                &error,
                            )?;
                            continue;
                        }
                        Err(crate::runner::StudioStopError::Failed(error)) => {
                            return Err(invalid(&error));
                        }
                    }
                }
                if !ready {
                    result(
                        &transport,
                        command_kind,
                        request_id,
                        1,
                        epoch,
                        runner.studio_tick_index(),
                        "Cartridge is not ready",
                    )?;
                    continue;
                }
                match control_action(command_kind, state, started) {
                    ControlAction::Start => {
                        started = true;
                        state = 1;
                        runner.studio_pause(false);
                        next_tick = Instant::now();
                    }
                    ControlAction::Arm => {
                        started = true;
                    }
                    ControlAction::Pause => {
                        debug_step_deadline = None;
                        source_step = None;
                        state = 2;
                        epoch += 1;
                        signals = InputSignals::default();
                        runner.studio_pause(true);
                    }
                    ControlAction::Resume => {
                        state = 1;
                        epoch += 1;
                        signals = InputSignals::default();
                        runner.studio_pause(false);
                        next_tick = Instant::now();
                    }
                    ControlAction::Noop => {}
                    _ => {
                        result(
                            &transport,
                            command_kind,
                            request_id,
                            1,
                            epoch,
                            runner.studio_tick_index(),
                            "Invalid execution state",
                        )?;
                        continue;
                    }
                }
                result(
                    &transport,
                    command_kind,
                    request_id,
                    0,
                    epoch,
                    runner.studio_tick_index(),
                    "",
                )?;
            }
            if !ready {
                if Instant::now() > boot_deadline {
                    error_kind = "watchdog";
                    return Err(invalid("Studio cartridge boot timed out"));
                }
                ready = runner.studio_boot_step(boot.disposable).map_err(|e| {
                    error_kind = "load";
                    invalid(&e)
                })?;
                if ready {
                    let digest = runner
                        .studio_program_sha256()
                        .ok_or_else(|| invalid("Studio loaded program identity unavailable"))?;
                    if digest != boot.program_sha256 {
                        return Err(invalid(
                            "Studio loaded program identity differs from prepared compilation",
                        ));
                    }
                    runner.studio_pause(true);
                    transport.send(
                        0,
                        Payload::Ready(pb::Ready {
                            width: width as u32,
                            height: height as u32,
                            fps: prometeu_hal::graphics_contract::REFRESH_HZ,
                            format: RGBA8,
                            program_sha256: digest.to_vec(),
                            structured_logs: true,
                            camera_observation: true,
                            runtime_version: format!(
                                "{}+studio-debug-typed-v1",
                                prometeu_hal::PRODUCT_VERSION
                            ),
                            ..Default::default()
                        }),
                    )?;
                }
            } else if state == 1 && Instant::now() >= next_tick {
                runner.studio_step(signals).map_err(|e| invalid(&e))?;
                if debug_client && let Some((pc, reason)) = runner.studio_debug_stop() {
                    let mut final_kind = match reason {
                        prometeu_system::DebugPauseReason::Breakpoint => Some(DEBUG_STOPPED),
                        prometeu_system::DebugPauseReason::FrameComplete => {
                            Some(DEBUG_FRAME_STOPPED)
                        }
                        prometeu_system::DebugPauseReason::InstructionComplete => None,
                    };
                    if reason == prometeu_system::DebugPauseReason::InstructionComplete {
                        match (source_step.as_ref(), runner.studio_debug_position()) {
                            (Some(step), Some((_, depth, span, breakpoint))) => {
                                if step.reached(depth, span) && !breakpoint {
                                    final_kind = Some(DEBUG_SOURCE_STOPPED);
                                } else {
                                    runner.studio_step_instruction();
                                }
                            }
                            _ => final_kind = Some(DEBUG_STEP_FAILED),
                        }
                    }
                    if let Some(kind) = final_kind {
                        debug_step_deadline = None;
                        source_step = None;
                        state = 2;
                        epoch = epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                        signals = InputSignals::default();
                        runner.studio_pause(true);
                        let bytes = pb::DebugStop {
                            epoch,
                            pc: (kind != DEBUG_STEP_FAILED).then_some(pc as u64),
                            ..Default::default()
                        };
                        let payload = match kind {
                            DEBUG_STOPPED => Payload::DebugStopped(bytes),
                            DEBUG_FRAME_STOPPED => Payload::DebugFrameStopped(bytes),
                            DEBUG_SOURCE_STOPPED => Payload::DebugSourceStopped(bytes),
                            _ => Payload::DebugStepFailed(bytes),
                        };
                        transport.send(0, payload)?;
                    }
                }
                if debug_step_deadline.is_some_and(|deadline| Instant::now() >= deadline) {
                    debug_step_deadline = None;
                    source_step = None;
                    state = 2;
                    epoch = epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                    signals = InputSignals::default();
                    runner.studio_pause(true);
                    transport.send(
                        0,
                        Payload::DebugStepFailed(pb::DebugStop { epoch, ..Default::default() }),
                    )?;
                }
                if source_step.is_some() && state == 1 {
                    next_tick = Instant::now();
                } else {
                    next_tick += slice;
                }
                if next_tick + Duration::from_millis(100) < Instant::now() {
                    next_tick = Instant::now();
                }
            }
            if Instant::now() >= next_log_read
                && service_log_read(&mut runner, &transport, &session)?
            {
                next_log_read = next_log_poll(next_log_read);
            }
            // Completion is asynchronous and can arrive after Pause stopped logical ticks.
            if ready && let Some(frame) = runner.studio_frame(last_frame) {
                last_frame = Some((frame.ownership, frame.frame_id));
                #[cfg(feature = "studio-frame-profile")]
                let times =
                    runner.studio_profile.as_ref().and_then(|profile| profile.sample(&frame));
                #[cfg(not(feature = "studio-frame-profile"))]
                let times = None;
                transport.publish(epoch, frame, times);
            }
            std::thread::sleep(Duration::from_millis(1));
        }
    })();
    if let Err(error) = &outcome {
        let terminal_deadline = stop_deadline.unwrap_or_else(|| Instant::now() + TERMINAL_BUDGET);
        eprintln!("[Studio] {error}");
        if stop_deadline.is_some() {
            // Guest cleanup already succeeded. Close the transport after the
            // STOPPED attempt rather than initiating another terminal exchange.
            return outcome;
        }
        let digest = runner.studio_program_sha256();
        let report = runner.studio_crash_report();
        let tick = runner.studio_tick_index();
        runner.studio_abort();
        if let Some(report) = report
            && digest.is_none_or(|value| value == boot.program_sha256)
        {
            let watermark = runner.studio_seal_logs();
            if let Ok(payload) =
                diagnostic::payload(&report, &boot.session, digest, tick, watermark)
                && transport
                    .send_flushed_until(
                        0,
                        Payload::Fault(pb::Bytes { value: payload, ..Default::default() }),
                        flush_deadline(terminal_deadline),
                    )
                    .is_ok()
            {
                let _ = drain_logs(
                    &mut runner,
                    &transport,
                    &session,
                    watermark,
                    epoch,
                    drain_deadline(terminal_deadline, Instant::now()),
                );
            }
        } else {
            let payload =
                diagnostic::host_payload(error_kind, &error.to_string(), &boot.session, tick);
            let _ = transport.send_flushed_until(
                0,
                Payload::Error(pb::Bytes { value: payload, ..Default::default() }),
                terminal_deadline,
            );
        }
    }
    outcome
}

fn camera_page(
    revision: u64,
    cameras: &[prometeu_system::CameraSnapshotEntry],
    request: &pb::CameraRead,
) -> pb::CameraPage {
    let stale = request.revision != 0 && request.revision != revision;
    let entries = if stale {
        Vec::new()
    } else {
        cameras
            .iter()
            .skip(request.start as usize)
            .take(8)
            .map(|camera| pb::CameraEntry {
                scene_name: camera.scene_name.clone(),
                object_name: camera.object_name.clone(),
                scene_instance: camera.scene_instance,
                priority: u32::from(camera.priority),
                registration: camera.registration,
                selected: camera.selected,
                ..Default::default()
            })
            .collect()
    };
    pb::CameraPage {
        revision,
        start: request.start,
        total: cameras.len() as u32,
        entries,
        stale,
        ..Default::default()
    }
}

fn debug_error(epoch: u64, message: &str) -> pb::DebugResponse {
    pb::DebugResponse {
        epoch,
        result: Some(pb::debug_response::Result::Error(message.to_owned())),
        ..Default::default()
    }
}
fn debug_accepted(epoch: u64) -> pb::DebugResponse {
    pb::DebugResponse {
        epoch,
        result: Some(pb::debug_response::Result::Accepted(pb::Empty::new())),
        ..Default::default()
    }
}

#[cfg(test)]
mod terminal_tests {
    use super::*;

    #[test]
    fn camera_pages_are_bounded_and_reject_stale_revisions() {
        let cameras: Vec<_> = (0..10)
            .map(|i| prometeu_system::CameraSnapshotEntry {
                scene_name: "room".into(),
                object_name: format!("camera-{i}"),
                scene_instance: 1,
                priority: 10,
                registration: i + 1,
                selected: i == 0,
            })
            .collect();
        let first = camera_page(
            7,
            &cameras,
            &pb::CameraRead { revision: 0, start: 0, ..Default::default() },
        );
        assert_eq!(first.entries.len(), 8);
        let second = camera_page(
            7,
            &cameras,
            &pb::CameraRead { revision: 7, start: 8, ..Default::default() },
        );
        assert_eq!(second.entries.len(), 2);
        let stale = camera_page(
            8,
            &cameras,
            &pb::CameraRead { revision: 7, start: 8, ..Default::default() },
        );
        assert!(stale.stale);
        assert!(stale.entries.is_empty());
    }

    #[test]
    fn synthetic_controls_cover_startup_pause_resume_and_stop() {
        assert_eq!(control_action(PAUSE, 0, false), ControlAction::Pause);
        assert_eq!(control_action(START, 2, false), ControlAction::Arm);
        assert_eq!(control_action(RESUME, 2, true), ControlAction::Resume);
        assert_eq!(control_action(PAUSE, 1, true), ControlAction::Pause);
        assert_eq!(control_action(PAUSE, 2, true), ControlAction::Noop);
        assert_eq!(control_action(RESUME, 2, false), ControlAction::Invalid);
        assert_eq!(control_action(STOP, 0, false), ControlAction::Stop);
        assert_eq!(control_action(STOP, 2, true), ControlAction::Stop);
    }

    #[test]
    fn synthetic_input_validates_bits_and_touch_bounds() {
        let mut sample =
            pb::Input { epoch: 7, buttons: 0x1001, touch_x: 3, touch_y: 4, ..Default::default() };
        let (epoch, signals) = input(&sample, 10, 10).unwrap();
        assert_eq!(epoch, 7);
        assert!(signals.up_signal && signals.f_signal);
        sample.touch_x = 10;
        assert!(input(&sample, 10, 10).is_err());
        sample.buttons = 0x2000;
        assert!(input(&sample, 10, 10).is_err());
    }

    #[test]
    fn source_steps_respect_call_depth_and_ignore_unmapped_positions() {
        let start = (1, 10, 20);
        let deeper = (1, 30, 40);
        let enter = SourceStep { mode: 1, depth: 2, span: start };
        let over = SourceStep { mode: 2, depth: 2, span: start };
        let out = SourceStep { mode: 3, depth: 2, span: start };
        assert!(!enter.reached(3, None));
        assert!(enter.reached(3, Some(deeper)));
        assert!(!over.reached(3, Some(deeper)));
        assert!(over.reached(2, Some(deeper)));
        assert!(!out.reached(2, Some(deeper)));
        assert!(out.reached(1, Some(start)));
    }

    #[test]
    fn drain_is_capped_by_the_original_deadline_after_late_flush() {
        let started = Instant::now();
        let terminal = started + TERMINAL_BUDGET;
        assert_eq!(flush_deadline(terminal), started + Duration::from_millis(1500));
        assert_eq!(drain_deadline(terminal, started), started + LOG_DRAIN_BUDGET);
        assert_eq!(drain_deadline(terminal, terminal - Duration::from_millis(5)), terminal);
    }
}
