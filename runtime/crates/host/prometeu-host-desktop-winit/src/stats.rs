use prometeu_firmware::Firmware;
use std::time::{Duration, Instant};
use winit::window::Window;

pub struct HostStats {
    pub last_stats_update: Instant,
    metrics_path: Option<std::path::PathBuf>,
    present_us: Vec<u64>,
    present_count: u64,
    ticks_total: u64,
    first_presentations: u64,
    repeated_presentations: u64,
    last_presented: Option<(prometeu_hal::RenderOwnership, u64)>,
    sampling: Option<PresentationSampling>,
    pub frames_since_last_update: u64,
    pub current_fps: f64,
    pub audio_load_accum_us: u64,
    pub audio_load_samples: u64,
    recent_host_cpu_us: [u64; 5],
    recent_host_cpu_count: usize,
    recent_host_cpu_cursor: usize,
}

struct PresentationSampling {
    warmup_target: usize,
    sample_target: usize,
    warmup: usize,
    samples: Vec<serde_json::Value>,
    other_mode: u64,
    missing_identity: u64,
    unverified_ownership: u64,
    no_render: u64,
    failures: u64,
    rejected_attempts: Vec<serde_json::Value>,
    seen: Vec<(prometeu_hal::RenderOwnership, u64, bool)>,
    timeline: Vec<serde_json::Value>,
    timeline_missing: u64,
    timeline_repeats: u64,
    timeline_nonmonotonic: u64,
}

impl Default for HostStats {
    fn default() -> Self {
        Self::new()
    }
}

impl HostStats {
    pub fn new() -> Self {
        Self {
            last_stats_update: Instant::now(),
            metrics_path: std::env::var_os("PROMETEU_GRAPHICS_METRICS").map(Into::into),
            present_us: Vec::new(),
            present_count: 0,
            ticks_total: 0,
            first_presentations: 0,
            repeated_presentations: 0,
            last_presented: None,
            sampling: None,
            frames_since_last_update: 0,
            current_fps: 0.0,
            audio_load_accum_us: 0,
            audio_load_samples: 0,
            recent_host_cpu_us: [0; 5],
            recent_host_cpu_count: 0,
            recent_host_cpu_cursor: 0,
        }
    }

    /// Opt in to a bounded sequence of successful Game frame submissions.
    pub fn start_presentation_sampling(&mut self, warmup: usize, samples: usize) {
        assert!(samples > 0);
        self.sampling = Some(PresentationSampling {
            warmup_target: warmup,
            sample_target: samples,
            warmup: 0,
            samples: Vec::with_capacity(samples),
            other_mode: 0,
            missing_identity: 0,
            unverified_ownership: 0,
            no_render: 0,
            failures: 0,
            rejected_attempts: Vec::new(),
            seen: Vec::new(),
            timeline: Vec::new(),
            timeline_missing: 0,
            timeline_repeats: 0,
            timeline_nonmonotonic: 0,
        });
    }
    pub fn presentation_sampling_complete(&self) -> bool {
        self.sampling.as_ref().is_some_and(|s| s.samples.len() >= s.sample_target)
    }
    pub fn presentation_sampling_enabled(&self) -> bool {
        self.sampling.is_some()
    }
    pub fn presentation_sampling_report(&self) -> Option<serde_json::Value> {
        self.sampling.as_ref().map(|s| {
            let mut times: Vec<u64> = s.samples.iter().map(|v| v["duration_ns"].as_u64().unwrap()).collect();
            times.sort_unstable();
            let percentile = |p: usize| if times.is_empty() { None } else { Some(times[(times.len()*p).div_ceil(100)-1]) };
            let repeats = s.samples.iter().filter(|v| v["repeat"] == true).count();
            let mut end_to_end: Vec<u64> = s.timeline.iter().map(|v| v["begin_to_present_return_ns"].as_u64().unwrap()).collect();
            end_to_end.sort_unstable();
            let tp = |p:usize| if end_to_end.is_empty() {None} else {Some(end_to_end[(end_to_end.len()*p).div_ceil(100)-1])};
            serde_json::json!({"warmup_target":s.warmup_target,
            "warmup_completed":s.warmup,"sample_target":s.sample_target,"samples_completed":s.samples.len(),
            "complete":s.samples.len() == s.sample_target,"samples":s.samples,
            "first_presentations":s.samples.len()-repeats,"repeated_presentations":repeats,
            "mean_ns":if times.is_empty() { None } else { Some(times.iter().sum::<u64>() as f64 / times.len() as f64) },
            "p50_ns":percentile(50),"p95_ns":percentile(95),"p99_ns":percentile(99),
            "max_ns":times.last(),"over_60hz_budget":times.iter().filter(|&&t| t > 1_000_000_000 / u64::from(prometeu_hal::graphics_contract::REFRESH_HZ)).count(),
            "other_mode":s.other_mode,"missing_identity":s.missing_identity,"unverified_ownership":s.unverified_ownership,"no_render":s.no_render,
            "failures":s.failures,"rejected_attempts":s.rejected_attempts,
            "timeline_samples":s.timeline,"timeline_count":end_to_end.len(),"timeline_missing":s.timeline_missing,
            "timeline_repeats":s.timeline_repeats,"timeline_nonmonotonic":s.timeline_nonmonotonic,
            "timeline_complete":end_to_end.len() == s.sample_target,
            "timeline_reconciled":end_to_end.len() as u64 + s.timeline_repeats + s.timeline_missing + s.timeline_nonmonotonic == s.samples.len() as u64,
            "timeline_mean_ns":if end_to_end.is_empty() {None} else {Some(end_to_end.iter().sum::<u64>() as f64 / end_to_end.len() as f64)},
            "timeline_p50_ns":tp(50),"timeline_p95_ns":tp(95),"timeline_p99_ns":tp(99),
            "timeline_max_ns":end_to_end.last(),"timeline_over_60hz":end_to_end.iter().filter(|&&t|t > 1_000_000_000/60).count(),
            "limitation":"successful Game submission API durations, not physical scanout; rejected attempts include warmup"})
        })
    }
    pub fn record_sample_attempt(
        &mut self,
        duration: Duration,
        ok: bool,
        rendered: bool,
        identity: Option<(prometeu_hal::RenderOwnership, u64)>,
        worker: bool,
        verified: bool,
    ) -> Option<bool> {
        let Some(s) = &mut self.sampling else { return None };
        if s.samples.len() >= s.sample_target {
            return None;
        }
        let reject = if !ok {
            s.failures += 1;
            Some("render_error")
        } else if !rendered {
            s.no_render += 1;
            Some("no_render")
        } else if identity.is_none() {
            s.missing_identity += 1;
            Some("missing_identity")
        } else if identity.is_some_and(|(o, _)| o.app_mode != prometeu_hal::app_mode::AppMode::Game)
        {
            s.other_mode += 1;
            Some("other_mode")
        } else if !verified {
            s.unverified_ownership += 1;
            Some("unverified_ownership")
        } else {
            None
        };
        if let Some(reason) = reject {
            s.rejected_attempts
                .push(serde_json::json!({"reason":reason,"duration_ns":duration.as_nanos() as u64,
                "during_warmup":s.warmup < s.warmup_target}));
            return None;
        }
        let (ownership, frame_id) = identity.unwrap();
        let repeat = s.seen.contains(&(ownership, frame_id, worker));
        if !repeat {
            s.seen.push((ownership, frame_id, worker));
        }
        if s.warmup < s.warmup_target {
            s.warmup += 1;
            return None;
        }
        s.samples.push(serde_json::json!({"duration_ns":duration.as_nanos() as u64,
            "epoch":ownership.epoch,"app_id":ownership.app_id.to_string(),"frame_id":frame_id,
            "source":if worker {"worker_frame_id"} else {"synchronous_frame_id"},
            "repeat":repeat}));
        Some(repeat)
    }

    pub fn record_sync_timeline(
        &mut self,
        repeat: bool,
        timeline: Option<prometeu_drivers::hardware::SyncFrameTimeline>,
        staging: Option<Instant>,
        api_start: Instant,
        api_end: Option<Instant>,
    ) {
        let Some(s) = &mut self.sampling else { return };
        if repeat {
            s.timeline_repeats += 1;
            return;
        }
        let (Some(t), Some(staging), Some(end)) = (timeline, staging, api_end) else {
            s.timeline_missing += 1;
            return;
        };
        if !(t.begin <= t.raster_begin
            && t.raster_begin <= t.published
            && t.published <= staging
            && staging <= api_start
            && api_start <= end)
        {
            s.timeline_nonmonotonic += 1;
            return;
        }
        s.timeline.push(
            serde_json::json!({"epoch":t.ownership.epoch,"app_id":t.ownership.app_id.to_string(),
            "frame_id":t.frame_id.get(),"logical_index":t.logical_index,
            "begin_to_raster_ns":(t.raster_begin-t.begin).as_nanos() as u64,
            "raster_to_swap_ns":(t.published-t.raster_begin).as_nanos() as u64,
            "swap_to_staging_ns":(staging-t.published).as_nanos() as u64,
            "staging_ns":(api_start-staging).as_nanos() as u64,
            "api_ns":(end-api_start).as_nanos() as u64,
            "begin_to_present_return_ns":(end-t.begin).as_nanos() as u64}),
        );
    }

    /// API latency, including texture upload/submit; not a physical scanout timestamp.
    pub fn record_present_time(&mut self, duration: Duration) {
        self.present_count += 1;
        if self.metrics_path.is_some() {
            let value = duration.as_micros() as u64;
            if self.present_us.len() < 16384 {
                self.present_us.push(value);
            } else {
                self.present_us[(self.present_count as usize - 1) % 16384] = value;
            }
        }
    }
    pub fn record_frame(&mut self) {
        self.frames_since_last_update += 1;
        self.ticks_total += 1;
    }

    pub fn record_presented(&mut self, ownership: prometeu_hal::RenderOwnership, frame_id: u64) {
        let marker = (ownership, frame_id);
        if self.last_presented == Some(marker) {
            self.repeated_presentations += 1;
        } else {
            self.first_presentations += 1;
        }
        self.last_presented = Some(marker);
    }

    pub fn record_audio_perf(&mut self, us: u64) {
        self.audio_load_accum_us += us;
        self.audio_load_samples += 1;
    }

    pub fn record_host_cpu_time(&mut self, us: u64) {
        self.recent_host_cpu_us[self.recent_host_cpu_cursor] = us;
        self.recent_host_cpu_cursor =
            (self.recent_host_cpu_cursor + 1) % self.recent_host_cpu_us.len();
        self.recent_host_cpu_count =
            self.recent_host_cpu_count.saturating_add(1).min(self.recent_host_cpu_us.len());
    }

    pub fn average_host_cpu_ms(&self) -> f64 {
        if self.recent_host_cpu_count == 0 {
            0.0
        } else {
            let sum: u64 = self.recent_host_cpu_us.iter().take(self.recent_host_cpu_count).sum();
            (sum as f64 / self.recent_host_cpu_count as f64) / 1000.0
        }
    }

    pub fn update(&mut self, now: Instant, window: Option<&Window>, firmware: &mut Firmware) {
        let stats_elapsed = now.duration_since(self.last_stats_update);
        if stats_elapsed >= Duration::from_secs(1) {
            self.current_fps = self.frames_since_last_update as f64 / stats_elapsed.as_secs_f64();

            if let Some(window) = window {
                // Fixed comparison always against 60Hz, keep even when doing CPU stress tests
                let frame_budget_us =
                    1_000_000.0 / prometeu_hal::graphics_contract::REFRESH_HZ as f64;
                let cpu_load_core = (self.average_host_cpu_ms() * 1000.0 / frame_budget_us) * 100.0;

                let cpu_load_audio = if self.audio_load_samples > 0 {
                    (self.audio_load_accum_us as f64 / stats_elapsed.as_micros() as f64) * 100.0
                } else {
                    0.0
                };

                let title = format!(
                    "PROMETEU | GFX: {:.1} KB | Host ticks/s: {:.1} | Load: {:.1}% (C) + {:.1}% (A) | Frame: tick {} logical {} done {}",
                    0,
                    self.current_fps,
                    cpu_load_core,
                    cpu_load_audio,
                    firmware.os.vm().tick_index(),
                    firmware.os.vm().logical_frame_index(),
                    firmware.os.vm().completed_logical_frames(),
                );
                window.set_title(&title);
            }

            self.last_stats_update = now;
            self.frames_since_last_update = 0;
            self.audio_load_accum_us = 0;
            self.audio_load_samples = 0;
        }
    }
}

impl Drop for HostStats {
    fn drop(&mut self) {
        if let Some(path) = &self.metrics_path {
            self.present_us.sort_unstable();
            let n = self.present_us.len();
            let percentile =
                |p: usize| if n == 0 { 0 } else { self.present_us[(n * p).div_ceil(100) - 1] };
            let report = serde_json::json!({"schema":1,"host_ticks":self.ticks_total,
                "first_presentations":self.first_presentations,"repeated_presentations":self.repeated_presentations,
                "present_api_calls":self.present_count,"samples":n,
                "present_api_mean_us":if n==0 {0.0} else {self.present_us.iter().sum::<u64>() as f64/n as f64},
                "present_api_p95_us":percentile(95),"present_api_p99_us":percentile(99),
                "present_api_max_us":self.present_us.last().copied().unwrap_or(0),
                "present_api_over_budget":self.present_us.iter().filter(|&&v|v > 1_000_000 / u64::from(prometeu_hal::graphics_contract::REFRESH_HZ)).count(),
                "physical_display_hz":null,"limitation":"bounded last 16384 API samples; API upload/submit/present time is not scanout latency"});
            if let Err(error) = std::fs::write(path, report.to_string()) {
                eprintln!("graphics metrics: {error}");
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::{RenderOwnership, app_mode::AppMode};
    #[test]
    fn timeline_preserves_boundaries_and_discards_repeats_and_bad_order() {
        let mut stats = HostStats::new();
        stats.metrics_path = None;
        stats.start_presentation_sampling(0, 3);
        let owner = RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000002".parse().unwrap(),
        );
        let t0 = Instant::now();
        let timeline = prometeu_drivers::hardware::SyncFrameTimeline {
            ownership: owner,
            frame_id: prometeu_hal::FrameId::ZERO,
            logical_index: 0,
            begin: t0,
            raster_begin: t0 + Duration::from_nanos(1),
            published: t0 + Duration::from_nanos(2),
        };
        stats.record_sync_timeline(
            false,
            Some(timeline),
            Some(t0 + Duration::from_nanos(3)),
            t0 + Duration::from_nanos(4),
            Some(t0 + Duration::from_nanos(5)),
        );
        stats.record_sync_timeline(
            true,
            Some(timeline),
            Some(t0 + Duration::from_nanos(3)),
            t0 + Duration::from_nanos(4),
            Some(t0 + Duration::from_nanos(5)),
        );
        stats.record_sync_timeline(false, None, None, t0, None);
        stats.record_sync_timeline(false, Some(timeline), Some(t0), t0, Some(t0));
        let report = stats.presentation_sampling_report().unwrap();
        assert_eq!(
            (
                report["timeline_count"].as_u64(),
                report["timeline_repeats"].as_u64(),
                report["timeline_missing"].as_u64(),
                report["timeline_nonmonotonic"].as_u64()
            ),
            (Some(1), Some(1), Some(1), Some(1))
        );
        assert_eq!(report["timeline_samples"][0]["begin_to_present_return_ns"], 5);
        assert_eq!(report["timeline_samples"][0]["frame_id"], 0);
    }
    #[test]
    fn sample_window_tracks_successes_identity_and_rejections() {
        let mut stats = HostStats::new();
        stats.metrics_path = None;
        stats.start_presentation_sampling(120, 600);
        let game = RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000002".parse().unwrap(),
        );
        let shell = RenderOwnership::new(
            1,
            AppMode::Shell,
            "00000000-0000-4000-8000-000000000002".parse().unwrap(),
        );
        let duration = Duration::from_micros(20);
        let _ = stats.record_sample_attempt(duration, false, false, None, false, false);
        let _ = stats.record_sample_attempt(duration, true, false, None, false, false);
        let _ = stats.record_sample_attempt(duration, true, true, None, false, false);
        let _ = stats.record_sample_attempt(duration, true, true, Some((shell, 0)), false, true);
        let _ = stats.record_sample_attempt(duration, true, true, Some((game, 0)), false, false);
        for i in 0..720 {
            let id = (i / 2) as u64;
            if let Some(repeat) =
                stats.record_sample_attempt(duration, true, true, Some((game, id)), true, true)
            {
                stats.record_sync_timeline(repeat, None, None, Instant::now(), None);
            }
            stats.record_presented(game, id);
        }
        assert!(stats.presentation_sampling_complete());
        let report = stats.presentation_sampling_report().unwrap();
        assert_eq!(report["warmup_completed"], 120);
        assert_eq!(report["samples_completed"], 600);
        assert_eq!(report["first_presentations"], 300);
        assert_eq!(report["repeated_presentations"], 300);
        assert_eq!(report["failures"], 1);
        assert_eq!(report["no_render"], 1);
        assert_eq!(report["missing_identity"], 1);
        assert_eq!(report["other_mode"], 1);
        assert_eq!(report["unverified_ownership"], 1);
        assert_eq!(report["timeline_reconciled"], true);
        assert_eq!(report["timeline_complete"], false);
        assert_eq!(report["timeline_repeats"], 300);
        assert_eq!(report["timeline_missing"], 300);
        assert_eq!(
            report["timeline_count"].as_u64().unwrap()
                + report["timeline_repeats"].as_u64().unwrap()
                + report["timeline_missing"].as_u64().unwrap()
                + report["timeline_nonmonotonic"].as_u64().unwrap(),
            report["samples_completed"].as_u64().unwrap()
        );
        assert_eq!(report["p95_ns"], 20_000);
        let _ = stats.record_sample_attempt(duration, true, true, Some((game, 999)), false, false);
        assert_eq!(stats.presentation_sampling_report().unwrap()["samples_completed"], 600);
    }
    #[test]
    fn sample_repeat_tracks_nonconsecutive_identity_and_ownership() {
        let mut stats = HostStats::new();
        stats.metrics_path = None;
        stats.start_presentation_sampling(0, 5);
        let app = "00000000-0000-4000-8000-000000000002".parse().unwrap();
        let first = RenderOwnership::new(1, AppMode::Game, app);
        let next_epoch = RenderOwnership::new(2, AppMode::Game, app);
        for marker in [(first, 1), (first, 2), (first, 1), (next_epoch, 1)] {
            let _ = stats.record_sample_attempt(
                Duration::from_nanos(1),
                true,
                true,
                Some(marker),
                true,
                true,
            );
        }
        let _ = stats.record_sample_attempt(
            Duration::from_nanos(1),
            true,
            true,
            Some((first, 1)),
            false,
            true,
        );
        let report = stats.presentation_sampling_report().unwrap();
        assert_eq!(report["first_presentations"], 4);
        assert_eq!(report["repeated_presentations"], 1);
        assert_eq!(report["samples"][2]["repeat"], true);
        assert_eq!(report["samples"][3]["repeat"], false);
        assert_eq!(report["samples"][4]["repeat"], false);
    }
    #[test]
    fn host_counts_actual_submissions_by_identity_and_epoch() {
        let mut stats = HostStats::new();
        let first = RenderOwnership::new(
            1,
            AppMode::Game,
            "00000000-0000-4000-8000-000000000002"
                .parse::<prometeu_hal::title_identity::AppId>()
                .unwrap(),
        );
        stats.record_presented(first, 0);
        stats.record_presented(first, 0);
        stats.record_presented(
            RenderOwnership::new(
                2,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000002"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            0,
        );
        assert_eq!(stats.first_presentations, 2);
        assert_eq!(stats.repeated_presentations, 1);
    }
}
