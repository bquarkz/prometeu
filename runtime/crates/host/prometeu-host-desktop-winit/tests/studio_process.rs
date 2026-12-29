//! Real process qualification: no window, slow consumer, pause and broken IPC.
use prometeu_host_desktop_winit::studio::wire::pb::{self, envelope::Payload};
use prometeu_host_desktop_winit::studio::wire::*;
use prometeu_test_support::camera_workload::CameraCartridge;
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
        let p = pb::Bootstrap {
            session: vec![3; 16],
            token: vec![7; 32],
            control_port: control.local_addr().unwrap().port().into(),
            video_port: video.local_addr().unwrap().port().into(),
            disposable: true,
            program_sha256: program_sha256.to_vec(),
            ..Default::default()
        };
        Writer::new(session_child.stdin.take().unwrap()).send(0, Payload::Bootstrap(p)).unwrap();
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
            let Some(Payload::Hello(hello)) = message.payload else { panic!("expected hello") };
            assert_eq!(hello.session, [3; 16]);
            assert_eq!(hello.token, [7; 32]);
            assert_eq!(hello.role, role);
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
        let Some(Payload::Ready(ready)) = ready.payload else {
            panic!("expected ready: {:?}", session.logs.lock().unwrap())
        };
        assert!(ready.structured_logs);
        assert!(ready.camera_observation);
        assert_eq!(ready.width, 640);
        assert_eq!(ready.program_sha256, program_sha256);
        session
    }
    fn command(&mut self, kind: u16, request: u64) {
        let payload = match kind {
            START => Payload::Start(pb::Empty::new()),
            PAUSE => Payload::Pause(pb::Empty::new()),
            RESUME => Payload::Resume(pb::Empty::new()),
            STOP => Payload::Stop(pb::Empty::new()),
            _ => panic!("invalid command"),
        };
        self.writer.send(request, payload).unwrap();
        let r = self.control.receive().unwrap();
        assert_eq!(r.request, request);
        let Some(Payload::Result(result)) = r.payload else {
            panic!("expected result: {:?}", self.logs.lock().unwrap())
        };
        assert_eq!(result.status, 0, "{result:?}");
    }
    fn ping(&mut self) -> (u64, u64, u32) {
        self.writer.send(0, Payload::Ping(pb::Empty::new())).unwrap();
        let m = self.control.receive().unwrap();
        let Some(Payload::Pong(pong)) = m.payload else { panic!("expected pong") };
        (pong.epoch, pong.tick, pong.state)
    }
    fn log_page(&mut self, request: u64, cursor: Option<u64>) -> serde_json::Value {
        self.writer
            .send(request, Payload::LogRead(pb::Cursor { sequence: cursor, ..Default::default() }))
            .unwrap();
        let reply = self.control.receive().unwrap();
        assert_eq!(reply.request, request);
        let Some(Payload::LogPage(page)) = reply.payload else { panic!("expected log page") };
        serde_json::from_slice(&page.value).unwrap()
    }
    fn frame(&mut self) -> pb::Frame {
        let m = self
            .video
            .receive()
            .unwrap_or_else(|e| panic!("video: {e}; logs: {:?}", self.logs.lock().unwrap()));
        let Some(Payload::Frame(frame)) = m.payload else { panic!("expected frame") };
        assert!(frame.graphics.is_none());
        frame
    }
    fn ack(&mut self, frame: &pb::Frame) {
        self.writer
            .send(
                0,
                Payload::FrameReceived(pb::FrameReceived {
                    epoch: frame.epoch,
                    frame_id: frame.frame_id,
                    ..Default::default()
                }),
            )
            .unwrap();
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

#[test]
fn camera_observation_reports_an_empty_queue_from_the_live_host() {
    let mut session = Session::start();
    session.command(START, 1);
    session.writer.send(2, Payload::CameraRead(pb::CameraRead::new())).unwrap();
    let response = session.control.receive().unwrap();
    assert_eq!(response.request, 2);
    let Some(Payload::CameraPage(page)) = response.payload else { panic!("expected camera page") };
    assert_ne!(page.revision, 0);
    assert_eq!(page.total, 0);
    assert!(page.entries.is_empty());
    session.command(STOP, 3);
    assert!(matches!(session.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
    assert!(session.exit().success());
}

#[test]
fn camera_observation_reads_a_live_virtual_camera() {
    let cart = CameraCartridge::new();
    let mut session = Session::start_for(cart.path());
    session.command(START, 1);
    let frame = session.frame();
    session.ack(&frame);
    session.writer.send(2, Payload::CameraRead(pb::CameraRead::new())).unwrap();
    let response = session.control.receive().unwrap();
    let Some(Payload::CameraPage(page)) = response.payload else { panic!("expected camera page") };
    assert_eq!(page.total, 1);
    assert_eq!(page.entries[0].scene_name, "Room");
    assert_eq!(page.entries[0].object_name, "Follow");
    assert_eq!(page.entries[0].priority, 42);
    assert!(page.entries[0].selected);
    session.command(STOP, 3);
    assert!(matches!(session.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
    assert!(session.exit().success());
}

#[test]
#[ignore = "requires PROMETEU_CAMERA_PBX from the generated Camera2D Scene fixture"]
fn camera_observation_reads_compiled_scene_camera() {
    let path = std::env::var_os("PROMETEU_CAMERA_PBX").expect("PROMETEU_CAMERA_PBX");
    let cart = CameraCartridge::from_pbx(std::path::Path::new(&path));
    let mut session = Session::start_for(cart.path());
    session.command(START, 1);
    let mut found = false;
    for request in 2..40 {
        let frame = session.frame();
        session.ack(&frame);
        session.writer.send(request, Payload::CameraRead(pb::CameraRead::new())).unwrap();
        let response = session.control.receive().unwrap();
        let Some(Payload::CameraPage(page)) = response.payload else {
            panic!("expected camera page: {:?}", session.logs.lock().unwrap())
        };
        if page.total == 2 {
            assert_eq!(page.entries[0].scene_name, "Camera test");
            assert_eq!(page.entries[0].object_name, "Camera");
            assert_eq!(page.entries[0].priority, 50);
            assert!(page.entries[0].selected);
            assert_eq!(page.entries[1].object_name, "Backup");
            assert_eq!(page.entries[1].scene_name, "Backup scene");
            assert_eq!(page.entries[1].priority, 20);
            assert!(!page.entries[1].selected);
            found = true;
            break;
        }
    }
    assert!(found, "no active camera: {:?}", session.logs.lock().unwrap());
}

#[test]
#[ignore = "requires PROMETEU_CAMERA_PBX from the generated Camera2D Scene fixture"]
fn compiled_scene_priority_changes_are_visible_during_play() {
    let path = std::env::var_os("PROMETEU_CAMERA_PBX").expect("PROMETEU_CAMERA_PBX");
    let cart = CameraCartridge::from_pbx(std::path::Path::new(&path));
    let mut session = Session::start_for(cart.path());
    session.command(START, 1);
    let mut seen_backup = false;
    let mut seen_restore = false;
    for request in 2..160 {
        let frame = session.frame();
        session.ack(&frame);
        session.writer.send(request, Payload::CameraRead(pb::CameraRead::new())).unwrap();
        let response = session.control.receive().unwrap();
        let Some(Payload::CameraPage(page)) = response.payload else {
            panic!("expected camera page: {:?}", session.logs.lock().unwrap())
        };
        if let Some(selected) = page.entries.iter().find(|camera| camera.selected) {
            if selected.object_name == "Backup" {
                seen_backup = true;
            }
            if seen_backup && selected.object_name == "Camera" {
                seen_restore = true;
                break;
            }
        }
    }
    assert!(
        seen_backup && seen_restore,
        "camera priority transition missing: {:?}",
        session.logs.lock().unwrap()
    );
}

#[test]
#[ignore = "requires PROMETEU_CAMERA_PBX from the generated Camera2D Scene fixture"]
fn compiled_scene_removes_camera_when_parent_becomes_inactive() {
    let path = std::env::var_os("PROMETEU_CAMERA_PBX").expect("PROMETEU_CAMERA_PBX");
    let cart = CameraCartridge::from_pbx(std::path::Path::new(&path));
    let mut session = Session::start_for(cart.path());
    session.command(START, 1);
    let mut saw_both = false;
    let mut removed = false;
    for request in 2..200 {
        let frame = session.frame();
        session.ack(&frame);
        session.writer.send(request, Payload::CameraRead(pb::CameraRead::new())).unwrap();
        let response = session.control.receive().unwrap();
        let Some(Payload::CameraPage(page)) = response.payload else {
            panic!("expected camera page: {:?}", session.logs.lock().unwrap())
        };
        saw_both |= page.total == 2;
        if saw_both && page.total == 1 && page.entries[0].object_name == "Backup" {
            assert!(page.entries[0].selected);
            removed = true;
            break;
        }
    }
    assert!(
        saw_both && removed,
        "inactive parent did not remove camera: {:?}",
        session.logs.lock().unwrap()
    );
}

#[test]
#[ignore = "requires PROMETEU_CAMERA_PBX from the generated Camera2D Scene fixture"]
fn compiled_scene_reports_empty_after_all_cameras_become_inactive() {
    let path = std::env::var_os("PROMETEU_CAMERA_PBX").expect("PROMETEU_CAMERA_PBX");
    let cart = CameraCartridge::from_pbx(std::path::Path::new(&path));
    let mut session = Session::start_for(cart.path());
    session.command(START, 1);
    let mut saw_both = false;
    let mut saw_empty = false;
    for request in 2..220 {
        let frame = session.frame();
        session.ack(&frame);
        session.writer.send(request, Payload::CameraRead(pb::CameraRead::new())).unwrap();
        let response = session.control.receive().unwrap();
        let Some(Payload::CameraPage(page)) = response.payload else {
            panic!("expected camera page: {:?}", session.logs.lock().unwrap())
        };
        saw_both |= page.total == 2;
        if saw_both && page.total == 0 {
            assert!(page.entries.is_empty());
            saw_empty = true;
            break;
        }
    }
    assert!(
        saw_both && saw_empty,
        "queue did not become empty: {:?}",
        session.logs.lock().unwrap()
    );
}
impl Drop for Session {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn frame_metrics(frame: &pb::Frame) {
    let m = frame.sprite_metrics.as_ref().unwrap();
    assert_eq!(m.submitted, m.invalid + m.candidate_overflow + m.culled + m.visible);
    assert_eq!(m.visible, m.admitted + m.visible_overflow);
}

#[test]
fn frame_timing_opt_in_matches_the_compiled_host_and_video_credit() {
    let cart =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../test-cartridges/dummy-boy");
    let mut s = Session::start_for_profile(&cart, true, false);
    s.command(START, 1);
    for _ in 0..3 {
        let Some(Payload::Frame(frame)) = s.video.receive().unwrap().payload else {
            panic!("expected frame")
        };
        frame_metrics(&frame);
        if cfg!(feature = "studio-frame-profile") {
            let timing = frame.graphics.as_ref().unwrap();
            assert!(
                timing.composer > 0
                    && timing.composition > 0
                    && timing.wall >= timing.composer + timing.composition,
                "{timing:?}"
            );
        } else {
            assert!(frame.graphics.is_none());
        }
        s.ack(&frame);
    }
    s.command(STOP, 2);
    assert!(matches!(s.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
    assert!(s.exit().success());
}

#[test]
fn audio_timing_opt_in_preserves_frames_with_or_without_a_device() {
    let cart = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../../test-cartridges/stress-console");
    let mut s = Session::start_for_profile(&cart, true, true);
    s.command(START, 1);
    for _ in 0..3 {
        let Some(Payload::Frame(frame)) = s.video.receive().unwrap().payload else {
            panic!("expected frame")
        };
        frame_metrics(&frame);
        if cfg!(feature = "studio-frame-profile") {
            let graphics = frame.graphics.as_ref().unwrap();
            if let Some(audio) = frame.audio.as_ref() {
                assert!(audio.overlap <= graphics.wall && audio.duration > 0);
            }
        } else {
            assert!(frame.graphics.is_none() && frame.audio.is_none());
        }
        s.ack(&frame);
    }
    s.command(STOP, 2);
    assert!(matches!(s.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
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
    assert!(recent.frame_id > first.frame_id + 1);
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
    assert!(matches!(s.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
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
    let Some(Payload::Stopped(stop)) = stop.payload else { panic!("expected stopped") };
    let watermark = stop.sequence;
    let tail = s.log_page(6, startup["nextAfterSequence"].as_u64());
    assert_eq!(tail["newestSequence"].as_u64(), watermark);
    let cursor = tail["nextAfterSequence"].as_u64();
    assert_eq!(cursor, watermark);
    s.writer
        .send(
            7,
            Payload::LogDrained(pb::LogDrained {
                sequence: cursor,
                outcome: 0,
                ..Default::default()
            }),
        )
        .unwrap();
    assert!(s.exit().success());
}

#[test]
fn invalid_stop_drain_closes_without_a_second_terminal_message() {
    let mut s = Session::start();
    s.command(STOP, 1);
    let stopped = s.control.receive().unwrap();
    assert!(matches!(stopped.payload, Some(Payload::Stopped(_))));
    s.writer
        .send(2, Payload::LogDrained(pb::LogDrained { outcome: 3, ..Default::default() }))
        .unwrap();
    assert_eq!(s.control.receive().unwrap_err().kind(), io::ErrorKind::UnexpectedEof);
    assert!(!s.exit().success());
}

#[test]
fn vm_fault_publishes_sealed_log_watermark_and_allows_drain() {
    let cart = LogCartridge::new(true);
    let mut s = Session::start_for(cart.path());
    s.command(START, 1);
    let fault = s.control.receive().unwrap();
    let Some(Payload::Fault(fault)) = fault.payload else { panic!("expected fault") };
    let diagnostic: serde_json::Value = serde_json::from_slice(&fault.value).unwrap();
    let watermark = diagnostic["finalLogSequence"].as_u64().unwrap();
    let page = s.log_page(2, None);
    assert_eq!(page["newestSequence"], watermark);
    assert_eq!(page["nextAfterSequence"], watermark);
    let events = page["events"].as_array().unwrap();
    assert!(events.iter().any(|event| event["name"] == "qualification.sample"));
    assert!(events.iter().any(|event| event["name"] == "vm.fault"));
    s.writer
        .send(
            3,
            Payload::LogDrained(pb::LogDrained {
                sequence: Some(watermark),
                outcome: 0,
                ..Default::default()
            }),
        )
        .unwrap();
    assert!(!s.exit().success());
}

#[test]
#[ignore = "requires PROMETEU_SCENE_CLEANUP_CART generated by the Scene lifecycle fixture"]
fn scene_cleanup_timeout_reports_fault_and_drains_logs() {
    let cart = std::env::var_os("PROMETEU_SCENE_CLEANUP_CART").expect("fixture cartridge");
    let mut session = Session::start_for(std::path::Path::new(&cart));
    session.command(START, 1);
    let deadline = Instant::now() + Duration::from_secs(8);
    let mut request = 2;
    loop {
        let page = session.log_page(request, None);
        request += 1;
        if page["events"].as_array().unwrap().iter().any(|event| event["name"] == "test.enabled") {
            break;
        }
        assert!(Instant::now() < deadline, "scene did not become active: {page}");
        std::thread::sleep(Duration::from_millis(20));
    }
    session.writer.send(request, Payload::Stop(pb::Empty::new())).unwrap();
    let fault = session.control.receive().unwrap();
    let Some(Payload::Fault(fault)) = fault.payload else { panic!("expected fault") };
    let diagnostic: serde_json::Value = serde_json::from_slice(&fault.value).unwrap();
    let watermark = diagnostic["finalLogSequence"].as_u64().unwrap();
    let mut cursor = None;
    let mut cleanup_count = 0;
    let mut timed_out = false;
    loop {
        request += 1;
        let page = session.log_page(request, cursor);
        let events = page["events"].as_array().unwrap();
        cleanup_count += events.iter().filter(|event| event["name"] == "test.cleanup").count();
        timed_out |= events.iter().any(|event| event["name"] == "scene.cleanup.timeout");
        let next = page["nextAfterSequence"].as_u64().expect("log cursor");
        if next >= watermark {
            break;
        }
        assert_ne!(cursor, Some(next), "log cursor did not advance");
        cursor = Some(next);
    }
    assert_eq!(cleanup_count, 60);
    assert!(timed_out);
    session
        .writer
        .send(
            request + 1,
            Payload::LogDrained(pb::LogDrained {
                sequence: Some(watermark),
                outcome: 0,
                ..Default::default()
            }),
        )
        .unwrap();
    assert!(!session.exit().success());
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
    assert!(matches!(s.control.receive().unwrap().payload, Some(Payload::Stopped(_))));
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
