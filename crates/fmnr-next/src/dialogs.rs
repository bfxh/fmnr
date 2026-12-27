//! 四个对话框：重命名、新建文件夹、永久删除确认、连接 Linux。
//! 不做通用对话框框架——只有这四个场景。

use crate::model::RemoteHost;
use crate::theme;
use eframe::egui;
use std::path::PathBuf;

pub enum Dialog {
    Rename {
        path: PathBuf,
        text: String,
    },
    NewFolder {
        parent: PathBuf,
        text: String,
    },
    ConfirmDelete {
        paths: Vec<PathBuf>,
    },
    AddHost {
        name: String,
        host: String,
        user: String,
        port: String,
        path: String,
    },
}

pub enum Done {
    Cancel,
    Rename(PathBuf, String),
    NewFolder(PathBuf, String),
    Delete(Vec<PathBuf>),
    AddHost(RemoteHost),
}

impl Dialog {
    /// 返回 `Some` = 这一轮有结论；`None` = 继续开着。
    pub fn show(&mut self, ctx: &egui::Context) -> Option<Done> {
        match self {
            Dialog::Rename { path, text } => {
                let mut done = None;
                let mut open = true;
                egui::Window::new("重命名")
                    .collapsible(false)
                    .resizable(false)
                    .open(&mut open)
                    .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
                    .show(ctx, |ui| {
                        ui.set_width(320.0);
                        let resp = ui.add(
                            egui::TextEdit::singleline(text)
                                .desired_width(f32::INFINITY)
                                .margin(egui::Vec2::new(8.0, 6.0)),
                        );
                        if !resp.has_focus() {
                            resp.request_focus();
                        }
                        ui.add_space(8.0);
                        ui.horizontal(|ui| {
                            if ui.button("取消").clicked() {
                                done = Some(Done::Cancel);
                            }
                            let enter =
                                resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
                            if ui.button("确定").clicked() || enter {
                                let name = text.trim().to_owned();
                                if !name.is_empty() {
                                    done = Some(Done::Rename(path.clone(), name));
                                }
                            }
                        });
                    });
                if !open {
                    return Some(Done::Cancel);
                }
                done
            }
            Dialog::NewFolder { parent, text } => {
                let mut done = None;
                let mut open = true;
                egui::Window::new("新建文件夹")
                    .collapsible(false)
                    .resizable(false)
                    .open(&mut open)
                    .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
                    .show(ctx, |ui| {
                        ui.set_width(320.0);
                        let resp = ui.add(
                            egui::TextEdit::singleline(text)
                                .desired_width(f32::INFINITY)
                                .margin(egui::Vec2::new(8.0, 6.0)),
                        );
                        if !resp.has_focus() {
                            resp.request_focus();
                        }
                        ui.add_space(8.0);
                        ui.horizontal(|ui| {
                            if ui.button("取消").clicked() {
                                done = Some(Done::Cancel);
                            }
                            let enter =
                                resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
                            if ui.button("创建").clicked() || enter {
                                let name = text.trim().to_owned();
                                if !name.is_empty() {
                                    done = Some(Done::NewFolder(parent.clone(), name));
                                }
                            }
                        });
                    });
                if !open {
                    return Some(Done::Cancel);
                }
                done
            }
            Dialog::ConfirmDelete { paths } => {
                let mut done = None;
                let mut open = true;
                egui::Window::new("永久删除")
                    .collapsible(false)
                    .resizable(false)
                    .open(&mut open)
                    .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
                    .show(ctx, |ui| {
                        ui.set_width(360.0);
                        ui.label(format!(
                            "这 {} 项会直接从磁盘删除，不进回收站。",
                            paths.len()
                        ));
                        ui.label(
                            egui::RichText::new(
                                paths
                                    .first()
                                    .map(|p| p.display().to_string())
                                    .unwrap_or_default(),
                            )
                            .size(11.5)
                            .color(theme::MUTED),
                        );
                        ui.add_space(10.0);
                        ui.horizontal(|ui| {
                            if ui.button("取消").clicked() {
                                done = Some(Done::Cancel);
                            }
                            if ui
                                .add(
                                    egui::Button::new(
                                        egui::RichText::new("永久删除").color(theme::ACCENT),
                                    )
                                    .fill(theme::ACCENT_SOFT),
                                )
                                .clicked()
                            {
                                done = Some(Done::Delete(paths.clone()));
                            }
                        });
                    });
                if !open {
                    return Some(Done::Cancel);
                }
                done
            }
            Dialog::AddHost {
                name,
                host,
                user,
                port,
                path,
            } => {
                let mut done = None;
                let mut open = true;
                let mut err: Option<String> = None;
                egui::Window::new("连接 Linux")
                    .collapsible(false)
                    .resizable(false)
                    .open(&mut open)
                    .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
                    .show(ctx, |ui| {
                        ui.set_width(340.0);
                        ui.label(
                            egui::RichText::new("用系统自带的 ssh 直连，不需要在 Linux 上另装东西。")
                                .size(11.0)
                                .color(theme::MUTED),
                        );
                        ui.add_space(6.0);
                        let row = |ui: &mut egui::Ui, label: &str, value: &mut String, hint: &str| {
                            ui.horizontal(|ui| {
                                ui.label(egui::RichText::new(label).size(12.0).color(theme::MUTED));
                                ui.add(
                                    egui::TextEdit::singleline(value)
                                        .hint_text(hint)
                                        .desired_width(f32::INFINITY)
                                        .margin(egui::Vec2::new(6.0, 4.0)),
                                );
                            });
                        };
                        row(ui, "名称", name, "可空，如 开发机");
                        row(ui, "主机", host, "IP 或域名");
                        row(ui, "用户", user, "登录名");
                        row(ui, "端口", port, "22");
                        row(ui, "目录", path, "可空，默认主目录");
                        ui.add_space(4.0);
                        ui.label(
                            egui::RichText::new("前提：这台机器能用 ssh 密钥免密登录（先在终端 ssh 一次接受指纹）。")
                                .size(10.5)
                                .color(theme::FAINT),
                        );
                        if let Some(e) = &err {
                            ui.label(egui::RichText::new(e).size(11.0).color(theme::ACCENT));
                        }
                        ui.add_space(8.0);
                        ui.horizontal(|ui| {
                            if ui.button("取消").clicked() {
                                done = Some(Done::Cancel);
                            }
                            if ui.button("连接").clicked() {
                                let h = host.trim().to_owned();
                                let p: u16 = if port.trim().is_empty() {
                                    22
                                } else {
                                    port.trim().parse::<u16>().unwrap_or(0)
                                };
                                if h.is_empty() {
                                    err = Some("先填主机地址".into());
                                } else if p == 0 {
                                    err = Some("端口要是 1–65535 的数字".into());
                                } else {
                                    done = Some(Done::AddHost(RemoteHost {
                                        name: name.trim().to_owned(),
                                        host: h,
                                        user: user.trim().to_owned(),
                                        port: p,
                                        path: path.trim().to_owned(),
                                    }));
                                }
                            }
                        });
                    });
                if !open {
                    return Some(Done::Cancel);
                }
                done
            }
        }
    }
}
