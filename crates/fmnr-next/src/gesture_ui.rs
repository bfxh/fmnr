//! 摄像头手势在 zhong 里的那一层：
//! - 张掌抓起当前选中的文件并随手指针移动，握拳放下；
//! - 只在文件夹行上放下才生效，默认复制（原文件不动），避免误触丢文件；
//! - 手离开画面或放下后，指针与提示（HUD）立即消失；
//! - 不显示摄像头画面；没有摄像头就在设置里说明并自动停用，不阻塞其它功能。

use eframe::egui;
use fmnr_gesture::{GestureEvent, GestureRuntime, GestureStatus};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use crate::model::GestureConfig;
use crate::theme;

pub struct DropTarget {
    pub rect: egui::Rect,
    pub path: PathBuf,
    pub name: String,
}

struct DragState {
    path: PathBuf,
    name: String,
    from: PathBuf,
    copy: bool,
}

pub struct GestureUi {
    runtime: Option<GestureRuntime>,
    started_for: Option<f32>,
    status: GestureStatus,
    pointer: Option<egui::Pos2>,
    drag: Option<DragState>,
    notice: Option<String>,
    last_warn: Option<Instant>,
}

impl Default for GestureUi {
    fn default() -> Self {
        Self {
            runtime: None,
            started_for: None,
            status: GestureStatus::Stopped,
            pointer: None,
            drag: None,
            notice: None,
            last_warn: None,
        }
    }
}

impl GestureUi {
    pub fn status_text(&self, cfg: &GestureConfig) -> String {
        if !cfg.enabled {
            "未开启".into()
        } else {
            self.status.short()
        }
    }

    pub fn take_notice(&mut self) -> Option<String> {
        self.notice.take()
    }

    /// 每帧调用：同步摄像头开关、消费手势事件并执行放下动作。
    /// 返回 true 表示当前目录内容发生变化，需要刷新列表。
    pub fn tick(
        &mut self,
        ctx: &egui::Context,
        cfg: &GestureConfig,
        selected: Option<PathBuf>,
        targets: &[DropTarget],
    ) -> bool {
        if !cfg.enabled {
            if self.runtime.is_some() {
                if let Some(mut r) = self.runtime.take() {
                    r.stop();
                }
            }
            self.started_for = None;
            self.pointer = None;
            self.drag = None;
            if self.status != GestureStatus::Stopped {
                self.status = GestureStatus::Stopped;
            }
            return false;
        }
        if self.runtime.is_none() || self.started_for != Some(cfg.sensitivity) {
            if let Some(mut old) = self.runtime.take() {
                old.stop();
            }
            self.runtime = Some(GestureRuntime::start(
                fmnr_gesture::DEFAULT_CAMERA_INDEX,
                cfg.sensitivity,
            ));
            self.started_for = Some(cfg.sensitivity);
            self.status = GestureStatus::Starting;
        }
        let events = self
            .runtime
            .as_ref()
            .map(|r| r.take_events())
            .unwrap_or_default();
        if let Some(r) = &self.runtime {
            let s = r.status();
            if s != self.status {
                self.status = s;
            }
        }
        if self.status.is_running() {
            let has_pointer = self.pointer.is_some();
            ctx.request_repaint_after(if has_pointer {
                Duration::from_millis(33)
            } else {
                Duration::from_millis(90)
            });
        } else if matches!(self.status, GestureStatus::Starting) {
            // 摄像头线程打开设备/报无设备是异步的：轮询几次，状态一稳定就停，不空转。
            ctx.request_repaint_after(Duration::from_millis(120));
        }

        let rect = ctx.screen_rect();
        let mut changed = false;
        for ev in events {
            if self.apply_event(ev, cfg, selected.as_deref(), targets, rect) {
                changed = true;
            }
        }
        changed
    }

    /// 应用手机经中转站发来的手势事件（不依赖电脑本机摄像头，也不需要电脑端开启本机手势）。
    pub fn apply_remote(
        &mut self,
        ctx: &egui::Context,
        cfg: &GestureConfig,
        selected: Option<PathBuf>,
        targets: &[DropTarget],
        events: Vec<GestureEvent>,
    ) -> bool {
        if events.is_empty() {
            return false;
        }
        let rect = ctx.screen_rect();
        let mut changed = false;
        for ev in events {
            if self.apply_event(ev, cfg, selected.as_deref(), targets, rect) {
                changed = true;
            }
        }
        ctx.request_repaint();
        changed
    }

    fn apply_event(
        &mut self,
        ev: GestureEvent,
        cfg: &GestureConfig,
        selected: Option<&Path>,
        targets: &[DropTarget],
        rect: egui::Rect,
    ) -> bool {
        let to_pos = |x: f32, y: f32| {
            egui::pos2(
                rect.left() + x * rect.width(),
                rect.top() + y * rect.height(),
            )
        };
        let mut changed = false;
        match ev {
            GestureEvent::Hover { x, y } => {
                self.pointer = Some(to_pos(x, y));
            }
            GestureEvent::Grab { x, y } => {
                let pos = to_pos(x, y);
                self.pointer = Some(pos);
                if let Some(file) = selected {
                    let name = file
                        .file_name()
                        .map(|n| n.to_string_lossy().into_owned())
                        .unwrap_or_else(|| "文件".into());
                    let from = file.parent().unwrap_or(Path::new(".")).to_path_buf();
                    self.drag = Some(DragState {
                        path: file.to_path_buf(),
                        name,
                        from,
                        copy: cfg.copy,
                    });
                } else {
                    self.drag = None;
                    let now = Instant::now();
                    let first = self
                        .last_warn
                        .map(|t| now.duration_since(t) > Duration::from_secs(2))
                        .unwrap_or(true);
                    if first {
                        self.last_warn = Some(now);
                        self.notice = Some("手势：先在列表里选中一个文件".into());
                    }
                }
            }
            GestureEvent::Move { x, y } => {
                self.pointer = Some(to_pos(x, y));
            }
            GestureEvent::Drop { x, y } => {
                let pos = to_pos(x, y);
                self.pointer = None;
                if let Some(drag) = self.drag.take() {
                    let target = targets.iter().find(|t| {
                        t.rect.contains(pos) && t.path != drag.from && t.path != drag.path
                    });
                    if let Some(t) = target {
                        match place_file(&drag, &t.path) {
                            Ok(()) => {
                                changed = true;
                                self.notice = Some(format!(
                                    "手势已{}到 {}",
                                    if drag.copy { "复制" } else { "移动" },
                                    t.name
                                ));
                            }
                            Err(e) => {
                                self.notice = Some(format!("手势放置失败：{e}"));
                            }
                        }
                    } else {
                        self.notice = Some("手势：没有放到文件夹上，已取消".into());
                    }
                }
            }
            GestureEvent::Hide => {
                self.pointer = None;
                self.drag = None;
            }
        }
        changed
    }

    /// 画虚拟指针、拖拽卡片与目标文件夹高亮；无手指时什么都不画。
    pub fn draw(&self, ctx: &egui::Context, targets: &[DropTarget]) {
        let Some(pos) = self.pointer else { return };
        let layer =
            egui::LayerId::new(egui::Order::Foreground, egui::Id::new("fmnr-gesture-marks"));
        let painter = ctx.layer_painter(layer);
        if let Some(d) = &self.drag {
            if let Some(t) = targets
                .iter()
                .find(|t| t.rect.contains(pos) && t.path != d.from && t.path != d.path)
            {
                painter.rect_stroke(
                    t.rect.shrink(2.0),
                    5.0,
                    egui::Stroke::new(1.5_f32, theme::ACCENT),
                    egui::StrokeKind::Inside,
                );
            }
        }
        painter.circle_filled(pos, 5.0, theme::ACCENT);
        painter.circle_stroke(pos, 5.0, egui::Stroke::new(1.5_f32, egui::Color32::WHITE));
        let text = match &self.drag {
            Some(d) => format!("{} · 握拳放下", crate::util::ellipsis(&d.name, 22)),
            None => "张开手掌抓取".to_string(),
        };
        egui::Area::new(egui::Id::new("fmnr-gesture-hud"))
            .order(egui::Order::Foreground)
            .fixed_pos(pos + egui::Vec2::new(12.0, 14.0))
            .interactable(false)
            .show(ctx, |ui| {
                egui::Frame::new()
                    .fill(theme::SURFACE)
                    .stroke(egui::Stroke::new(1.0_f32, theme::HAIRLINE))
                    .corner_radius(12.0)
                    .inner_margin(egui::Margin::symmetric(10, 5))
                    .show(ui, |ui| {
                        ui.label(egui::RichText::new(text).size(11.5).color(
                            if self.drag.is_some() {
                                theme::ACCENT
                            } else {
                                theme::MUTED
                            },
                        ));
                    });
            });
    }
}

fn place_file(drag: &DragState, dir: &Path) -> Result<(), String> {
    if !dir.is_dir() {
        return Err("目标不是文件夹".into());
    }
    if !drag.path.is_file() {
        return Err("只能拖文件，不能拖文件夹".into());
    }
    let dest = unique_dest(dir, &drag.name);
    if drag.copy {
        std::fs::copy(&drag.path, &dest).map_err(|e| e.to_string())?;
    } else {
        if std::fs::rename(&drag.path, &dest).is_err() {
            std::fs::copy(&drag.path, &dest).map_err(|e| e.to_string())?;
            std::fs::remove_file(&drag.path).map_err(|e| e.to_string())?;
        }
    }
    Ok(())
}

fn unique_dest(dir: &Path, name: &str) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    let p = Path::new(name);
    let stem = p
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| name.to_string());
    let ext = p
        .extension()
        .map(|e| format!(".{}", e.to_string_lossy()))
        .unwrap_or_default();
    for n in 2..10_000 {
        let cand = dir.join(format!("{stem}-{n}{ext}"));
        if !cand.exists() {
            return cand;
        }
    }
    dir.join(format!("{stem}-copy{ext}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unique_dest_keeps_extension() {
        let dir = std::env::temp_dir().join(format!("fmnr-gest-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.txt"), b"1").unwrap();
        assert_eq!(unique_dest(&dir, "a.txt").file_name().unwrap(), "a-2.txt");
        std::fs::write(dir.join("a-2.txt"), b"2").unwrap();
        assert_eq!(unique_dest(&dir, "a.txt").file_name().unwrap(), "a-3.txt");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn gesture_copy_does_not_touch_source() {
        let root = std::env::temp_dir().join(format!("fmnr-gest-copy-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let src_dir = root.join("src");
        let dst_dir = root.join("dst");
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();
        let src = src_dir.join("note.txt");
        std::fs::write(&src, b"hello").unwrap();
        let drag = DragState {
            path: src.clone(),
            name: "note.txt".into(),
            from: src_dir.clone(),
            copy: true,
        };
        place_file(&drag, &dst_dir).unwrap();
        assert!(src.exists());
        assert_eq!(std::fs::read(dst_dir.join("note.txt")).unwrap(), b"hello");
        let _ = std::fs::remove_dir_all(&root);
    }
}
