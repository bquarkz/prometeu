use super::wire::pb::{self, envelope::Payload};
use super::wire::*;
use prometeu_hal::OwnedRgba8888Frame;
use std::io::{self, Read};
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpStream};
use std::sync::{
    Arc, Condvar, Mutex,
    atomic::{AtomicBool, AtomicU64, Ordering},
    mpsc::{self, Receiver, SyncSender},
};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

struct Publication {
    epoch: u64,
    times: Option<FrameTiming>,
    frame: Arc<OwnedRgba8888Frame>,
}
#[derive(Default)]
struct Video {
    latest: Option<Publication>,
    flight: Option<(u64, u64)>,
}
struct Shared {
    video: Mutex<Video>,
    wake: Condvar,
    closed: AtomicBool,
    failure: Mutex<Option<String>>,
    activity: Mutex<Instant>,
    log_request: Mutex<Option<pb::Envelope>>,
    log_reply: Mutex<Option<Outbound>>,
    log_in_flight: AtomicBool,
    log_drops: AtomicU64,
}
impl Shared {
    fn fail(&self, message: impl ToString) {
        if self.closed.load(Ordering::Acquire) {
            return;
        }
        let mut failure = self.failure.lock().unwrap();
        if failure.is_none() {
            *failure = Some(message.to_string());
        }
        self.wake.notify_all();
    }
    fn stopped(&self) -> bool {
        self.closed.load(Ordering::Acquire) || self.failure.lock().unwrap().is_some()
    }
}
struct Outbound {
    payload: Payload,
    request: u64,
    flushed: Option<(SyncSender<()>, Instant)>,
}

/// Release admission after removing the reply from its slot and before making
/// any reply bytes visible to the peer. The writer owns this dequeued packet.
fn write_outbound(
    log_in_flight: &AtomicBool,
    out: Outbound,
    send: impl FnOnce(u64, Payload) -> io::Result<()>,
) -> io::Result<()> {
    if out.flushed.as_ref().is_some_and(|(_, deadline)| Instant::now() >= *deadline) {
        return Ok(());
    }
    if matches!(out.payload, Payload::LogPage(_)) {
        log_in_flight.store(false, Ordering::Release);
    }
    send(out.request, out.payload)?;
    if let Some((done, _)) = out.flushed {
        let _ = done.send(());
    }
    Ok(())
}

fn enqueue_flushed_until(
    outgoing: &SyncSender<Outbound>,
    request: u64,
    payload: Payload,
    deadline: Instant,
) -> io::Result<()> {
    let expired = || io::Error::new(io::ErrorKind::TimedOut, "Studio terminal deadline expired");
    if Instant::now() >= deadline {
        return Err(expired());
    }
    let (tx, rx) = mpsc::sync_channel(1);
    outgoing
        .try_send(Outbound { request, payload, flushed: Some((tx, deadline)) })
        .map_err(|_| invalid("Studio output queue unavailable"))?;
    rx.recv_timeout(deadline.saturating_duration_since(Instant::now())).map_err(|error| match error
    {
        mpsc::RecvTimeoutError::Timeout => expired(),
        mpsc::RecvTimeoutError::Disconnected => invalid("Studio terminal delivery failed"),
    })
}

pub(super) struct Transport {
    shared: Arc<Shared>,
    outgoing: SyncSender<Outbound>,
    incoming: Receiver<pb::Envelope>,
    control: TcpStream,
    video: TcpStream,
    workers: Vec<JoinHandle<()>>,
}
impl Transport {
    pub fn connect(boot: &Bootstrap) -> io::Result<Self> {
        fn connect(port: u16) -> io::Result<TcpStream> {
            let socket = TcpStream::connect_timeout(
                &SocketAddr::from((Ipv4Addr::LOCALHOST, port)),
                Duration::from_secs(5),
            )?;
            socket.set_nodelay(true)?;
            socket.set_write_timeout(Some(Duration::from_secs(2)))?;
            Ok(socket)
        }
        let control = connect(boot.control_port)?;
        let video = connect(boot.video_port)?;
        let mut writer = Writer::new(control.try_clone()?);
        writer.send(0, boot.hello(1))?;
        let mut video_writer = Writer::new(video.try_clone()?);
        video_writer.send(0, boot.hello(2))?;
        let shared = Arc::new(Shared {
            video: Mutex::new(Video::default()),
            wake: Condvar::new(),
            closed: AtomicBool::new(false),
            failure: Mutex::new(None),
            activity: Mutex::new(Instant::now()),
            log_request: Mutex::new(None),
            log_reply: Mutex::new(None),
            log_in_flight: AtomicBool::new(false),
            log_drops: AtomicU64::new(0),
        });
        let (tx, rx) = mpsc::sync_channel::<Outbound>(256);
        let (commands, incoming) = mpsc::sync_channel(256);
        let mut workers = Vec::new();
        let state = shared.clone();
        workers.push(std::thread::Builder::new().name("studio-control-write".into()).spawn(
            move || {
                while !state.stopped() {
                    let out = match rx.recv_timeout(Duration::from_millis(2)) {
                        Ok(out) => out,
                        Err(mpsc::RecvTimeoutError::Timeout) => {
                            let Some(log) = state.log_reply.lock().unwrap().take() else {
                                continue;
                            };
                            // One low-priority packet may be in flight. Control sends use
                            // the original socket deadline and do not share the log queue.
                            log
                        }
                        Err(_) => break,
                    };
                    if let Err(error) =
                        write_outbound(&state.log_in_flight, out, |request, payload| {
                            writer.send(request, payload)
                        })
                    {
                        state.fail(error);
                        break;
                    }
                }
            },
        )?);
        let state = shared.clone();
        let socket = control.try_clone()?;
        workers.push(std::thread::Builder::new().name("studio-control-read".into()).spawn(
            move || {
                let mut reader = Reader::new(socket);
                while !state.stopped() {
                    let message = match reader.receive_control() {
                        Ok(m) => m,
                        Err(e) => {
                            state.fail(format!("Studio control lost: {e}"));
                            break;
                        }
                    };
                    *state.activity.lock().unwrap() = Instant::now();
                    if let Some(Payload::FrameReceived(ack)) = &message.payload {
                        if message.request != 0 {
                            state.fail("Invalid frame acknowledgement");
                            break;
                        }
                        let ack = (ack.epoch, ack.frame_id);
                        let mut frames = state.video.lock().unwrap();
                        if frames.flight != Some(ack) {
                            drop(frames);
                            state.fail("Unexpected frame acknowledgement");
                            break;
                        }
                        frames.flight = None;
                        state.wake.notify_all();
                    } else if matches!(message.payload, Some(Payload::LogRead(_))) {
                        if message.request == 0 {
                            state.fail("Invalid Studio log read");
                            break;
                        }
                        if state.log_in_flight.swap(true, Ordering::AcqRel) {
                            state.log_drops.fetch_add(1, Ordering::Relaxed);
                        } else {
                            *state.log_request.lock().unwrap() = Some(message);
                        }
                    } else if commands.try_send(message).is_err() {
                        state.fail("Studio control queue saturated");
                        break;
                    }
                }
            },
        )?);
        let state = shared.clone();
        let session = boot.session;
        workers.push(std::thread::Builder::new().name("studio-video-write".into()).spawn(
            move || {
                let mut previous = None;
                let mut pixels = Vec::new();
                while !state.stopped() {
                    let (epoch, frame, times) = {
                        let mut frames = state.video.lock().unwrap();
                        loop {
                            if state.stopped() {
                                return;
                            }
                            if frames.flight.is_none()
                                && let Some(p) = &frames.latest
                            {
                                let marker = (p.epoch, p.frame.frame_id.get());
                                if previous != Some(marker) {
                                    let result = (p.epoch, p.frame.clone(), p.times);
                                    frames.flight = Some(marker);
                                    previous = Some(marker);
                                    break result;
                                }
                            }
                            frames = state
                                .wake
                                .wait_timeout(frames, Duration::from_millis(100))
                                .unwrap()
                                .0;
                        }
                    };
                    let size = match frame_bytes(
                        frame.width as u32,
                        frame.height as u32,
                        frame.width as u32,
                    ) {
                        Ok(n) => n,
                        Err(e) => {
                            state.fail(e);
                            break;
                        }
                    };
                    pixels.clear();
                    pixels.reserve(size);
                    for y in 0..frame.height {
                        for pixel in &frame.pixels
                            [y * frame.stride_pixels..y * frame.stride_pixels + frame.width]
                        {
                            pixels.extend_from_slice(&pixel.to_be_bytes());
                        }
                    }
                    let mut packet = pb::Frame {
                        session: session.to_vec(),
                        epoch,
                        frame_id: frame.frame_id.get(),
                        width: frame.width as u32,
                        height: frame.height as u32,
                        stride: frame.width as u32,
                        format: RGBA8,
                        pixels,
                        ..Default::default()
                    };
                    if let Some(times) = times {
                        packet.graphics = Some(pb::GraphicsTiming {
                            wall: times.graphics[0],
                            composer: times.graphics[1],
                            composition: times.graphics[2],
                            ..Default::default()
                        })
                        .into();
                        if let Some(audio) = times.audio {
                            packet.audio = Some(pb::AudioTiming {
                                overlap: audio[0],
                                work: audio[1],
                                duration: audio[2],
                                voices: audio[3],
                                ..Default::default()
                            })
                            .into();
                        }
                    }
                    if let Some(m) = frame.sprite_metrics {
                        packet.sprite_metrics = Some(pb::SpriteMetrics {
                            submitted: m.submitted,
                            invalid: m.invalid,
                            candidate_overflow: m.candidate_overflow,
                            culled: m.culled,
                            visible: m.visible,
                            admitted: m.admitted,
                            visible_overflow: m.visible_overflow,
                            ..Default::default()
                        })
                        .into();
                    }
                    match video_writer.send_recover(0, Payload::Frame(packet)) {
                        Ok(Payload::Frame(frame)) => pixels = frame.pixels,
                        Ok(_) => unreachable!(),
                        Err(e) => {
                            state.fail(format!("Studio video lost: {e}"));
                            break;
                        }
                    }
                }
            },
        )?);
        let state = shared.clone();
        let mut watch = video.try_clone()?;
        workers.push(std::thread::Builder::new().name("studio-video-watch".into()).spawn(
            move || {
                let mut byte = [0];
                match watch.read(&mut byte) {
                    Ok(0) => state.fail("Studio video connection closed"),
                    Ok(_) => state.fail("Unexpected data on video channel"),
                    Err(e) => state.fail(format!("Studio video connection failed: {e}")),
                }
            },
        )?);
        Ok(Self { shared, outgoing: tx, incoming, control, video, workers })
    }
    pub fn send(&self, request: u64, payload: Payload) -> io::Result<()> {
        self.outgoing
            .try_send(Outbound { request, payload, flushed: None })
            .map_err(|_| invalid("Studio output queue unavailable"))
    }
    pub fn log_request(&self) -> Option<pb::Envelope> {
        self.shared.log_request.lock().unwrap().take()
    }

    pub fn reply_log(&self, request: u64, payload: Vec<u8>) {
        *self.shared.log_reply.lock().unwrap() = Some(Outbound {
            request,
            payload: Payload::LogPage(pb::Bytes { value: payload, ..Default::default() }),
            flushed: None,
        });
    }

    pub fn take_log_drops(&self) -> u64 {
        self.shared.log_drops.swap(0, Ordering::Relaxed)
    }

    pub fn send_flushed_until(
        &self,
        request: u64,
        payload: Payload,
        deadline: Instant,
    ) -> io::Result<()> {
        enqueue_flushed_until(&self.outgoing, request, payload, deadline)
    }

    pub fn next(&self) -> Option<pb::Envelope> {
        self.incoming.try_recv().ok()
    }
    pub fn failure(&self) -> Option<String> {
        self.shared.failure.lock().unwrap().clone()
    }
    pub fn idle(&self) -> Duration {
        self.shared.activity.lock().unwrap().elapsed()
    }
    pub fn publish(&self, epoch: u64, frame: OwnedRgba8888Frame, times: Option<FrameTiming>) {
        self.shared.video.lock().unwrap().latest =
            Some(Publication { epoch, times, frame: Arc::new(frame) });
        self.shared.wake.notify_one();
    }
}
impl Drop for Transport {
    fn drop(&mut self) {
        self.shared.closed.store(true, Ordering::SeqCst);
        self.shared.wake.notify_all();
        let _ = self.control.shutdown(Shutdown::Both);
        let _ = self.video.shutdown(Shutdown::Both);
        for worker in self.workers.drain(..) {
            let _ = worker.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn successor_can_arrive_before_the_previous_socket_write_returns() {
        let in_flight = AtomicBool::new(true);
        let queued = Mutex::new(Some(Outbound {
            request: 1,
            payload: Payload::LogPage(pb::Bytes::new()),
            flushed: None,
        }));
        let reply = queued.lock().unwrap().take().unwrap();
        write_outbound(&in_flight, reply, |request, payload| {
            assert_eq!(request, 1);
            assert!(matches!(payload, Payload::LogPage(_)));
            // Model the reader receiving a new request as soon as the peer
            // sees the current page, while the writer is inside send.
            assert!(!in_flight.swap(true, Ordering::AcqRel));
            let mut slot = queued.lock().unwrap();
            assert!(slot.is_none());
            *slot = Some(Outbound {
                request: 2,
                payload: Payload::LogPage(pb::Bytes::new()),
                flushed: None,
            });
            Ok(())
        })
        .unwrap();
        assert!(in_flight.load(Ordering::Acquire), "the successor owns admission");
        assert_eq!(queued.lock().unwrap().as_ref().unwrap().request, 2);
    }

    #[test]
    fn writer_skips_terminal_packets_expired_in_the_control_queue() {
        let in_flight = AtomicBool::new(false);
        let (sender, receiver) = mpsc::sync_channel(1);
        let reply = Outbound {
            request: 1,
            payload: Payload::Stopped(pb::Cursor::new()),
            flushed: Some((sender, Instant::now())),
        };
        write_outbound(&in_flight, reply, |_, _| panic!("expired packet reached socket")).unwrap();
        assert_eq!(receiver.try_recv(), Err(mpsc::TryRecvError::Disconnected));
    }

    #[test]
    fn expired_budget_cannot_queue_a_fallback_after_failed_terminal_flush() {
        let (outgoing, receiver) = mpsc::sync_channel(2);
        let deadline = Instant::now() + Duration::from_millis(20);
        let stop =
            enqueue_flushed_until(&outgoing, 1, Payload::Stopped(pb::Cursor::new()), deadline);
        assert_eq!(stop.unwrap_err().kind(), io::ErrorKind::TimedOut);
        if let Ok(queued) = receiver.try_recv() {
            assert!(matches!(queued.payload, Payload::Stopped(_)));
        }
        let fallback =
            enqueue_flushed_until(&outgoing, 0, Payload::Error(pb::Bytes::new()), deadline);
        assert_eq!(fallback.unwrap_err().kind(), io::ErrorKind::TimedOut);
        assert!(receiver.try_recv().is_err());
    }
}
