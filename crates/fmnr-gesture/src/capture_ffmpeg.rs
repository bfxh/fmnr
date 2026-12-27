//! 非 Windows（Linux/macOS）：用系统已有的 ffmpeg 读 320×240 YUYV 原始帧到管道。
//! 没有 ffmpeg 或没有摄像头就干净地返回错误，退化为“无摄像头”，不阻塞文件管理器。

use std::io::Read;
use std::process::{Child, Command, Stdio};

const SRC_W: usize = 320;
const SRC_H: usize = 240;
const FRAME_BYTES: usize = SRC_W * SRC_H * 2;

pub struct Source {
    child: Child,
    name: String,
}

impl Source {
    pub fn open(index: u32) -> Result<Self, String> {
        let mut cmd = Command::new("ffmpeg");
        cmd.args(["-hide_banner", "-loglevel", "error", "-nostdin"]);
        if cfg!(target_os = "macos") {
            cmd.args(["-f", "avfoundation", "-pixel_format", "yuyv422"])
                .args(["-video_size", "320x240", "-framerate", "15", "-i"])
                .arg(format!("{index}"));
        } else {
            cmd.args([
                "-f",
                "v4l2",
                "-video_size",
                "320x240",
                "-framerate",
                "15",
                "-i",
            ])
            .arg(format!("/dev/video{index}"));
        }
        cmd.args(["-f", "rawvideo", "-pix_fmt", "yuyv422", "-"])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        let child = cmd.spawn().map_err(|e| format!("找不到 ffmpeg：{e}"))?;
        Ok(Self {
            child,
            name: format!("摄像头 {index}"),
        })
    }

    pub fn device_name(&self) -> String {
        self.name.clone()
    }

    pub fn next_frame(&mut self, rgb: &mut [u8]) -> Result<bool, String> {
        let Some(out) = self.child.stdout.as_mut() else {
            return Err("摄像头管道已关闭".into());
        };
        let mut raw = [0u8; FRAME_BYTES];
        out.read_exact(&mut raw)
            .map_err(|e| format!("摄像头已断开：{e}"))?;
        Ok(crate::runtime::decode_yuyv_downscale(
            &raw, SRC_W, SRC_H, rgb,
        ))
    }

    pub fn close(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}
