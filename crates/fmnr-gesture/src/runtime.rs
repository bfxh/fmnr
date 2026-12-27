//! 摄像头运行时：后台线程抓 320×240 YUYV 小帧 → 缩成 160×120 → 清人脸 → 识手。
//! 画面只活在这个线程的复用小缓冲里，每帧处理完立刻清零丢弃，不进 UI、不落盘、不出网。

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use crate::analysis::{FrameAnalyzer, FrameScan};
use crate::tracker::{GestureEvent, GestureTracker, TrackerConfig};

pub(crate) const OUT_W: usize = 160;
pub(crate) const OUT_H: usize = 120;

#[cfg(target_os = "windows")]
mod capture {
    pub use crate::capture_win::Source;
}
#[cfg(not(target_os = "windows"))]
mod capture {
    pub use crate::capture_ffmpeg::Source;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum GestureStatus {
    Starting,
    Running { device: String },
    NoCamera(String),
    Failed(String),
    Stopped,
}

impl GestureStatus {
    pub fn short(&self) -> String {
        match self {
            GestureStatus::Starting => "正在打开摄像头…".into(),
            GestureStatus::Running { device } => format!("摄像头已开启 · {device}"),
            GestureStatus::NoCamera(_) => "没有检测到摄像头 · 已停用，鼠标照常".into(),
            GestureStatus::Failed(_) => "摄像头不可用 · 已停用，鼠标照常".into(),
            GestureStatus::Stopped => "手势已关闭".into(),
        }
    }

    pub fn is_running(&self) -> bool {
        matches!(self, GestureStatus::Running { .. })
    }
}

pub struct GestureRuntime {
    stop: Arc<AtomicBool>,
    join: Option<JoinHandle<()>>,
    events: Arc<Mutex<Vec<GestureEvent>>>,
    status: Arc<Mutex<GestureStatus>>,
    last_scan: Arc<Mutex<FrameScan>>,
}

impl GestureRuntime {
    pub fn start(camera_index: u32, sensitivity: f32) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let events: Arc<Mutex<Vec<GestureEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let status = Arc::new(Mutex::new(GestureStatus::Starting));
        let last_scan = Arc::new(Mutex::new(FrameScan::default()));
        let (stop_c, events_c, status_c, scan_c) = (
            stop.clone(),
            events.clone(),
            status.clone(),
            last_scan.clone(),
        );
        let join = std::thread::Builder::new()
            .name("fmnr-gesture".into())
            .spawn(move || {
                capture_loop(
                    camera_index,
                    sensitivity,
                    stop_c,
                    events_c,
                    status_c,
                    scan_c,
                )
            })
            .ok();
        Self {
            stop,
            join,
            events,
            status,
            last_scan,
        }
    }

    pub fn take_events(&self) -> Vec<GestureEvent> {
        if let Ok(mut g) = self.events.lock() {
            std::mem::take(&mut *g)
        } else {
            Vec::new()
        }
    }

    pub fn status(&self) -> GestureStatus {
        self.status
            .lock()
            .map(|g| g.clone())
            .unwrap_or_else(|_| GestureStatus::Failed("状态锁坏了".into()))
    }

    pub fn last_scan(&self) -> FrameScan {
        self.last_scan.lock().map(|g| *g).unwrap_or_default()
    }

    pub fn stop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(j) = self.join.take() {
            let _ = j.join();
        }
    }
}

impl Drop for GestureRuntime {
    fn drop(&mut self) {
        self.stop();
    }
}

fn set_status(slot: &Arc<Mutex<GestureStatus>>, s: GestureStatus) {
    if let Ok(mut g) = slot.lock() {
        *g = s;
    }
}

fn capture_loop(
    camera_index: u32,
    sensitivity: f32,
    stop: Arc<AtomicBool>,
    events: Arc<Mutex<Vec<GestureEvent>>>,
    status: Arc<Mutex<GestureStatus>>,
    last_scan: Arc<Mutex<FrameScan>>,
) {
    let mut source = match capture::Source::open(camera_index) {
        Ok(s) => s,
        Err(e) => {
            set_status(&status, GestureStatus::NoCamera(clean_err(&e)));
            return;
        }
    };
    set_status(
        &status,
        GestureStatus::Running {
            device: source.device_name(),
        },
    );

    let mut analyzer = FrameAnalyzer::new(OUT_W, OUT_H);
    let mut tracker = GestureTracker::new(TrackerConfig::default());
    let mut rgb = vec![0u8; OUT_W * OUT_H * 3];
    let started = Instant::now();
    let mut errors = 0u32;
    let mut exit_status = GestureStatus::Stopped;

    while !stop.load(Ordering::Relaxed) {
        match source.next_frame(&mut rgb) {
            Ok(true) => {
                errors = 0;
                let scan = analyzer.analyze(&mut rgb, sensitivity);
                let now = started.elapsed().as_millis() as u64;
                if let Some(ev) = tracker.update(&scan, now) {
                    if let Ok(mut g) = events.lock() {
                        if g.len() < 64 {
                            g.push(ev);
                        }
                    }
                }
                if let Ok(mut g) = last_scan.lock() {
                    *g = scan;
                }
            }
            Ok(false) => {}
            Err(e) => {
                errors += 1;
                if errors >= 20 {
                    exit_status = GestureStatus::Failed(clean_err(&e));
                    break;
                }
                std::thread::sleep(Duration::from_millis(30));
            }
        }
        // 隐私：工作帧用完马上清空，不在内存里留下任何画面（包括已抹掉的人脸区以外内容）。
        rgb.fill(0);
        // 摄像头给多快都不追高帧率；15fps 对拖拽足够，CPU 更省。
        std::thread::sleep(Duration::from_millis(20));
    }
    source.close();
    rgb.fill(0);
    // 失败/无设备原因不能被退出时的 Stopped 盖掉；只有正常停止才写 Stopped。
    set_status(&status, exit_status);
}

fn clean_err(s: &str) -> String {
    let t = s.trim().replace('\n', " ");
    if t.len() > 120 {
        t.chars().take(120).collect()
    } else {
        t
    }
}

/// YUYV(4:2:2) → 160×120 RGB 最近邻下采样（直接按目标像素读采样点，不生成中间大图）。
pub fn decode_yuyv_downscale(src: &[u8], sw: usize, sh: usize, out: &mut [u8]) -> bool {
    if sw < 2 || sh < 2 || src.len() < sw * sh * 2 || out.len() < OUT_W * OUT_H * 3 {
        return false;
    }
    for oy in 0..OUT_H {
        let sy = oy * sh / OUT_H;
        let row = sy * sw;
        for ox in 0..OUT_W {
            let sx = ox * sw / OUT_W;
            let pair = row + (sx & !1);
            let base = pair * 2;
            if base + 3 >= src.len() {
                continue;
            }
            let y = src[base] as f32;
            let u = src[base + 1] as f32 - 128.0;
            let v = src[base + 3] as f32 - 128.0;
            let r = (y + 1.402 * v).clamp(0.0, 255.0) as u8;
            let g = (y - 0.344_136 * u - 0.714_136 * v).clamp(0.0, 255.0) as u8;
            let b = (y + 1.772 * u).clamp(0.0, 255.0) as u8;
            let o = (oy * OUT_W + ox) * 3;
            out[o] = r;
            out[o + 1] = g;
            out[o + 2] = b;
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn yuyv_decoder_rejects_short_buffers() {
        let mut out = vec![0u8; OUT_W * OUT_H * 3];
        assert!(!decode_yuyv_downscale(&[0u8; 4], 2, 2, &mut out));
        assert!(decode_yuyv_downscale(&[128u8; 4 * 4 * 2], 4, 4, &mut out));
    }

    #[test]
    fn yuyv_decoder_converts_white() {
        // Y=235,U=V=128 → 接近白色
        let mut src = vec![128u8; 16 * 16 * 2];
        for i in (0..src.len()).step_by(2) {
            src[i] = 235;
        }
        let mut out = vec![0u8; OUT_W * OUT_H * 3];
        assert!(decode_yuyv_downscale(&src, 16, 16, &mut out));
        assert!(out[0] > 220 && out[1] > 220 && out[2] > 220);
    }
}
