use std::time::Instant;

/// Per-frame draw counters & memory telemetry.
#[derive(Debug, Clone, Copy, Default)]
pub struct FrameCounters {
    pub chunk_sections_total: u32,
    pub chunk_sections_drawn: u32,
    pub chunk_sections_culled: u32,
    pub chunk_draw_calls: u32,
    pub chunk_triangles: u32,
    pub entity_draw_calls: u32,
    pub entity_vertices: u32,
    pub particle_vertices: u32,
    pub gui_draw_calls: u32,
    pub gui_vertices: u32,
    pub staging_bytes_uploaded: u64,
    pub device_memory_allocated_bytes: u64,
    pub device_memory_used_bytes: u64,
    pub vk_allocation_count: u32,
}

/// Aggregated rolling frame-time and FPS statistics for mobile smoothness verification.
#[derive(Debug, Clone, Copy, Default)]
pub struct TelemetrySnapshot {
    pub fps: f32,
    pub avg_frame_ms: f32,
    pub p50_frame_ms: f32,
    pub p95_frame_ms: f32,
    pub p99_frame_ms: f32,
    pub one_percent_low_fps: f32,
    pub frame_jitter_ms: f32,
    pub total_frames: u64,
    pub counters: FrameCounters,
}

/// Zero-allocation rolling frame telemetry tracker (fixed 240-frame ring).
pub struct FrameTelemetry {
    frame_times_ms: Vec<f32>,
    cursor: usize,
    filled: usize,
    total_frames: u64,
    last_frame_start: Option<Instant>,
    scratch_sorted: Vec<f32>,
    last_counters: FrameCounters,
}

impl FrameTelemetry {
    pub fn new(window_size: usize) -> Self {
        let cap = window_size.max(16);
        Self {
            frame_times_ms: vec![0.0; cap],
            cursor: 0,
            filled: 0,
            total_frames: 0,
            last_frame_start: None,
            scratch_sorted: Vec::with_capacity(cap),
            last_counters: FrameCounters::default(),
        }
    }

    pub fn begin_frame(&mut self) {
        self.last_frame_start = Some(Instant::now());
    }

    pub fn end_frame(&mut self, counters: FrameCounters) -> f32 {
        let elapsed_ms = self
            .last_frame_start
            .map(|t| t.elapsed().as_secs_f64() * 1000.0)
            .unwrap_or(0.0) as f32;
        self.record_sample(elapsed_ms, counters);
        elapsed_ms
    }

    pub fn record_sample(&mut self, frame_ms: f32, counters: FrameCounters) {
        let cap = self.frame_times_ms.len();
        self.frame_times_ms[self.cursor] = frame_ms.max(0.0001);
        self.cursor = (self.cursor + 1) % cap;
        if self.filled < cap {
            self.filled += 1;
        }
        self.total_frames += 1;
        self.last_counters = counters;
    }

    pub fn snapshot(&mut self) -> TelemetrySnapshot {
        if self.filled == 0 {
            return TelemetrySnapshot::default();
        }
        self.scratch_sorted.clear();
        self.scratch_sorted
            .extend_from_slice(&self.frame_times_ms[..self.filled]);
        self.scratch_sorted
            .sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));

        let n = self.scratch_sorted.len();
        let sum: f32 = self.scratch_sorted.iter().sum();
        let avg = sum / n as f32;

        let variance: f32 = self
            .scratch_sorted
            .iter()
            .map(|&v| {
                let d = v - avg;
                d * d
            })
            .sum::<f32>()
            / n as f32;

        let percentile = |p: f32| -> f32 {
            let idx = ((n as f32 - 1.0) * p).round().clamp(0.0, (n - 1) as f32) as usize;
            self.scratch_sorted[idx]
        };

        let p50 = percentile(0.50);
        let p95 = percentile(0.95);
        let p99 = percentile(0.99);

        TelemetrySnapshot {
            fps: if avg > 0.0 { 1000.0 / avg } else { 0.0 },
            avg_frame_ms: avg,
            p50_frame_ms: p50,
            p95_frame_ms: p95,
            p99_frame_ms: p99,
            one_percent_low_fps: if p99 > 0.0 { 1000.0 / p99 } else { 0.0 },
            frame_jitter_ms: variance.sqrt(),
            total_frames: self.total_frames,
            counters: self.last_counters,
        }
    }
}
