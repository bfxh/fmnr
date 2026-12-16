//! Windows 摄像头采集（Media Foundation，经 nokhwa；只要 320×240 YUYV 小帧）。

use nokhwa::pixel_format::YuyvFormat;
use nokhwa::utils::{
    CameraFormat, CameraIndex, FrameFormat, RequestedFormat, RequestedFormatType, Resolution,
};
use nokhwa::Camera;

use crate::runtime::decode_yuyv_downscale;

pub struct Source {
    camera: Camera,
    name: String,
}

impl Source {
    pub fn open(index: u32) -> Result<Self, String> {
        let desired = CameraFormat::new(Resolution::new(320, 240), FrameFormat::YUYV, 15);
        let format = RequestedFormat::new::<YuyvFormat>(RequestedFormatType::Closest(desired));
        let mut camera =
            Camera::new(CameraIndex::Index(index), format).map_err(|e| clean(&e.to_string()))?;
        camera.open_stream().map_err(|e| clean(&e.to_string()))?;
        let name = camera.info().human_name();
        Ok(Self { camera, name })
    }

    pub fn device_name(&self) -> String {
        self.name.clone()
    }

    pub fn next_frame(&mut self, rgb: &mut [u8]) -> Result<bool, String> {
        let frame = self.camera.frame().map_err(|e| clean(&e.to_string()))?;
        if frame.source_frame_format() != FrameFormat::YUYV {
            return Err("摄像头未提供 YUYV 小帧".into());
        }
        let res = frame.resolution();
        Ok(decode_yuyv_downscale(
            frame.buffer(),
            res.width_x as usize,
            res.height_y as usize,
            rgb,
        ))
    }

    pub fn close(&mut self) {
        let _ = self.camera.stop_stream();
    }
}

fn clean(s: &str) -> String {
    let t = s.trim().replace('\n', " ");
    t.chars().take(120).collect()
}
