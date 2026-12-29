//! Studio-only timing. The immutable capture ID follows a submission through either render path.
use super::{
    audio_profile::{AudioProbe, Reading},
    platform::StudioPlatform,
    wire::FrameTiming,
};
use prometeu_drivers::LocalFramebufferRenderBackend;
use prometeu_hal::{sprite::Sprite, *};
use std::cell::Cell;
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

type Marker = (FrameId, RenderOwnership);

#[derive(Clone, Copy)]
struct Preparation {
    begin: Instant,
    work: Duration,
    audio_begin: Option<u64>,
}

#[derive(Default)]
struct History {
    packets: VecDeque<(u64, Preparation)>,
    frames: VecDeque<(Marker, FrameTiming)>,
}

// Bounded independently of video backpressure and discarded pending submissions.
fn retain_latest<T>(queue: &mut VecDeque<T>, value: T) {
    if queue.len() == 8 {
        queue.pop_front();
    }
    queue.push_back(value);
}

#[derive(Default)]
pub(crate) struct Profile {
    active: Cell<Option<Preparation>>,
    pub(crate) audio: Option<Arc<AudioProbe>>,
    history: Arc<Mutex<History>>,
}

pub(crate) struct Raster {
    preparation: Preparation,
    start: Instant,
}

impl Profile {
    pub(crate) fn enable_audio(&mut self) {
        self.audio = Some(Arc::default());
    }

    fn account(&self, elapsed: Duration) {
        if let Some(mut p) = self.active.get() {
            p.work += elapsed;
            self.active.set(Some(p));
        }
    }

    pub(crate) fn worker(
        &self,
        backend: LocalFramebufferRenderBackend,
    ) -> impl RenderWorkerBackend {
        ProfiledWorker { backend, history: self.history.clone(), audio: self.audio.clone() }
    }

    pub(crate) fn start_render(&self, submission: &RenderSubmission) -> Option<Raster> {
        start_render(&self.history, submission)
    }

    pub(crate) fn finish_render(&self, marker: Marker, raster: Raster) {
        finish_render(&self.history, self.audio.as_deref(), marker, raster);
    }

    pub(crate) fn sample(&self, frame: &OwnedRgba8888Frame) -> Option<FrameTiming> {
        let marker = (frame.frame_id, frame.ownership);
        self.history
            .lock()
            .unwrap()
            .frames
            .iter()
            .rev()
            .find_map(|(id, sample)| (*id == marker).then_some(*sample))
    }
}

fn start_render(history: &Mutex<History>, submission: &RenderSubmission) -> Option<Raster> {
    let RenderSubmissionPacket::Game2D(packet) = &submission.packet else { return None };
    let id = packet.resources.as_ref()?.id();
    let mut history = history.lock().unwrap();
    let index = history.packets.iter().position(|(key, _)| *key == id)?;
    let (_, preparation) = history.packets.remove(index)?;
    Some(Raster { preparation, start: Instant::now() })
}

fn reading(probe: Option<&AudioProbe>) -> (Instant, Option<Reading>) {
    probe.map_or_else(|| (Instant::now(), None), AudioProbe::read)
}

fn finish_render(
    history: &Mutex<History>,
    probe: Option<&AudioProbe>,
    marker: Marker,
    raster: Raster,
) {
    let (end, audio_end) = reading(probe);
    let sample = [
        (end - raster.preparation.begin).as_nanos() as u64,
        raster.preparation.work.as_nanos() as u64,
        (end - raster.start).as_nanos() as u64,
    ];
    let audio = raster.preparation.audio_begin.zip(audio_end).and_then(|(begin, last)| {
        let overlap = last.busy.checked_sub(begin)?;
        (overlap <= sample[0]).then_some([overlap, last.block_work, last.block_budget, last.voices])
    });
    retain_latest(
        &mut history.lock().unwrap().frames,
        (marker, FrameTiming { graphics: sample, audio }),
    );
}

struct ProfiledWorker {
    audio: Option<Arc<AudioProbe>>,
    backend: LocalFramebufferRenderBackend,
    history: Arc<Mutex<History>>,
}

impl RenderWorkerBackend for ProfiledWorker {
    fn render(
        &self,
        submission: &RenderSubmission,
    ) -> Result<OwnedRgba8888Frame, RenderWorkerError> {
        let mut raster = None;
        self.backend.render_submission_observed(submission, |begin| {
            if begin {
                raster = start_render(&self.history, submission);
            } else if let Some(raster) = raster.take() {
                finish_render(
                    &self.history,
                    self.audio.as_deref(),
                    (submission.frame_id, submission.ownership),
                    raster,
                );
            }
        })
    }
}

impl StudioPlatform<'_> {
    fn measure_command<T>(
        &mut self,
        command: impl FnOnce(&mut prometeu_drivers::hardware::Hardware) -> T,
    ) -> T {
        let start = Instant::now();
        let value = command(self.hardware);
        self.profile.as_ref().unwrap().account(start.elapsed());
        value
    }
}

// This adapter is selected only by an opted-in Studio session.
impl Game2DFrameComposer for StudioPlatform<'_> {
    fn begin_frame(&mut self) {
        let (begin, audio) = reading(self.profile.as_ref().unwrap().audio.as_deref());
        self.hardware.begin_frame();
        self.profile.as_ref().unwrap().active.set(Some(Preparation {
            begin,
            work: begin.elapsed(),
            audio_begin: audio.map(|r| r.busy),
        }));
    }
    fn reserve_tilemap(
        &mut self,
        layer: usize,
        slot: usize,
        x: i32,
        y: i32,
    ) -> Result<u64, ComposerOpStatus> {
        self.measure_command(|hw| hw.reserve_tilemap(layer, slot, x, y))
    }
    fn set_tilemap_enabled(&mut self, binding: u64, enabled: bool) -> ComposerOpStatus {
        self.measure_command(|hw| hw.set_tilemap_enabled(binding, enabled))
    }
    fn release_tilemap(&mut self, binding: u64) -> ComposerOpStatus {
        self.measure_command(|hw| hw.release_tilemap(binding))
    }
    fn clear_tilemap_bindings(&mut self) {
        self.measure_command(|hw| hw.clear_tilemap_bindings());
    }
    fn set_camera(&mut self, x: i32, y: i32) -> ComposerOpStatus {
        self.measure_command(|hw| hw.set_camera(x, y))
    }
    fn emit_sprite(
        &mut self,
        sprite: Sprite,
        space: prometeu_hal::sprite::CoordinateSpace,
    ) -> ComposerOpStatus {
        self.measure_command(|hw| hw.emit_sprite(sprite, space))
    }
    fn record_invalid_sprite(&mut self) {
        self.measure_command(|hw| hw.record_invalid_sprite());
    }

    fn emit_hud_glyph(
        &mut self,
        bank: i64,
        glyph: i64,
        palette: i64,
        x: i64,
        y: i64,
    ) -> ComposerOpStatus {
        self.measure_command(|hw| hw.emit_hud_glyph(bank, glyph, palette, x, y))
    }
    fn set_background(&mut self, color: prometeu_hal::color::Color) {
        self.measure_command(|hw| hw.set_background(color));
    }
    fn close_game2d_packet(&self) -> Game2DFramePacket {
        self.close_game2d_packet_with_commands(Vec::new())
    }
    fn close_game2d_packet_with_commands(&self, commands: Vec<Gfx2dCommand>) -> Game2DFramePacket {
        let start = Instant::now();
        let packet = self.hardware.close_game2d_packet_with_commands(commands);
        let profile = self.profile.as_ref().unwrap();
        profile.account(start.elapsed());
        if let (Some(p), Some(resources)) = (profile.active.take(), &packet.resources) {
            retain_latest(&mut profile.history.lock().unwrap().packets, (resources.id(), p));
        }
        packet
    }
}
