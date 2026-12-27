//! 「白瓷」主题：纯白画布、冷灰分块、墨色字、一条朱砂点睛。
//!
//! 设计约束只有三条：不透明（透明窗口 + 亚克力会把字拖糊）、
//! 发丝线（1px，全部落在整数像素上）、只留一个强调色。

use eframe::egui::{
    self, Color32, CornerRadius, FontData, FontFamily, FontId, Stroke, TextStyle, Vec2, Visuals,
};

/// 画布：纯白。不做暖黄纸色——大面积看起来发灰。
pub const CANVAS: Color32 = Color32::from_rgb(255, 255, 255);
/// 侧栏 / 状态栏：极浅冷灰，只用来分区块，不抢内容。
pub const PANEL: Color32 = Color32::from_rgb(246, 247, 249);
/// 卡片 / 输入框底。
pub const SURFACE: Color32 = Color32::from_rgb(255, 255, 255);
pub const INK: Color32 = Color32::from_rgb(23, 25, 28);
pub const MUTED: Color32 = Color32::from_rgb(106, 112, 122);
pub const FAINT: Color32 = Color32::from_rgb(158, 164, 174);
pub const HAIRLINE: Color32 = Color32::from_rgb(230, 232, 236);
pub const HOVER: Color32 = Color32::from_rgb(243, 245, 248);
pub const SELECTED: Color32 = Color32::from_rgb(232, 238, 247);
/// 朱砂：唯一的暖色，只用于当前页签、选中条、正在进行的动作。
pub const ACCENT: Color32 = Color32::from_rgb(196, 62, 48);
pub const ACCENT_SOFT: Color32 = Color32::from_rgb(250, 235, 231);
pub const WARN: Color32 = Color32::from_rgb(156, 106, 32);
/// 文件夹 / 普通文件图标的底色（冷灰）。
pub const ICON_DIR: Color32 = Color32::from_rgb(219, 226, 236);
pub const ICON_FILE: Color32 = Color32::from_rgb(236, 239, 243);

pub const ROW_H: f32 = 32.0;
pub const HEADER_H: f32 = 28.0;
pub const TAB_H: f32 = 32.0;
pub const BAR_H: f32 = 44.0;
pub const SIDEBAR_W: f32 = 200.0;
pub const PREVIEW_W: f32 = 320.0;

const CJK_CANDIDATES: &[&str] = &[
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\Deng.ttf",
    r"C:\Windows\Fonts\simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJKsc-Regular.otf",
    "/System/Library/Fonts/PingFang.ttc",
];

/// 装系统 CJK 字体。返回装上的路径；`None` = 中文会变豆腐块，调用方要在界面上说。
pub fn install_fonts(ctx: &egui::Context) -> Option<String> {
    let path = CJK_CANDIDATES
        .iter()
        .find(|p| std::path::Path::new(p).is_file())?;
    let bytes = std::fs::read(path).ok()?;
    let mut fonts = egui::FontDefinitions::default();
    fonts.font_data.insert(
        "sys".to_owned(),
        std::sync::Arc::new(FontData::from_owned(bytes)),
    );
    // 放在族首而不是族尾：默认的 Ubuntu-Light 太细，14px 下本来就发虚，
    // 混排时中英文粗细还会跳。Noto Sans / 微软雅黑的 Regular 更整齐。
    for family in [FontFamily::Proportional, FontFamily::Monospace] {
        let list = fonts.families.entry(family).or_default();
        list.insert(0, "sys".to_owned());
    }
    ctx.set_fonts(fonts);
    Some((*path).to_owned())
}

pub fn apply(ctx: &egui::Context) {
    let mut style = (*ctx.style()).clone();
    style.visuals = Visuals::light();
    let v = &mut style.visuals;
    v.panel_fill = CANVAS;
    v.window_fill = SURFACE;
    v.extreme_bg_color = SURFACE;
    v.faint_bg_color = HOVER;
    v.code_bg_color = PANEL;
    v.window_stroke = Stroke::new(1.0_f32, HAIRLINE);
    v.window_corner_radius = CornerRadius::same(10);
    v.menu_corner_radius = CornerRadius::same(8);
    v.selection.bg_fill = ACCENT_SOFT;
    v.selection.stroke = Stroke::new(1.0_f32, ACCENT);
    v.hyperlink_color = ACCENT;
    v.text_cursor.stroke = Stroke::new(1.5_f32, ACCENT);
    v.warn_fg_color = WARN;
    v.error_fg_color = ACCENT;

    for w in [
        &mut v.widgets.noninteractive,
        &mut v.widgets.inactive,
        &mut v.widgets.hovered,
        &mut v.widgets.active,
        &mut v.widgets.open,
    ] {
        w.corner_radius = CornerRadius::same(6);
        w.fg_stroke = Stroke::new(1.0_f32, INK);
        w.bg_stroke = Stroke::new(1.0_f32, HAIRLINE);
        w.expansion = 0.0;
    }
    v.widgets.noninteractive.bg_fill = CANVAS;
    v.widgets.noninteractive.weak_bg_fill = CANVAS;
    v.widgets.noninteractive.fg_stroke = Stroke::new(1.0_f32, INK);
    v.widgets.inactive.bg_fill = SURFACE;
    v.widgets.inactive.weak_bg_fill = SURFACE;
    v.widgets.hovered.bg_fill = HOVER;
    v.widgets.hovered.weak_bg_fill = HOVER;
    v.widgets.hovered.bg_stroke = Stroke::new(1.0_f32, HAIRLINE);
    v.widgets.active.bg_fill = ACCENT_SOFT;
    v.widgets.active.weak_bg_fill = ACCENT_SOFT;
    v.widgets.active.bg_stroke = Stroke::new(1.0_f32, ACCENT);
    v.widgets.open.bg_fill = HOVER;
    v.widgets.open.weak_bg_fill = HOVER;

    style.text_styles = [
        (TextStyle::Body, FontId::proportional(14.0)),
        (TextStyle::Button, FontId::proportional(13.5)),
        (TextStyle::Small, FontId::proportional(12.0)),
        (TextStyle::Heading, FontId::proportional(17.0)),
        (TextStyle::Monospace, FontId::monospace(12.5)),
    ]
    .into();
    style.spacing.item_spacing = Vec2::new(6.0, 6.0);
    style.spacing.button_padding = Vec2::new(8.0, 4.0);
    style.spacing.interact_size = Vec2::new(28.0, 26.0);
    style.spacing.menu_margin = egui::Margin::same(6);
    style.spacing.scroll = egui::style::ScrollStyle::thin();
    ctx.set_style(style);
}

/// 一条落在物理像素上的发丝线。`y` 由调用方给，内部四舍五入。
pub fn hairline(ui: &egui::Ui, x: egui::Rangef, y: f32) {
    let ppp = ui.ctx().pixels_per_point();
    let y = (y * ppp).round() / ppp;
    ui.painter().hline(x, y, Stroke::new(1.0_f32, HAIRLINE));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paper_is_light_and_ink_is_dark() {
        let lum =
            |c: Color32| 0.2126 * c.r() as f32 + 0.7152 * c.g() as f32 + 0.0722 * c.b() as f32;
        assert!(lum(CANVAS) > 240.0);
        assert!(lum(INK) < 40.0);
        assert_eq!(lum(CANVAS), 255.0);
        // 线比选中块更深，选中块比悬停更深：层次靠明度，不靠颜色。
        assert!(lum(HAIRLINE) < lum(SELECTED));
        assert!(lum(SELECTED) < lum(HOVER));
    }

    #[test]
    fn accent_is_the_only_saturated_token() {
        let sat = |c: Color32| {
            let max = c.r().max(c.g()).max(c.b()) as f32;
            let min = c.r().min(c.g()).min(c.b()) as f32;
            if max == 0.0 {
                0.0
            } else {
                (max - min) / max
            }
        };
        assert!(sat(ACCENT) > 0.5);
        for c in [
            CANVAS, PANEL, SURFACE, INK, MUTED, FAINT, HAIRLINE, HOVER, SELECTED, ICON_DIR,
            ICON_FILE,
        ] {
            assert!(sat(c) < 0.2, "中性色不该带明显色相：{c:?}");
        }
    }
}
