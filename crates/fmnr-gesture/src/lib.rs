//! 终的轻量手势核心。
//!
//! - 不依赖模型权重/外部服务，只用几十 KB 的固定缓冲做肤色连通块 + 轮廓分析；
//! - 先遮除人脸区域再找手，画面不显示、不保存、不联网；
//! - 对外只输出 [`GestureEvent`]：张掌抓取、移动、握拳放下、离开隐藏；
//! - 没有摄像头时返回 [`GestureStatus::NoCamera`]，不阻塞文件管理器其它功能。

mod analysis;
#[cfg(not(target_os = "windows"))]
mod capture_ffmpeg;
#[cfg(target_os = "windows")]
mod capture_win;
mod runtime;
mod tracker;

pub use analysis::{analyze_rgb, FrameAnalyzer, FrameScan, HandState};
pub use runtime::{decode_yuyv_downscale, GestureRuntime, GestureStatus};
pub use tracker::{GestureEvent, GestureTracker, TrackerConfig};

/// 默认摄像头序号（0 = 系统第一颗）。
pub const DEFAULT_CAMERA_INDEX: u32 = 0;
