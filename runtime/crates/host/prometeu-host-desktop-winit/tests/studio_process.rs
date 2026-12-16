//! Real process qualification: no window, slow consumer, pause and broken IPC.
use prometeu_host_desktop_winit::studio::wire::*;
use prometeu_test_support::log_workload::LogCartridge;
use sha2::{Digest, Sha256};
use std::io::{self, BufRead, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::process::{Child, Command, ExitStatus, Stdio};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

struct Session {
    child: Child,
    control: Reader<TcpStream>,
    writer: Writer<TcpStream>,
    video: Reader<TcpStream>,
    control_socket: TcpStream,
    video_socket: TcpStream,
    logs: Arc<Mutex<Vec<String>>>,
}
impl Session {
    fn start() -> Self {
        let cart = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../test-cartridges/dummy-boy");
        Self::start_for(&cart)
    }

    fn start_for(cart: &std::path::Path) -> Self {
        Self::start_for_profile(cart, false, false)
    }

    fn start_for_profile(cart: &std::path::Path, profile: bool, audio: bool) -> Self {
        let control = TcpListener::bind("127.0.0.1:0").unwrap();
        let video = TcpListener::bind("127.0.0.1:0").unwrap();
        let program_sha256: [u8; 32] =
            Sha256::digest(std::fs::read(cart.join("program.pbx")).unwrap()).into();
        let child = Command::new(env!("CARGO_BIN_EXE_prometeu-host-desktop-winit"))
            .env("PROMETEU_STUDIO_FRAME_PROFILE", if profile { "1" } else { "0" })
            .env("PROMETEU_STUDIO_AUDIO_PROFILE", if audio { "1" } else { "0" })
            .args(["--studio", "--run"])
            .arg(cart)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let logs = Arc::new(Mutex::new(Vec::new()));
        let mut session_child = child;
        for stream in [
            Box::new(session_child.stdout.take().unwrap()) as Box<dyn io::Read + Send>,
            Box::new(session_child.stderr.take().unwrap()) as Box<dyn io::Read + Send>,
        ] {
            let log = logs.clone();
            std::thread::spawn(move || {
                for line in io::BufReader::new(stream).lines().map_while(Result::ok) {
                    let mut lines = log.lock().unwrap();
                    if lines.len() == 200 {
                        lines.remove(0);
                    }
                    lines.push(line);
                }
            });
        }
        let mut p = vec![3; 16];
        p.extend_from_slice(&[7; 32]);
        p.extend_from_slice(&control.local_addr().unwrap().port().to_le_bytes());
        p.extend_from_slice(&video.local_addr().unwrap().port().to_le_bytes());
        p.push(1);
        p.extend_from_slice(&program_sha256);
        Writer::new(session_child.stdin.take().unwrap()).send(BOOTSTRAP, 0, &p).unwrap();
        fn accept(listener: TcpListener) -> TcpStream {
            listener.set_nonblocking(true).unwrap();
            let deadline = Instant::now() + Duration::from_secs(10);
            loop {
                match listener.accept() {
                    Ok((s, _)) => {
                        s.set_nonblocking(false).unwrap();
                        s.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
                        return s;
                    }
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                        assert!(Instant::now() < deadline, "child did not connect");
                        std::thread::sleep(Duration::from_millis(5));
                    }
                    Err(e) => panic!("accept: {e}"),
                }
            }
        }
        let control = accept(control);
        let video = accept(video);
        let mut c = Reader::new(control.try_clone().unwrap());
        let mut v = Reader::new(video.try_clone().unwrap());
        for (message, role) in [(c.receive().unwrap(), 1), (v.receive().unwrap(), 2)] {
            assert_eq!(message.header.kind, HELLO);
            assert_eq!(&message.payload[..16], &[3; 16]);
            assert_eq!(&message.payload[16..48], &[7; 32]);
            assert_eq!(message.payload[48], role);
        }
        let control_socket = control.try_clone().unwrap();
        let mut session = Self {
            child: session_child,
            control: c,
            writer: Writer::new(control),
            video: v,
            control_socket,
            video_socket: video,
            logs,
        };
        let ready = session.control.receive().unwrap();
        assert_eq!(ready.header.kind, READY, "{:?}", session.logs.lock().unwrap());
        assert!(ready.payload.len() > 49);
        assert_eq!(ready.payload[48], 1);
        assert_eq!(u32::from_le_bytes(ready.payload[..4].try_into().unwrap()), 640);
        assert_eq!(&ready.payload[16..48], &program_sha256);
        session
    }
    fn command(&mut self, kind: u16, request: u64) -> Message {
        self.writer.send(kind, request, &[]).unwrap();
        let r = self.control.receive().unwrap();
        assert_eq!(r.header.kind, RESULT, "{:?}", self.logs.lock().unwrap());
        assert_eq!(r.header.request, request);
        assert_eq!(u16::from_le_bytes(r.payload[2..4].try_into().unwrap()), 0, "{:?}", r.payload);
        r
    }
    fn ping(&mut self) -> (u64, u64, u32) {
        self.writer.send(PING, 0, &[]).unwrap();
        let m = self.control.receive().unwrap();
        assert_eq!(m.header.kind, PONG);
        (
            u64::from_le_bytes(m.payload[..8].try_into().unwrap()),
            u64::from_le_bytes(m.payload[8..16].try_into().unwrap()),
            u32::from_le_bytes(m.payload[16..20].try_into().unwrap()),
        )
    }
    fn log_page(&mut self, request: u64, cursor: Option<u64>) -> serde_json::Value {
        self.writer.send(LOG_READ, request, &encode_log_cursor(cursor)).unwrap();
        let reply = self.control.receive().unwrap();
        assert_eq!(reply.header.kind, LOG_PAGE);
        assert_eq!(reply.header.request, request);
        assert!(reply.payload.len() + HEADER_BYTES <= LOG_PAGE_LIMIT);
        serde_json::from_slice(&reply.payload).unwrap()
    }
    fn frame(&mut self) -> Message {
        let m = self
            .video
            .receive()
            .unwrap_or_else(|e| panic!("video: {e}; logs: {:?}", self.logs.lock().unwrap()));
        assert_eq!(m.header.kind, FRAME);
        assert_eq!(frame_timing_trailer(&m).len(), 0);
        m
    }
    fn ack(&mut self, frame: &Message) {
        self.writer.send(FRAME_RECEIVED, 0, &frame.payload[16..32]).unwrap();
    }
    fn exit(&mut self) -> ExitStatus {
        let deadline = Instant::now() + Duration::from_secs(4);
        loop {
            if let Some(status) = self.child.try_wait().unwrap() {
                return status;
            }
            assert!(
                Instant::now() < deadline,
                "runtime did not exit: {:?}",
                self.logs.lock().unwrap()
            );
            std::thread::sleep(Duration::from_millis(10));
        }
    }
}
impl Drop for Session {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn frame_timing_trailer(frame: &Message) -> &[u8] {
    let trailer = &frame.payload[FRAME_METADATA_BYTES + 640 * 360 * 4..];
    assert!(trailer.len() >= 64);
    let (timing, metrics) = trailer.split_at(trailer.len() - 64);
    assert_eq!(&metrics[..8], b"SPRMET01");
    let values: Vec<_> =
        metrics[8..].as_chunks::<8>().0.iter().copied().map(u64::from_le_bytes).collect();
    assert_eq!(values[0], values[1] + values[2] + values[3] + values[4]);
    assert_eq!(values[4], values[5] + values[6]);
    timing
}

#[test]
fn frame_timing_opt_in_matches_the_compiled_host_and_video_credit() {
    let cart =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../test-cartridges/dummy-boy");
    let mut s = Session::start_for_profile(&cart, true, false);
    s.command(START, 1);
    for _ in 0..3 {
        let frame = s.video.receive().unwrap();
        assert_eq!(frame.header.kind, FRAME);
        if cfg!(feature = "studio-frame-profile") {
            let trailer = frame_timing_trailer(&frame);
            assert_eq!(trailer.len(), 24);
            let ns: Vec<_> =
                trailer.as_chunks::<8>().0.iter().copied().map(u64::from_le_bytes).collect();
            assert!(ns[1] > 0 && ns[2] > 0 && ns[0] >= ns[1] + ns[2], "{ns:?}");
        } else {
            assert!(frame_timing_trailer(&frame).is_empty());
        }
        s.ack(&frame);
    }
    s.command(STOP, 2);
    assert_eq!(s.control.receive().unwrap().header.kind, STOPPED);
    assert!(s.exit().success());
}

#[test]
fn audio_timing_opt_in_preserves_frames_with_or_without_a_device() {
    let cart = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../../test-cartridges/stress-console");
    let mut s = Session::start_for_profile(&cart, true, true);
    s.command(START, 1);
    for _ in 0..3 {
        let frame = s.video.receive().unwrap();
        assert_eq!(frame.header.kind, FRAME);
        let trailer = frame_timing_trailer(&frame);
        if cfg!(feature = "studio-frame-profile") {
            assert!(matches!(trailer.len(), 24 | 56));
            if trailer.len() == 56 {
                let ns: Vec<_> =
                    trailer.as_chunks::<8>().0.iter().copied().map(u64::from_le_bytes).collect();
                assert!(ns[3] <= ns[0] && ns[5] > 0);
            }
        } else {
            assert!(trailer.is_empty());
        }
        s.ack(&frame);
    }
    s.command(STOP, 2);
    assert_eq!(s.control.receive().unwrap().header.kind, STOPPED);
    assert!(s.exit().success());
}

#[test]
fn slow_video_does_not_stop_ticks_and_pause_resumes_same_process() {
    let mut s = Session::start();
    let pid = s.child.id();
    s.command(START, 1);
    let first = s.frame();
    let initial = s.ping();
    std::thread::sleep(Duration::from_millis(150));
    let later = s.ping();
    assert!(later.1 > initial.1);
    // No credit was returned while the runtime kept publishing. The next frame skips old presentations.
    s.ack(&first);
    let recent = s.frame();
    assert!(
        u64::from_le_bytes(recent.payload[24..32].try_into().unwrap())
            > u64::from_le_bytes(first.payload[24..32].try_into().unwrap()) + 1
    );
    s.command(PAUSE, 2);
    let paused = s.ping();
    assert_eq!(paused.2, 2);
    std::thread::sleep(Duration::from_millis(80));
    assert_eq!(s.ping().1, paused.1);
    s.command(RESUME, 3);
    std::thread::sleep(Duration::from_millis(60));
    assert!(s.ping().1 > paused.1);
    assert_eq!(s.child.id(), pid);
    s.command(STOP, 4);
    assert_eq!(s.control.receive().unwrap().header.kind, STOPPED);
    assert!(s.exit().success());
}

#[test]
fn paused_reads_preserve_cursor_and_stop_seals_a_nondestructive_tail() {
    let mut s = Session::start();
    s.command(START, 1);
    s.command(PAUSE, 2);
    let paused = s.ping();
    let startup = s.log_page(3, None);
    assert_eq!(startup["sessionId"], "03".repeat(16));
    let events = startup["events"].as_array().unwrap();
    assert!(!events.is_empty());
    assert_eq!(events[0]["sequence"], 0);
    assert!(events.iter().any(|event| event["name"] == "pos.cartridge.loading"));
    assert_eq!(startup, s.log_page(4, None));
    assert_eq!(s.ping(), paused);

    s.command(STOP, 5);
    let stop = s.control.receive().unwrap();
    assert_eq!(stop.header.kind, STOPPED);
    let watermark = decode_log_cursor(&stop.payload).unwrap();
    let tail = s.log_page(6, startup["nextAfterSequence"].as_u64());
    assert_eq!(tail["newestSequence"].as_u64(), watermark);
    let cursor = tail["nextAfterSequence"].as_u64();
    assert_eq!(cursor, watermark);
    let mut drained = encode_log_cursor(cursor).to_vec();
    drained.push(0);
    s.writer.send(LOG_DRAINED, 7, &drained).unwrap();
    assert!(s.exit().success());
}

#[test]
fn invalid_stop_drain_closes_without_a_second_terminal_message() {
    let mut s = Session::start();
    s.command(STOP, 1);
    let stopped = s.control.receive().unwrap();
    assert_eq!(stopped.header.kind, STOPPED);
    s.writer.send(LOG_DRAINED, 2, &[]).unwrap();
    assert_eq!(s.control.receive().unwrap_err().kind(), io::ErrorKind::UnexpectedEof);
    assert!(!s.exit().success());
}

#[test]
fn vm_fault_publishes_sealed_log_watermark_and_allows_drain() {
    let cart = LogCartridge::new(true);
    let mut s = Session::start_for(cart.path());
    s.command(START, 1);
    let fault = s.control.receive().unwrap();
    assert_eq!(fault.header.kind, FAULT);
    let diagnostic: serde_json::Value = serde_json::from_slice(&fault.payload).unwrap();
    let watermark = diagnostic["finalLogSequence"].as_u64().unwrap();
    let page = s.log_page(2, None);
    assert_eq!(page["newestSequence"], watermark);
    assert_eq!(page["nextAfterSequence"], watermark);
    let events = page["events"].as_array().unwrap();
    assert!(events.iter().any(|event| event["name"] == "qualification.sample"));
    assert!(events.iter().any(|event| event["name"] == "vm.fault"));
    let mut drained = encode_log_cursor(Some(watermark)).to_vec();
    drained.push(0);
    s.writer.send(LOG_DRAINED, 3, &drained).unwrap();
    assert!(!s.exit().success());
}

#[test]
#[ignore = "release logging transport qualification workload; reports measurements"]
fn structured_logging_play_qualification() {
    let cart = LogCartridge::new(false);
    let mut s = Session::start_for(cart.path());
    let start = Instant::now();
    s.command(START, 1);
    let mut request = 2;
    let mut cursor = None;
    let mut delays = Vec::new();
    let mut late_delays = Vec::new();
    let mut max_backlog = 0;
    let sample_seconds = std::env::var("PROMETEU_LOG_PLAY_SAMPLE_SECS")
        .ok()
        .map_or(3, |seconds| seconds.parse::<u64>().expect("valid sample duration"));
    assert!((1..=60).contains(&sample_seconds));
    let warmup = Duration::from_secs(1);
    let sample = Duration::from_secs(sample_seconds);
    let mut first_app_timestamp = None;
    let mut next_poll = start;
    while start.elapsed() < warmup + sample {
        let page = s.log_page(request, cursor);
        request += 1;
        assert_eq!(page["gap"], false);
        cursor = page["nextAfterSequence"].as_u64();
        let elapsed = start.elapsed();
        let elapsed_ms = elapsed.as_millis() as u64;
        if elapsed >= warmup
            && let (Some(newest), Some(after)) = (page["newestSequence"].as_u64(), cursor)
        {
            max_backlog = max_backlog.max(newest - after);
        }
        for event in page["events"].as_array().unwrap() {
            if event["source"] == "app" {
                let timestamp = event["timestampMs"].as_u64().unwrap();
                // The first game event runs only after START. Anchoring its
                // clock to the command send conservatively bounds wire delay.
                let first = *first_app_timestamp.get_or_insert(timestamp);
                if elapsed >= warmup {
                    let delay = elapsed_ms.saturating_sub(timestamp - first) + 1;
                    delays.push(delay);
                    if elapsed >= warmup + sample / 2 {
                        late_delays.push(delay);
                    }
                }
            }
        }
        next_poll += Duration::from_millis(50);
        let now = Instant::now();
        if next_poll <= now {
            next_poll = now + Duration::from_millis(50);
        }
        std::thread::sleep(next_poll.saturating_duration_since(now));
    }
    let p95 = |data: &mut [u64]| {
        data.sort_unstable();
        data[(95 * data.len()).div_ceil(100) - 1]
    };
    let delivery_p95 = p95(&mut delays);
    let late_p95 = p95(&mut late_delays);

    // Keep an unread page on the control connection while the guest continues to emit.
    let before = s.ping().1;
    s.writer.send(LOG_READ, request, &encode_log_cursor(cursor)).unwrap();
    std::thread::sleep(Duration::from_secs(1));
    let delayed = s.control.receive().unwrap();
    assert_eq!(delayed.header.kind, LOG_PAGE);
    assert_eq!(delayed.header.request, request);
    let delayed: serde_json::Value = serde_json::from_slice(&delayed.payload).unwrap();
    let mut cursor = delayed["nextAfterSequence"].as_u64();
    let after = s.ping().1;
    assert!(after > before);
    s.command(PAUSE, request + 1);
    let paused = s.ping().1;
    let mut recovered = 0;
    for id in request + 2..request + 50 {
        let page = s.log_page(id, cursor);
        assert_eq!(page["gap"], false);
        recovered += page["events"].as_array().unwrap().len();
        cursor = page["nextAfterSequence"].as_u64();
        if cursor == page["newestSequence"].as_u64() {
            break;
        }
    }
    assert_eq!(paused, s.ping().1);
    s.command(STOP, request + 50);
    let stop = s.control.receive().unwrap();
    assert_eq!(stop.header.kind, STOPPED);
    let watermark = decode_log_cursor(&stop.payload).unwrap();
    let tail = s.log_page(request + 51, cursor);
    assert_eq!(tail["nextAfterSequence"].as_u64(), watermark);
    let mut drained = encode_log_cursor(watermark).to_vec();
    drained.push(0);
    s.writer.send(LOG_DRAINED, request + 52, &drained).unwrap();
    assert!(s.exit().success());
    eprintln!(
        "logging_play_qualification packet_bytes={} sample_seconds={} samples={} delivery_start_anchored_p95_upper_ms={} late_p95_upper_ms={} max_backlog={} stalled_tick_delta={} recovered_records={}",
        LogCartridge::packet_bytes(),
        sample_seconds,
        delays.len(),
        delivery_p95,
        late_p95,
        max_backlog,
        after - before,
        recovered,
    );
}

#[test]
fn broken_video_ends_runtime_even_when_paused() {
    let mut s = Session::start();
    s.command(START, 1);
    s.command(PAUSE, 2);
    s.video_socket.shutdown(Shutdown::Both).unwrap();
    assert!(!s.exit().success());
}

#[test]
fn startup_focus_loss_arms_game_without_advancing_until_manual_resume() {
    let mut s = Session::start();
    let initial = s.ping().1;
    s.command(PAUSE, 1);
    s.command(START, 2);
    std::thread::sleep(Duration::from_millis(50));
    let paused = s.ping();
    assert_eq!(paused.1, initial);
    assert_eq!(paused.2, 2);
    s.command(RESUME, 3);
    let _ = s.frame();
    assert!(s.ping().1 > initial);
    s.command(STOP, 4);
    assert_eq!(s.control.receive().unwrap().header.kind, STOPPED);
    assert!(s.exit().success());
}

#[test]
fn truncated_control_ends_only_its_owned_runtime() {
    let mut s = Session::start();
    s.command(START, 1);
    s.control_socket.write_all(b"PST").unwrap();
    s.control_socket.shutdown(Shutdown::Write).unwrap();
    assert!(!s.exit().success());
}
