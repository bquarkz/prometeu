use prometeu_firmware::Firmware;
use std::time::{Duration, Instant};
use winit::window::Window;

pub struct HostStats {
    pub last_stats_update: Instant,
    ticks_total: u64,
    first_presentations: u64,
    repeated_presentations: u64,
    last_presented: Option<(prometeu_hal::RenderOwnership, u64)>,
    pub frames_since_last_update: u64,
    pub current_fps: f64,
    pub audio_load_accum_us: u64,
    pub audio_load_samples: u64,
    recent_host_cpu_us: [u64; 5],
    recent_host_cpu_count: usize,
    recent_host_cpu_cursor: usize,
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
            ticks_total: 0,
            first_presentations: 0,
            repeated_presentations: 0,
            last_presented: None,
            frames_since_last_update: 0,
            current_fps: 0.0,
            audio_load_accum_us: 0,
            audio_load_samples: 0,
            recent_host_cpu_us: [0; 5],
            recent_host_cpu_count: 0,
            recent_host_cpu_cursor: 0,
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

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::{RenderOwnership, app_mode::AppMode};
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
