use crate::log::{LogBody, LogLevel, LogService, LogSource, LogValue};
use crate::render_worker::RenderWorkerTelemetry;
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicUsize, Ordering};

#[derive(Debug, Clone, Copy, Default)]
pub struct TelemetryFrame {
    pub frame_index: u64,
    pub vm_steps: u32,
    pub cycles_used: u64,
    pub cycles_budget: u64,
    pub syscalls: u32,
    pub host_cpu_time_us: u64,
    pub completed_logical_frames: u32,
    pub violations: u32,
    /// Host-only scene-store metrics for the last completed logical frame.
    pub scene_structural_ops: u32,
    pub scene_query_visits: u32,
    pub scene_sprite_bank_changes: u32,
    /// Live native renderer components at the end of the last logical frame.
    pub scene_live_renderers: u32,
    /// Allocated vector payload capacity, excluding allocator overhead and the owner token.
    pub scene_resident_capacity_bytes: usize,

    // Bank telemetry
    pub glyph_slots_used: u32,
    pub glyph_slots_total: u32,
    pub sound_slots_used: u32,
    pub sound_slots_total: u32,
    pub tilemap_slots_used: u32,
    pub tilemap_slots_total: u32,

    // RAM (Heap)
    pub heap_used_bytes: usize,
    pub heap_max_bytes: usize,
    pub vm_heap_allocations: u64,
    pub vm_string_materializations: u64,

    // Log Pressure from the last completed logical frame
    pub logs_count: u32,

    // Render handoff/presentation telemetry
    pub produced_submissions: u64,
    pub replaced_before_consume: u64,
    pub consumed_submissions: u64,
    pub published_frames: u64,
    pub presented_frames: u64,
    pub repeated_presents: u64,
    pub render_errors: u64,
    pub publish_errors: u64,
    pub present_errors: u64,
    pub stale_epoch_discards: u64,
    pub shutdown_discards: u64,
    pub shutdown_timeouts: u64,
    pub worker_panics: u64,
    pub last_produced_frame_id: u64,
    pub last_consumed_frame_id: u64,
    pub last_published_frame_id: u64,
    pub last_presented_frame_id: u64,
    pub last_dropped_frame_id: u64,
    pub last_error_frame_id: u64,
    pub active_render_epoch: u64,
}

impl TelemetryFrame {
    pub fn render_worker_telemetry(&self) -> RenderWorkerTelemetry {
        RenderWorkerTelemetry {
            produced_submissions: self.produced_submissions,
            replaced_before_consume: self.replaced_before_consume,
            consumed_submissions: self.consumed_submissions,
            published_frames: self.published_frames,
            presented_frames: self.presented_frames,
            repeated_frames: self.repeated_presents,
            stale_submission_discards: self.stale_epoch_discards,
            render_failures: self.render_errors,
            publish_failures: self.publish_errors,
            present_failures: self.present_errors,
            shutdown_timeouts: self.shutdown_timeouts,
            shutdown_discards: self.shutdown_discards,
            worker_panics: self.worker_panics,
            last_produced_frame_id: self.last_produced_frame_id,
            last_consumed_frame_id: self.last_consumed_frame_id,
            last_published_frame_id: self.last_published_frame_id,
            last_presented_frame_id: self.last_presented_frame_id,
            last_dropped_frame_id: self.last_dropped_frame_id,
            last_error_frame_id: self.last_error_frame_id,
            active_render_epoch: self.active_render_epoch,
        }
    }
}

/// Thread-safe, atomic telemetry storage for real-time monitoring by the host.
/// This follows the push-based model from DEC-0005 to avoid expensive scans or locks.
#[derive(Debug, Default)]
pub struct AtomicTelemetry {
    pub frame_index: AtomicU64,
    pub cycles_used: AtomicU64,
    pub cycles_budget: AtomicU64,
    pub syscalls: AtomicU32,
    pub host_cpu_time_us: AtomicU64,
    pub vm_steps: AtomicU32,
    pub completed_logical_frames: AtomicU32,
    pub violations: AtomicU32,
    pub scene_structural_ops: AtomicU32,
    pub scene_query_visits: AtomicU32,
    pub scene_sprite_bank_changes: AtomicU32,
    pub scene_live_renderers: AtomicU32,
    pub scene_resident_capacity_bytes: AtomicUsize,

    // Bank telemetry
    pub glyph_slots_used: AtomicU32,
    pub glyph_slots_total: AtomicU32,
    pub sound_slots_used: AtomicU32,
    pub sound_slots_total: AtomicU32,
    pub tilemap_slots_used: AtomicU32,
    pub tilemap_slots_total: AtomicU32,

    // RAM (Heap)
    pub heap_used_bytes: AtomicUsize,
    pub heap_max_bytes: AtomicUsize,
    pub vm_heap_allocations: AtomicU64,
    pub vm_string_materializations: AtomicU64,

    // Transient in-flight log counter for the current logical frame
    pub current_logs_count: Arc<AtomicU32>,
    // Persisted log count from the last completed logical frame
    pub logs_count: AtomicU32,

    // Render handoff/presentation telemetry
    pub produced_submissions: AtomicU64,
    pub replaced_before_consume: AtomicU64,
    pub consumed_submissions: AtomicU64,
    pub published_frames: AtomicU64,
    pub presented_frames: AtomicU64,
    pub repeated_presents: AtomicU64,
    pub render_errors: AtomicU64,
    pub publish_errors: AtomicU64,
    pub present_errors: AtomicU64,
    pub stale_epoch_discards: AtomicU64,
    pub shutdown_discards: AtomicU64,
    pub shutdown_timeouts: AtomicU64,
    pub worker_panics: AtomicU64,
    pub last_produced_frame_id: AtomicU64,
    pub last_consumed_frame_id: AtomicU64,
    pub last_published_frame_id: AtomicU64,
    pub last_presented_frame_id: AtomicU64,
    pub last_dropped_frame_id: AtomicU64,
    pub last_error_frame_id: AtomicU64,
    pub active_render_epoch: AtomicU64,
}

impl AtomicTelemetry {
    pub fn new(current_logs_count: Arc<AtomicU32>) -> Self {
        Self { current_logs_count, ..Default::default() }
    }

    /// Snapshots the current atomic state into a TelemetryFrame.
    pub fn snapshot(&self) -> TelemetryFrame {
        TelemetryFrame {
            frame_index: self.frame_index.load(Ordering::Relaxed),
            cycles_used: self.cycles_used.load(Ordering::Relaxed),
            cycles_budget: self.cycles_budget.load(Ordering::Relaxed),
            syscalls: self.syscalls.load(Ordering::Relaxed),
            host_cpu_time_us: self.host_cpu_time_us.load(Ordering::Relaxed),
            completed_logical_frames: self.completed_logical_frames.load(Ordering::Relaxed),
            violations: self.violations.load(Ordering::Relaxed),
            scene_structural_ops: self.scene_structural_ops.load(Ordering::Relaxed),
            scene_query_visits: self.scene_query_visits.load(Ordering::Relaxed),
            scene_sprite_bank_changes: self.scene_sprite_bank_changes.load(Ordering::Relaxed),
            scene_live_renderers: self.scene_live_renderers.load(Ordering::Relaxed),
            scene_resident_capacity_bytes: self
                .scene_resident_capacity_bytes
                .load(Ordering::Relaxed),
            glyph_slots_used: self.glyph_slots_used.load(Ordering::Relaxed),
            glyph_slots_total: self.glyph_slots_total.load(Ordering::Relaxed),
            sound_slots_used: self.sound_slots_used.load(Ordering::Relaxed),
            sound_slots_total: self.sound_slots_total.load(Ordering::Relaxed),
            tilemap_slots_used: self.tilemap_slots_used.load(Ordering::Relaxed),
            tilemap_slots_total: self.tilemap_slots_total.load(Ordering::Relaxed),
            heap_used_bytes: self.heap_used_bytes.load(Ordering::Relaxed),
            heap_max_bytes: self.heap_max_bytes.load(Ordering::Relaxed),
            vm_heap_allocations: self.vm_heap_allocations.load(Ordering::Relaxed),
            vm_string_materializations: self.vm_string_materializations.load(Ordering::Relaxed),
            logs_count: self.logs_count.load(Ordering::Relaxed),
            vm_steps: self.vm_steps.load(Ordering::Relaxed),
            produced_submissions: self.produced_submissions.load(Ordering::Relaxed),
            replaced_before_consume: self.replaced_before_consume.load(Ordering::Relaxed),
            consumed_submissions: self.consumed_submissions.load(Ordering::Relaxed),
            published_frames: self.published_frames.load(Ordering::Relaxed),
            presented_frames: self.presented_frames.load(Ordering::Relaxed),
            repeated_presents: self.repeated_presents.load(Ordering::Relaxed),
            render_errors: self.render_errors.load(Ordering::Relaxed),
            publish_errors: self.publish_errors.load(Ordering::Relaxed),
            present_errors: self.present_errors.load(Ordering::Relaxed),
            stale_epoch_discards: self.stale_epoch_discards.load(Ordering::Relaxed),
            shutdown_discards: self.shutdown_discards.load(Ordering::Relaxed),
            shutdown_timeouts: self.shutdown_timeouts.load(Ordering::Relaxed),
            worker_panics: self.worker_panics.load(Ordering::Relaxed),
            last_produced_frame_id: self.last_produced_frame_id.load(Ordering::Relaxed),
            last_consumed_frame_id: self.last_consumed_frame_id.load(Ordering::Relaxed),
            last_published_frame_id: self.last_published_frame_id.load(Ordering::Relaxed),
            last_presented_frame_id: self.last_presented_frame_id.load(Ordering::Relaxed),
            last_dropped_frame_id: self.last_dropped_frame_id.load(Ordering::Relaxed),
            last_error_frame_id: self.last_error_frame_id.load(Ordering::Relaxed),
            active_render_epoch: self.active_render_epoch.load(Ordering::Relaxed),
        }
    }

    pub fn reset(&self) {
        self.frame_index.store(0, Ordering::Relaxed);
        self.cycles_used.store(0, Ordering::Relaxed);
        self.syscalls.store(0, Ordering::Relaxed);
        self.host_cpu_time_us.store(0, Ordering::Relaxed);
        self.completed_logical_frames.store(0, Ordering::Relaxed);
        self.violations.store(0, Ordering::Relaxed);
        self.scene_structural_ops.store(0, Ordering::Relaxed);
        self.scene_query_visits.store(0, Ordering::Relaxed);
        self.scene_sprite_bank_changes.store(0, Ordering::Relaxed);
        self.scene_live_renderers.store(0, Ordering::Relaxed);
        self.scene_resident_capacity_bytes.store(0, Ordering::Relaxed);
        self.glyph_slots_used.store(0, Ordering::Relaxed);
        self.glyph_slots_total.store(0, Ordering::Relaxed);
        self.sound_slots_used.store(0, Ordering::Relaxed);
        self.sound_slots_total.store(0, Ordering::Relaxed);
        self.tilemap_slots_used.store(0, Ordering::Relaxed);
        self.tilemap_slots_total.store(0, Ordering::Relaxed);
        self.heap_used_bytes.store(0, Ordering::Relaxed);
        self.vm_heap_allocations.store(0, Ordering::Relaxed);
        self.vm_string_materializations.store(0, Ordering::Relaxed);
        self.vm_steps.store(0, Ordering::Relaxed);
        self.logs_count.store(0, Ordering::Relaxed);
        self.current_logs_count.store(0, Ordering::Relaxed);
        self.produced_submissions.store(0, Ordering::Relaxed);
        self.replaced_before_consume.store(0, Ordering::Relaxed);
        self.consumed_submissions.store(0, Ordering::Relaxed);
        self.published_frames.store(0, Ordering::Relaxed);
        self.presented_frames.store(0, Ordering::Relaxed);
        self.repeated_presents.store(0, Ordering::Relaxed);
        self.render_errors.store(0, Ordering::Relaxed);
        self.publish_errors.store(0, Ordering::Relaxed);
        self.present_errors.store(0, Ordering::Relaxed);
        self.stale_epoch_discards.store(0, Ordering::Relaxed);
        self.shutdown_discards.store(0, Ordering::Relaxed);
        self.shutdown_timeouts.store(0, Ordering::Relaxed);
        self.worker_panics.store(0, Ordering::Relaxed);
        self.last_produced_frame_id.store(0, Ordering::Relaxed);
        self.last_consumed_frame_id.store(0, Ordering::Relaxed);
        self.last_published_frame_id.store(0, Ordering::Relaxed);
        self.last_presented_frame_id.store(0, Ordering::Relaxed);
        self.last_dropped_frame_id.store(0, Ordering::Relaxed);
        self.last_error_frame_id.store(0, Ordering::Relaxed);
        self.active_render_epoch.store(0, Ordering::Relaxed);
    }
}

#[derive(Debug, Clone, Copy, Default)]
pub struct CertificationConfig {
    pub enabled: bool,
    pub cycles_budget_per_frame: Option<u64>,
    pub max_syscalls_per_frame: Option<u32>,
    pub max_host_cpu_us_per_frame: Option<u64>,
    pub max_glyph_slots_used: Option<u32>,
    pub max_sound_slots_used: Option<u32>,
    pub max_heap_bytes: Option<usize>,
    pub max_logs_per_frame: Option<u32>,
}

pub struct Certifier {
    pub config: CertificationConfig,
}

impl Certifier {
    pub fn new(config: CertificationConfig) -> Self {
        Self { config }
    }

    pub fn evaluate(
        &self,
        telemetry: &TelemetryFrame,
        log_service: &mut LogService,
        ts_ms: u64,
    ) -> usize {
        if !self.config.enabled {
            return 0;
        }

        let mut violations = 0;
        let mut emit_limit = |name, template, actual, limit, tag| {
            log_service.emit(
                ts_ms,
                telemetry.frame_index,
                LogLevel::Warn,
                LogSource::Pos,
                LogBody::native(
                    name,
                    "cert",
                    template,
                    [("actual", LogValue::Uint64(actual)), ("limit", LogValue::Uint64(limit))],
                    tag,
                ),
            );
        };

        // 1. Cycles
        if let Some(budget) = self.config.cycles_budget_per_frame
            && telemetry.cycles_used > budget
        {
            emit_limit(
                "pos.cert.cycles_used",
                "Cert: cycles_used exceeded budget ({actual} > {limit})",
                telemetry.cycles_used,
                budget,
                0xCA01,
            );
            violations += 1;
        }

        // 2. Syscalls
        if let Some(limit) = self.config.max_syscalls_per_frame
            && telemetry.syscalls > limit
        {
            emit_limit(
                "pos.cert.syscalls",
                "Cert: syscalls per frame exceeded limit ({actual} > {limit})",
                u64::from(telemetry.syscalls),
                u64::from(limit),
                0xCA02,
            );
            violations += 1;
        }

        // 3. CPU Time
        if let Some(limit) = self.config.max_host_cpu_us_per_frame
            && telemetry.host_cpu_time_us > limit
        {
            emit_limit(
                "pos.cert.host_cpu_time_us",
                "Cert: host_cpu_time_us exceeded limit ({actual} > {limit})",
                telemetry.host_cpu_time_us,
                limit,
                0xCA03,
            );
            violations += 1;
        }

        // 4. GLYPH bank slots
        if let Some(limit) = self.config.max_glyph_slots_used
            && telemetry.glyph_slots_used > limit
        {
            emit_limit(
                "pos.cert.glyph_slots_used",
                "Cert: GLYPH bank exceeded slot limit ({actual} > {limit})",
                u64::from(telemetry.glyph_slots_used),
                u64::from(limit),
                0xCA04,
            );
            violations += 1;
        }

        // 5. SOUNDS bank slots
        if let Some(limit) = self.config.max_sound_slots_used
            && telemetry.sound_slots_used > limit
        {
            emit_limit(
                "pos.cert.sound_slots_used",
                "Cert: SOUNDS bank exceeded slot limit ({actual} > {limit})",
                u64::from(telemetry.sound_slots_used),
                u64::from(limit),
                0xCA05,
            );
            violations += 1;
        }

        // 6. Heap Memory
        if let Some(limit) = self.config.max_heap_bytes
            && telemetry.heap_used_bytes > limit
        {
            emit_limit(
                "pos.cert.heap_used_bytes",
                "Cert: Heap memory exceeded limit ({actual} > {limit})",
                telemetry.heap_used_bytes as u64,
                limit as u64,
                0xCA06,
            );
            violations += 1;
        }

        // 7. Log Pressure
        if let Some(limit) = self.config.max_logs_per_frame
            && telemetry.logs_count > limit
        {
            emit_limit(
                "pos.cert.logs_count",
                "Cert: Log pressure exceeded limit ({actual} > {limit})",
                u64::from(telemetry.logs_count),
                u64::from(limit),
                0xCA07,
            );
            violations += 1;
        }

        violations
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::log::LogService;

    #[test]
    fn test_certifier_violations() {
        let mut ls = LogService::new(10);
        let config = CertificationConfig {
            enabled: true,
            cycles_budget_per_frame: Some(100),
            max_syscalls_per_frame: Some(5),
            max_host_cpu_us_per_frame: Some(1000),
            max_glyph_slots_used: Some(1),
            ..Default::default()
        };
        let cert = Certifier::new(config);

        let tel = TelemetryFrame {
            cycles_used: 150,
            syscalls: 10,
            host_cpu_time_us: 500,
            glyph_slots_used: 2,
            ..Default::default()
        };

        let violations = cert.evaluate(&tel, &mut ls, 1000);
        assert_eq!(violations, 3);

        let logs = ls.get_recent(10);
        assert_eq!(logs.len(), 3);
        assert!(logs[0].body.message().contains("cycles_used"));
        assert!(logs[1].body.message().contains("syscalls"));
        assert!(logs[2].body.message().contains("GLYPH bank"));
    }

    #[test]
    fn snapshot_uses_persisted_last_frame_logs() {
        let current = Arc::new(AtomicU32::new(7));
        let tel = AtomicTelemetry::new(Arc::clone(&current));
        tel.logs_count.store(3, Ordering::Relaxed);

        let snapshot = tel.snapshot();

        assert_eq!(snapshot.logs_count, 3);
        assert_eq!(current.load(Ordering::Relaxed), 7);
    }

    #[test]
    fn snapshot_includes_internal_allocation_evidence() {
        let current = Arc::new(AtomicU32::new(0));
        let tel = AtomicTelemetry::new(current);
        tel.vm_heap_allocations.store(2, Ordering::Relaxed);
        tel.vm_string_materializations.store(5, Ordering::Relaxed);

        let snapshot = tel.snapshot();

        assert_eq!(snapshot.vm_heap_allocations, 2);
        assert_eq!(snapshot.vm_string_materializations, 5);
    }

    #[test]
    fn snapshot_maps_render_worker_telemetry() {
        let current = Arc::new(AtomicU32::new(0));
        let tel = AtomicTelemetry::new(current);
        tel.produced_submissions.store(2, Ordering::Relaxed);
        tel.replaced_before_consume.store(1, Ordering::Relaxed);
        tel.consumed_submissions.store(1, Ordering::Relaxed);
        tel.published_frames.store(1, Ordering::Relaxed);
        tel.presented_frames.store(1, Ordering::Relaxed);
        tel.repeated_presents.store(3, Ordering::Relaxed);
        tel.render_errors.store(4, Ordering::Relaxed);
        tel.publish_errors.store(5, Ordering::Relaxed);
        tel.present_errors.store(6, Ordering::Relaxed);
        tel.stale_epoch_discards.store(7, Ordering::Relaxed);
        tel.shutdown_timeouts.store(8, Ordering::Relaxed);
        tel.worker_panics.store(9, Ordering::Relaxed);
        tel.last_produced_frame_id.store(10, Ordering::Relaxed);
        tel.last_consumed_frame_id.store(11, Ordering::Relaxed);
        tel.last_published_frame_id.store(12, Ordering::Relaxed);
        tel.last_presented_frame_id.store(13, Ordering::Relaxed);
        tel.last_dropped_frame_id.store(14, Ordering::Relaxed);
        tel.last_error_frame_id.store(15, Ordering::Relaxed);
        tel.active_render_epoch.store(16, Ordering::Relaxed);

        let worker = tel.snapshot().render_worker_telemetry();

        assert_eq!(worker.produced_submissions, 2);
        assert_eq!(worker.replaced_before_consume, 1);
        assert_eq!(worker.consumed_submissions, 1);
        assert_eq!(worker.published_frames, 1);
        assert_eq!(worker.presented_frames, 1);
        assert_eq!(worker.repeated_frames, 3);
        assert_eq!(worker.render_failures, 4);
        assert_eq!(worker.publish_failures, 5);
        assert_eq!(worker.present_failures, 6);
        assert_eq!(worker.stale_submission_discards, 7);
        assert_eq!(worker.shutdown_timeouts, 8);
        assert_eq!(worker.worker_panics, 9);
        assert_eq!(worker.last_produced_frame_id, 10);
        assert_eq!(worker.last_consumed_frame_id, 11);
        assert_eq!(worker.last_published_frame_id, 12);
        assert_eq!(worker.last_presented_frame_id, 13);
        assert_eq!(worker.last_dropped_frame_id, 14);
        assert_eq!(worker.last_error_frame_id, 15);
        assert_eq!(worker.active_render_epoch, 16);
    }
}
