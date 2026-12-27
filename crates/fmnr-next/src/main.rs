//! 「终」v2 入口。一个窗口、一个进程，不装服务、不写注册表。

mod app;
mod convert;
mod device;
mod dialogs;
mod fsx;
mod gesture_ui;
mod git;
mod hub_ui;
mod index;
mod model;
mod ocr;
#[cfg(windows)]
mod ocr_win;
mod preview;
mod remote;
mod theme;
mod trash_policy;
mod update;
mod util;

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default()
            .with_inner_size([1180.0, 760.0])
            .with_min_inner_size([720.0, 480.0])
            .with_title("终 · fmnr")
            // 关键：不透明窗口。透明 + 亚克力会把 1px 线和 13px 字一起拖糊。
            .with_transparent(false),
        ..Default::default()
    };
    eframe::run_native(
        "终",
        options,
        Box::new(|cc| {
            let cjk = theme::install_fonts(&cc.egui_ctx);
            theme::apply(&cc.egui_ctx);
            let start = std::env::args_os().nth(1).map(std::path::PathBuf::from);
            Ok(Box::new(app::App::new(cjk, start)))
        }),
    )
}
