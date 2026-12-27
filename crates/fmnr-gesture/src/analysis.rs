//! 单帧分析：先找并**清掉**人脸区域，再只从干净的像素里找手。
//!
//! 原则：
//! - 只在本进程内存里处理缩小后的帧，不存盘、不传输、不显示画面；
//! - 不调用任何人脸识别/人脸特征/身份模型，只把“像脸的大块肤色区域”当成隐私区擦除；
//! - 对外只返回手掌状态、归一化位置和置信度这几个标量。

use std::f32::consts::PI;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HandState {
    None,
    Open,
    Fist,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct FrameScan {
    pub state: HandState,
    /// 已按照镜子方向翻转：手往右移，x 增大。
    pub x: f32,
    pub y: f32,
    pub confidence: f32,
    pub face_masked: bool,
    pub hand_found: bool,
}

impl Default for FrameScan {
    fn default() -> Self {
        Self {
            state: HandState::None,
            x: 0.5,
            y: 0.5,
            confidence: 0.0,
            face_masked: false,
            hand_found: false,
        }
    }
}

#[derive(Clone, Copy, Default)]
struct Comp {
    minx: usize,
    miny: usize,
    maxx: usize,
    maxy: usize,
    area: usize,
    sx: usize,
    sy: usize,
}

impl Comp {
    fn width(&self) -> usize {
        self.maxx - self.minx + 1
    }
    fn height(&self) -> usize {
        self.maxy - self.miny + 1
    }
    fn cx(&self) -> f32 {
        self.sx as f32 / self.area.max(1) as f32
    }
    fn cy(&self) -> f32 {
        self.sy as f32 / self.area.max(1) as f32
    }
}

/// 可复用的分析器，固定 160×120 左右的小帧，稳态只占几十 KB。
pub struct FrameAnalyzer {
    pub width: usize,
    pub height: usize,
    skin: Vec<bool>,
    labels: Vec<u32>,
    stack: Vec<usize>,
    comps: Vec<Comp>,
    pixels: Vec<usize>,
    boundary: Vec<(i32, i32)>,
    radial: [f32; 48],
}

impl FrameAnalyzer {
    pub fn new(width: usize, height: usize) -> Self {
        let n = width * height;
        Self {
            width,
            height,
            skin: vec![false; n],
            labels: vec![0; n],
            stack: Vec::with_capacity(1024),
            comps: Vec::with_capacity(16),
            pixels: Vec::with_capacity(4096),
            boundary: Vec::with_capacity(512),
            radial: [0.0; 48],
        }
    }

    /// 处理一帧 RGB；返回前会把工作缓冲里的人脸矩形像素清零。
    pub fn analyze(&mut self, rgb: &mut [u8], sensitivity: f32) -> FrameScan {
        let (w, h) = (self.width, self.height);
        let n = w * h;
        if w < 8 || h < 8 || rgb.len() < n * 3 {
            return FrameScan::default();
        }
        let sens = sensitivity.clamp(0.5, 1.6);

        // 1. 肤色候选（YCbCr 粗筛，不做任何身份/五官识别）。
        for (i, px) in rgb.as_chunks::<3>().0.iter().take(n).enumerate() {
            let (r, g, b) = (px[0] as i32, px[1] as i32, px[2] as i32);
            let y = (77 * r + 150 * g + 29 * b) >> 8;
            let cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8);
            let cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8);
            self.skin[i] = y > 36 && (77..=127).contains(&cb) && (133..=173).contains(&cr);
        }

        // 2. 找最像“位于画面上半部中央的脸形大色块”，只用来做隐私遮挡。
        self.label_components();
        let mut face: Option<Comp> = None;
        for c in &self.comps {
            let cw = c.width() as f32;
            let ch = c.height() as f32;
            let aspect = cw / ch.max(1.0);
            let fill = c.area as f32 / (cw * ch).max(1.0);
            let cx = c.cx();
            let cy = c.cy();
            if c.area < (n / 120).max(48)
                || cy > h as f32 * 0.62
                || (cx - w as f32 * 0.5).abs() > w as f32 * 0.30
                || !(0.45..=2.0).contains(&aspect)
                || fill < 0.35
            {
                continue;
            }
            if face.map(|f| c.area > f.area).unwrap_or(true) {
                face = Some(*c);
            }
        }

        let mut face_masked = false;
        if let Some(f) = face {
            let pad_x = (f.width() as f32 * 0.18).ceil() as usize;
            let pad_y = (f.height() as f32 * 0.18).ceil() as usize;
            let x0 = f.minx.saturating_sub(pad_x);
            let y0 = f.miny.saturating_sub(pad_y);
            let x1 = (f.maxx + pad_x).min(w - 1);
            let y1 = (f.maxy + pad_y).min(h - 1);
            // 把隐私区从工作帧里直接抹掉（置黑），并从肤色掩码里剔除。
            for y in y0..=y1 {
                let row = y * w;
                for x in x0..=x1 {
                    let i = row + x;
                    self.skin[i] = false;
                    rgb[i * 3..i * 3 + 3].fill(0);
                }
            }
            face_masked = true;
        }

        // 3. 在清掉人脸后的像素里重新找连通块，最大的合格块当作手。
        self.label_components();
        let min_area = ((n as f32 * 0.006 / sens).round() as usize).max(32);
        let max_area = (n as f32 * 0.45) as usize;
        let mut chosen: Option<(usize, Comp)> = None;
        for (i, c) in self.comps.iter().enumerate() {
            if c.area < min_area || c.area > max_area {
                continue;
            }
            let aspect = c.width() as f32 / c.height().max(1) as f32;
            if !(0.2..=3.2).contains(&aspect) {
                continue;
            }
            if chosen.map(|(_, best)| c.area > best.area).unwrap_or(true) {
                chosen = Some((i + 1, *c));
            }
        }
        let Some((label, comp)) = chosen else {
            return FrameScan {
                face_masked,
                ..Default::default()
            };
        };

        // 4. 收集该连通块的像素与边界点。
        self.pixels.clear();
        self.boundary.clear();
        for y in 0..h {
            let row = y * w;
            for x in 0..w {
                let i = row + x;
                if self.labels[i] != label as u32 {
                    continue;
                }
                self.pixels.push(i);
                let edge = x == 0
                    || y == 0
                    || x + 1 == w
                    || y + 1 == h
                    || self.labels[i - 1] != label as u32
                    || self.labels[i + 1] != label as u32
                    || self.labels[i - w] != label as u32
                    || self.labels[i + w] != label as u32;
                if edge {
                    self.boundary.push((x as i32, y as i32));
                }
            }
        }

        let area = self.pixels.len() as f32;
        let bw = comp.width() as f32;
        let bh = comp.height() as f32;
        let fill = area / (bw * bh).max(1.0);
        let solidity = self.solidity(area);
        let peaks = self.radial_peaks(comp.cx(), comp.cy(), sens);
        let aspect = bw / bh.max(1.0);

        let mut state = HandState::None;
        let mut confidence = 0.0f32;
        if peaks >= 2 && solidity < 0.84 - (sens - 1.0).min(0.0) * 0.04 && aspect < 2.3 {
            state = HandState::Open;
            confidence = (0.35 + (peaks as f32) * 0.12 + (0.84 - solidity).max(0.0)).min(1.0);
        } else if solidity < 0.74 && aspect < 1.9 && fill < 0.62 {
            state = HandState::Open;
            confidence = 0.6;
        } else if solidity >= 0.80 && fill >= 0.48 && aspect < 1.8 && peaks <= 2 {
            state = HandState::Fist;
            confidence = (0.55 + (solidity - 0.78) * 1.2).clamp(0.5, 1.0);
        }

        FrameScan {
            state,
            x: (1.0 - comp.cx() / w as f32).clamp(0.02, 0.98),
            y: (comp.cy() / h as f32).clamp(0.02, 0.98),
            confidence,
            face_masked,
            hand_found: state != HandState::None,
        }
    }

    fn label_components(&mut self) {
        let n = self.width * self.height;
        self.labels.fill(0);
        self.comps.clear();
        let w = self.width;
        let h = self.height;
        for start in 0..n {
            if !self.skin[start] || self.labels[start] != 0 {
                continue;
            }
            let id = self.comps.len() as u32 + 1;
            let mut c = Comp {
                minx: usize::MAX,
                miny: usize::MAX,
                maxx: 0,
                maxy: 0,
                ..Default::default()
            };
            self.stack.clear();
            self.stack.push(start);
            self.labels[start] = id;
            while let Some(i) = self.stack.pop() {
                let x = i % w;
                let y = i / w;
                c.area += 1;
                c.sx += x;
                c.sy += y;
                c.minx = c.minx.min(x);
                c.miny = c.miny.min(y);
                c.maxx = c.maxx.max(x);
                c.maxy = c.maxy.max(y);
                let mut push = |j: usize| {
                    if self.skin[j] && self.labels[j] == 0 {
                        self.labels[j] = id;
                        self.stack.push(j);
                    }
                };
                if x > 0 {
                    push(i - 1);
                }
                if x + 1 < w {
                    push(i + 1);
                }
                if y > 0 {
                    push(i - w);
                }
                if y + 1 < h {
                    push(i + w);
                }
            }
            self.comps.push(c);
        }
    }

    /// 边界点凸包面积 / 实像素面积：张开的手指缝让凸包虚高，握拳接近 1。
    fn solidity(&mut self, area: f32) -> f32 {
        if self.boundary.len() < 3 {
            return 1.0;
        }
        let mut pts = self.boundary.clone();
        pts.sort_unstable();
        pts.dedup();
        let mut hull: Vec<(i32, i32)> = Vec::with_capacity(pts.len() * 2);
        let cross = |o: (i32, i32), a: (i32, i32), b: (i32, i32)| -> i64 {
            (a.0 - o.0) as i64 * (b.1 - o.1) as i64 - (a.1 - o.1) as i64 * (b.0 - o.0) as i64
        };
        for &p in &pts {
            while hull.len() >= 2 && cross(hull[hull.len() - 2], hull[hull.len() - 1], p) <= 0 {
                hull.pop();
            }
            hull.push(p);
        }
        let lower = hull.len() + 1;
        for &p in pts.iter().rev().skip(1) {
            while hull.len() >= lower && cross(hull[hull.len() - 2], hull[hull.len() - 1], p) <= 0 {
                hull.pop();
            }
            hull.push(p);
        }
        hull.pop();
        if hull.len() < 3 {
            return 1.0;
        }
        let mut twice = 0.0f64;
        for k in 0..hull.len() {
            let a = hull[k];
            let b = hull[(k + 1) % hull.len()];
            twice += a.0 as f64 * b.1 as f64 - b.0 as f64 * a.1 as f64;
        }
        let hull_area = (twice.abs() * 0.5) as f32;
        (area / hull_area.max(area)).clamp(0.0, 1.0)
    }

    /// 以质心为中心做 48 格径向扫描，数伸出去的手指峰。
    fn radial_peaks(&mut self, cx: f32, cy: f32, sens: f32) -> u8 {
        self.radial.fill(0.0);
        for &(x, y) in &self.boundary {
            let dx = x as f32 - cx;
            let dy = y as f32 - cy;
            let r = (dx * dx + dy * dy).sqrt();
            let mut ang = dy.atan2(dx);
            if ang < 0.0 {
                ang += 2.0 * PI;
            }
            let bin = ((ang / (2.0 * PI)) * 48.0) as usize % 48;
            if r > self.radial[bin] {
                self.radial[bin] = r;
            }
        }
        let mut sum = 0.0;
        let mut count = 0.0;
        for r in self.radial {
            if r > 0.0 {
                sum += r;
                count += 1.0;
            }
        }
        if count < 8.0 {
            return 0;
        }
        let threshold = (sum / count) * (1.16 + (1.0 - sens).max(0.0) * 0.06);
        let high: Vec<bool> = self.radial.iter().map(|&r| r > threshold).collect();
        if high.iter().all(|&b| b) || high.iter().all(|&b| !b) {
            return 0;
        }
        // 从最低谷作为起点，数环形的 high 段。
        let start = high.iter().position(|&b| !b).unwrap_or(0);
        let mut runs = 0u8;
        let mut in_run = false;
        for k in 0..48 {
            let b = high[(start + k) % 48];
            if b && !in_run {
                runs = runs.saturating_add(1);
            }
            in_run = b;
        }
        runs
    }
}

/// 一次性便捷入口（运行时用 [`FrameAnalyzer`] 复用缓冲）。
pub fn analyze_rgb(rgb: &mut [u8], width: usize, height: usize, sensitivity: f32) -> FrameScan {
    let mut a = FrameAnalyzer::new(width, height);
    a.analyze(rgb, sensitivity)
}

#[cfg(test)]
mod tests {
    use super::*;

    const W: usize = 160;
    const H: usize = 120;
    const SKIN: [u8; 3] = [226, 174, 142];

    fn canvas() -> Vec<u8> {
        vec![18u8; W * H * 3]
    }

    fn rect(img: &mut [u8], x0: i32, y0: i32, x1: i32, y1: i32) {
        for y in y0.max(0)..y1.min(H as i32) {
            for x in x0.max(0)..x1.min(W as i32) {
                let i = (y as usize * W + x as usize) * 3;
                img[i..i + 3].copy_from_slice(&SKIN);
            }
        }
    }

    fn ellipse(img: &mut [u8], cx: i32, cy: i32, rx: i32, ry: i32) {
        for y in (cy - ry).max(0)..(cy + ry).min(H as i32) {
            for x in (cx - rx).max(0)..(cx + rx).min(W as i32) {
                let dx = (x - cx) as f32 / rx as f32;
                let dy = (y - cy) as f32 / ry as f32;
                if dx * dx + dy * dy <= 1.0 {
                    let i = (y as usize * W + x as usize) * 3;
                    img[i..i + 3].copy_from_slice(&SKIN);
                }
            }
        }
    }

    fn draw_face(img: &mut [u8]) {
        ellipse(img, 80, 34, 18, 23);
        rect(img, 68, 55, 92, 74); // 脖子
    }

    fn draw_open_hand(img: &mut [u8], cx: i32, cy: i32) {
        rect(img, cx - 12, cy - 4, cx + 12, cy + 14); // 手掌
        rect(img, cx - 16, cy - 22, cx - 12, cy - 2); // 拇指
        rect(img, cx - 10, cy - 30, cx - 6, cy - 4);
        rect(img, cx - 3, cy - 35, cx + 1, cy - 4);
        rect(img, cx + 4, cy - 31, cx + 8, cy - 4);
        rect(img, cx + 11, cy - 24, cx + 15, cy - 4);
    }

    fn draw_fist(img: &mut [u8], cx: i32, cy: i32) {
        ellipse(img, cx, cy, 15, 15);
    }

    #[test]
    fn no_skin_means_no_hand() {
        let mut img = canvas();
        let s = analyze_rgb(&mut img, W, H, 1.0);
        assert_eq!(s.state, HandState::None);
        assert!(!s.face_masked);
        assert!(!s.hand_found);
    }

    #[test]
    fn face_is_scrubbed_and_ignored_as_hand() {
        let mut img = canvas();
        draw_face(&mut img);
        let s = analyze_rgb(&mut img, W, H, 1.0);
        assert!(s.face_masked, "face-like blob should be masked");
        assert_eq!(
            s.state,
            HandState::None,
            "masked face must not become a hand"
        );
        // 脸部中心的工作帧像素必须被清零。
        let i = (34 * W + 80) * 3;
        assert_eq!(&img[i..i + 3], &[0, 0, 0]);
    }

    #[test]
    fn open_palm_is_detected_even_with_face_present() {
        let mut img = canvas();
        draw_face(&mut img);
        draw_open_hand(&mut img, 115, 82);
        let s = analyze_rgb(&mut img, W, H, 1.0);
        assert!(s.face_masked);
        assert!(s.hand_found, "open hand should be found");
        assert_eq!(s.state, HandState::Open, "got {:?}", s);
        assert!(
            s.x < 0.5,
            "mirrored: right-side hand maps to left half, got {}",
            s.x
        );
        assert!(s.y > 0.5);
    }

    #[test]
    fn fist_is_detected() {
        let mut img = canvas();
        draw_fist(&mut img, 60, 85);
        let s = analyze_rgb(&mut img, W, H, 1.0);
        assert_eq!(s.state, HandState::Fist, "got {:?}", s);
        assert!(s.x > 0.5, "left-side hand maps to right half after mirror");
    }

    #[test]
    fn open_and_fist_differ() {
        let mut a = canvas();
        draw_face(&mut a);
        draw_open_hand(&mut a, 115, 82);
        let open = analyze_rgb(&mut a, W, H, 1.0);

        let mut b = canvas();
        draw_face(&mut b);
        draw_fist(&mut b, 115, 82);
        let fist = analyze_rgb(&mut b, W, H, 1.0);
        assert_eq!(open.state, HandState::Open);
        assert_eq!(fist.state, HandState::Fist);
    }

    #[test]
    fn scrub_never_touches_hand_region() {
        let mut img = canvas();
        draw_face(&mut img);
        draw_open_hand(&mut img, 115, 82);
        let _ = analyze_rgb(&mut img, W, H, 1.0);
        let i = (82 * W + 115) * 3;
        assert_eq!(
            &img[i..i + 3],
            &SKIN,
            "hand pixels outside face rect stay intact"
        );
    }
}
