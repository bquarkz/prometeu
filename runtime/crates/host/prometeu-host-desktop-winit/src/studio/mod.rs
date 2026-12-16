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
use wire::*;

fn number64(p: &[u8]) -> u64 {
    u64::from_le_bytes(p.try_into().unwrap())
}
fn result(
    transport: &Transport,
    command: u16,
    request: u64,
    status: u16,
    epoch: u64,
    tick: u64,
    text: &str,
) -> io::Result<()> {
    let mut p = Vec::with_capacity(20 + text.len());
    p.extend_from_slice(&command.to_le_bytes());
    p.extend_from_slice(&status.to_le_bytes());
    p.extend_from_slice(&epoch.to_le_bytes());
    p.extend_from_slice(&tick.to_le_bytes());
    p.extend_from_slice(text.as_bytes());
    transport.send(RESULT, request, p)
}
fn input(p: &[u8], width: usize, height: usize) -> io::Result<(u64, InputSignals)> {
    if p.len() != 20 {
        return Err(invalid("Invalid Studio input length"));
    }
    let mask = u16::from_le_bytes(p[8..10].try_into().unwrap());
    if mask & !0x1fff != 0 || p[10..12] != [0, 0] {
        return Err(invalid("Invalid Studio input bits"));
    }
    let x = i32::from_le_bytes(p[12..16].try_into().unwrap());
    let y = i32::from_le_bytes(p[16..20].try_into().unwrap());
    if mask & 0x1000 != 0 && (x < 0 || y < 0 || x as usize >= width || y as usize >= height) {
        return Err(invalid("Studio touch outside display"));
    }
    let bit = |n: u16| mask & (1u16 << n) != 0;
    Ok((
        number64(&p[..8]),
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
        .studio_log_page(session, decode_log_cursor(&message.payload)?)
        .ok_or_else(|| invalid("Studio log cursor exceeds native stream"))?;
    let payload = serde_json::to_vec(&page).map_err(io::Error::other)?;
    transport.reply_log(message.header.request, payload);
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
            if message.header.kind == LOG_DRAINED {
                if message.header.request == 0 || message.payload.len() != 10 {
                    return Err(invalid("Invalid Studio drain acknowledgement"));
                }
                let cursor = decode_log_cursor(&message.payload[..9])?;
                let outcome = message.payload[9];
                if cursor > watermark || outcome > 2 || (outcome == 0 && cursor != watermark) {
                    return Err(invalid("Inconsistent Studio drain acknowledgement"));
                }
                return Ok(());
            }
            if message.header.kind == PING && message.payload.is_empty() {
                let mut payload = Vec::with_capacity(20);
                payload.extend_from_slice(&epoch.to_le_bytes());
                payload.extend_from_slice(&runner.studio_tick_index().to_le_bytes());
                payload.extend_from_slice(&2u32.to_le_bytes());
                transport.send(PONG, message.header.request, payload)?;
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
                let h = message.header;
                if h.kind == INPUT {
                    let (received, input) = input(&message.payload, width, height)?;
                    if received == epoch && state == 1 && debug_step_deadline.is_none() {
                        signals = input;
                    }
                    continue;
                }
                if h.kind == PING {
                    if !message.payload.is_empty() {
                        return Err(invalid("Invalid PING payload"));
                    }
                    let mut p = Vec::with_capacity(20);
                    p.extend_from_slice(&epoch.to_le_bytes());
                    p.extend_from_slice(&runner.studio_tick_index().to_le_bytes());
                    p.extend_from_slice(&state.to_le_bytes());
                    transport.send(PONG, h.request, p)?;
                    continue;
                }
                if h.kind == DEBUG_REQUEST {
                    if h.request == 0 {
                        return Err(invalid("Invalid debug request ID"));
                    }
                    let request = DebugRequest::decode(&message.payload)?;
                    debug_client = true;
                    let response = if h.request <= last_request {
                        serde_json::json!({"epoch":epoch,"error":"stale_request"})
                    } else if !ready {
                        last_request = h.request;
                        serde_json::json!({"epoch":epoch,"error":"not_ready"})
                    } else if let DebugRequest::StepFrame { epoch: requested } = request {
                        last_request = h.request;
                        if requested != epoch {
                            serde_json::json!({"epoch":epoch,"error":"stale_epoch"})
                        } else if state != 2 || !started {
                            serde_json::json!({"epoch":epoch,"error":"not_paused"})
                        } else {
                            let accepted_epoch = epoch;
                            epoch =
                                epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                            signals = InputSignals::default();
                            state = 1;
                            runner.studio_step_frame();
                            next_tick = Instant::now();
                            debug_step_deadline = Some(Instant::now() + Duration::from_secs(5));
                            serde_json::json!({"epoch":accepted_epoch,"accepted":true})
                        }
                    } else if let DebugRequest::StepSource { epoch: requested, mode } = request {
                        last_request = h.request;
                        if requested != epoch {
                            serde_json::json!({"epoch":epoch,"error":"stale_epoch"})
                        } else if state != 2 || !started {
                            serde_json::json!({"epoch":epoch,"error":"not_paused"})
                        } else if let Some((_, depth, Some(span), _)) =
                            runner.studio_debug_position()
                        {
                            if mode == 3 && depth < 2 {
                                serde_json::json!({"epoch":epoch,"error":"no_caller"})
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
                                serde_json::json!({"epoch":accepted_epoch,"accepted":true})
                            }
                        } else {
                            serde_json::json!({"epoch":epoch,"error":"source_mapping_unavailable"})
                        }
                    } else {
                        last_request = h.request;
                        runner.studio_debug_request(request, epoch, state)
                    };
                    let payload = serde_json::to_vec(&response).map_err(io::Error::other)?;
                    if payload.len() > CONTROL_LIMIT {
                        return Err(invalid("Debug response exceeds control limit"));
                    }
                    transport.send(DEBUG_RESPONSE, h.request, payload)?;
                    continue;
                }
                if !matches!(h.kind, START | PAUSE | RESUME | STOP)
                    || !message.payload.is_empty()
                    || h.request == 0
                {
                    return Err(invalid("Invalid Studio control command"));
                }
                if h.request <= last_request {
                    result(
                        &transport,
                        h.kind,
                        h.request,
                        1,
                        epoch,
                        runner.studio_tick_index(),
                        "Stale or duplicate request",
                    )?;
                    continue;
                }
                last_request = h.request;
                if h.kind == STOP {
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
                                h.request,
                                0,
                                epoch,
                                runner.studio_tick_index(),
                                "",
                            )?;
                            let watermark = runner.studio_seal_logs();
                            transport.send_flushed_until(
                                STOPPED,
                                h.request,
                                encode_log_cursor(watermark).to_vec(),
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
                                h.request,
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
                        h.kind,
                        h.request,
                        1,
                        epoch,
                        runner.studio_tick_index(),
                        "Cartridge is not ready",
                    )?;
                    continue;
                }
                match h.kind {
                    START if state == 0 => {
                        started = true;
                        state = 1;
                        runner.studio_pause(false);
                        next_tick = Instant::now();
                    }
                    START if state == 2 && !started => {
                        started = true;
                    }
                    PAUSE if state == 1 || state == 0 => {
                        debug_step_deadline = None;
                        source_step = None;
                        state = 2;
                        epoch += 1;
                        signals = InputSignals::default();
                        runner.studio_pause(true);
                    }
                    RESUME if state == 2 && started => {
                        state = 1;
                        epoch += 1;
                        signals = InputSignals::default();
                        runner.studio_pause(false);
                        next_tick = Instant::now();
                    }
                    PAUSE if state == 2 => {}
                    RESUME if state == 1 => {}
                    _ => {
                        result(
                            &transport,
                            h.kind,
                            h.request,
                            1,
                            epoch,
                            runner.studio_tick_index(),
                            "Invalid execution state",
                        )?;
                        continue;
                    }
                }
                result(&transport, h.kind, h.request, 0, epoch, runner.studio_tick_index(), "")?;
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
                    let mut p = Vec::new();
                    for n in [
                        width as u32,
                        height as u32,
                        prometeu_hal::graphics_contract::REFRESH_HZ,
                        RGBA8,
                    ] {
                        p.extend_from_slice(&n.to_le_bytes());
                    }
                    p.extend_from_slice(&digest);
                    p.push(1);
                    p.extend_from_slice(prometeu_hal::PRODUCT_VERSION.as_bytes());
                    p.extend_from_slice(b"+studio-debug-write-v1+studio-debug-wire-v1");
                    transport.send(READY, 0, p)?;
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
                        let mut payload = Vec::with_capacity(16);
                        payload.extend_from_slice(&epoch.to_le_bytes());
                        if kind != DEBUG_STEP_FAILED {
                            payload.extend_from_slice(&(pc as u64).to_le_bytes());
                        }
                        transport.send(kind, 0, payload)?;
                    }
                }
                if debug_step_deadline.is_some_and(|deadline| Instant::now() >= deadline) {
                    debug_step_deadline = None;
                    source_step = None;
                    state = 2;
                    epoch = epoch.checked_add(1).ok_or_else(|| invalid("epoch exhausted"))?;
                    signals = InputSignals::default();
                    runner.studio_pause(true);
                    transport.send(DEBUG_STEP_FAILED, 0, epoch.to_le_bytes().to_vec())?;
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
                    .send_flushed_until(FAULT, 0, payload, flush_deadline(terminal_deadline))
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
            let _ = transport.send_flushed_until(ERROR, 0, payload, terminal_deadline);
        }
    }
    outcome
}

#[cfg(test)]
mod terminal_tests {
    use super::*;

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
