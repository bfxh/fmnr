//! 手势状态机：把逐帧的 掌/拳 结果去抖成稳定的拖拽事件。
//!
//! 语义很简单：**张开手掌 = 抓起并拖动；握拳 = 放下**。
//! 手离开画面约 1 秒就自动隐藏并取消未完成的拖拽（HUD 一起消失）。

use crate::analysis::{FrameScan, HandState};

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum GestureEvent {
    Hover { x: f32, y: f32 },
    Grab { x: f32, y: f32 },
    Move { x: f32, y: f32 },
    Drop { x: f32, y: f32 },
    Hide,
}

#[derive(Clone, Debug)]
pub struct TrackerConfig {
    /// 连续多少帧同一状态才承认（防抖）。
    pub debounce: u8,
    /// 手离开多久后自动隐藏（毫秒）。
    pub hide_ms: u64,
}

impl Default for TrackerConfig {
    fn default() -> Self {
        Self {
            debounce: 3,
            hide_ms: 1000,
        }
    }
}

pub struct GestureTracker {
    cfg: TrackerConfig,
    state: HandState,
    cand: HandState,
    cand_n: u8,
    dragging: bool,
    visible: bool,
    last_seen_ms: u64,
    last_pos: Option<(f32, f32)>,
    smooth: Option<(f32, f32)>,
}

impl GestureTracker {
    pub fn new(cfg: TrackerConfig) -> Self {
        Self {
            cfg: TrackerConfig {
                debounce: cfg.debounce.max(1),
                hide_ms: cfg.hide_ms.max(100),
            },
            state: HandState::None,
            cand: HandState::None,
            cand_n: 0,
            dragging: false,
            visible: false,
            last_seen_ms: 0,
            last_pos: None,
            smooth: None,
        }
    }

    pub fn state(&self) -> HandState {
        self.state
    }

    pub fn is_dragging(&self) -> bool {
        self.dragging
    }

    pub fn update(&mut self, scan: &FrameScan, now_ms: u64) -> Option<GestureEvent> {
        // 状态去抖：连续 debounce 帧才切换。
        if scan.state == self.state {
            self.cand = scan.state;
            self.cand_n = 0;
        } else {
            if scan.state == self.cand {
                self.cand_n = self.cand_n.saturating_add(1);
            } else {
                self.cand = scan.state;
                self.cand_n = 1;
            }
            if self.cand_n >= self.cfg.debounce {
                let prev = self.state;
                self.state = self.cand;
                self.cand_n = 0;
                if self.state == HandState::Fist && self.dragging {
                    // 握拳 = 放下；位置用上一帧手的位置。
                    let (x, y) = self.last_pos.unwrap_or((scan.x, scan.y));
                    self.dragging = false;
                    self.last_pos = None;
                    self.smooth = None;
                    return Some(GestureEvent::Drop { x, y });
                }
                if prev == HandState::Open && self.state == HandState::None {
                    // 张开状态直接丢失：视为取消拖拽，不让文件卡在半空。
                    self.dragging = false;
                    self.last_pos = None;
                    self.smooth = None;
                    self.visible = false;
                    return Some(GestureEvent::Hide);
                }
            }
        }

        // 还在去抖过渡中（还没承认新状态）就先不按旧状态发移动/悬停。
        if scan.state != self.state {
            return None;
        }

        if scan.state == HandState::None {
            if self.visible && now_ms.saturating_sub(self.last_seen_ms) >= self.cfg.hide_ms {
                self.visible = false;
                self.dragging = false;
                self.last_pos = None;
                self.smooth = None;
                return Some(GestureEvent::Hide);
            }
            return None;
        }

        self.last_seen_ms = now_ms;
        let (sx, sy) = match self.smooth {
            Some((px, py)) => (px * 0.55 + scan.x * 0.45, py * 0.55 + scan.y * 0.45),
            None => (scan.x, scan.y),
        };
        self.smooth = Some((sx, sy));
        let pos = (sx, sy);

        match self.state {
            HandState::Open => {
                if !self.dragging {
                    self.dragging = true;
                    self.visible = true;
                    self.last_pos = Some(pos);
                    Some(GestureEvent::Grab { x: sx, y: sy })
                } else {
                    let moved = self
                        .last_pos
                        .map(|(px, py)| (px - sx).abs() + (py - sy).abs() > 0.004)
                        .unwrap_or(true);
                    self.last_pos = Some(pos);
                    if moved {
                        Some(GestureEvent::Move { x: sx, y: sy })
                    } else {
                        None
                    }
                }
            }
            HandState::Fist => {
                // 没在拖拽时的握拳只作为“指针悬停”，不触发点击，避免误操作。
                self.visible = true;
                self.last_pos = Some(pos);
                Some(GestureEvent::Hover { x: sx, y: sy })
            }
            HandState::None => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scan(state: HandState, x: f32, y: f32) -> FrameScan {
        FrameScan {
            state,
            x,
            y,
            confidence: 0.9,
            face_masked: true,
            hand_found: state != HandState::None,
        }
    }

    fn settle(t: &mut GestureTracker, s: FrameScan, now: &mut u64) -> Vec<GestureEvent> {
        let mut out = Vec::new();
        for _ in 0..3 {
            *now += 33;
            if let Some(e) = t.update(&s, *now) {
                out.push(e);
            }
        }
        out
    }

    #[test]
    fn open_grab_move_fist_drop_hide() {
        let mut t = GestureTracker::new(TrackerConfig::default());
        let mut now = 0u64;
        let ev = settle(&mut t, scan(HandState::Open, 0.4, 0.5), &mut now);
        assert!(matches!(ev.first(), Some(GestureEvent::Grab { .. })));
        assert!(t.is_dragging());

        now += 40;
        let mv = t
            .update(&scan(HandState::Open, 0.7, 0.6), now)
            .expect("move event");
        match mv {
            GestureEvent::Move { x, .. } => assert!(x > 0.45),
            other => panic!("expected move, got {other:?}"),
        }

        let drop = settle(&mut t, scan(HandState::Fist, 0.7, 0.6), &mut now);
        match drop.first() {
            Some(GestureEvent::Drop { x, y }) => {
                assert!(*x > 0.45 && *y > 0.5);
            }
            other => panic!("expected drop, got {other:?}"),
        }
        assert!(!t.is_dragging());

        let mut hidden = false;
        for _ in 0..40 {
            now += 40;
            if let Some(GestureEvent::Hide) = t.update(&scan(HandState::None, 0.5, 0.5), now) {
                hidden = true;
                break;
            }
        }
        assert!(hidden, "hand leaving for >1s should hide the overlay");
    }

    #[test]
    fn single_flicker_does_not_trigger() {
        let mut t = GestureTracker::new(TrackerConfig::default());
        let mut now = 0u64;
        assert!(t.update(&scan(HandState::Open, 0.5, 0.5), now).is_none());
        now += 33;
        assert!(t.update(&scan(HandState::None, 0.5, 0.5), now).is_none());
        now += 33;
        assert!(t.update(&scan(HandState::Open, 0.5, 0.5), now).is_none());
        assert!(!t.is_dragging());
    }

    #[test]
    fn hand_vanishing_cancels_drag() {
        let mut t = GestureTracker::new(TrackerConfig {
            debounce: 2,
            hide_ms: 200,
        });
        let mut now = 0u64;
        settle(&mut t, scan(HandState::Open, 0.5, 0.5), &mut now);
        assert!(t.is_dragging());
        let mut events = Vec::new();
        for _ in 0..10 {
            now += 40;
            if let Some(e) = t.update(&scan(HandState::None, 0.5, 0.5), now) {
                events.push(e);
            }
        }
        assert!(events.contains(&GestureEvent::Hide));
        assert!(!t.is_dragging());
    }

    #[test]
    fn fist_without_drag_never_clicks() {
        let mut t = GestureTracker::new(TrackerConfig::default());
        let mut now = 0u64;
        let ev = settle(&mut t, scan(HandState::Fist, 0.5, 0.5), &mut now);
        assert!(ev.iter().all(|e| matches!(e, GestureEvent::Hover { .. })));
        assert!(!t.is_dragging());
    }
}
