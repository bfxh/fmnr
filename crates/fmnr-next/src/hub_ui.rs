//! 「手机中转站」面板：内嵌 fmnr-hub 服务，电脑侧配对确认、已配对手机管理、
//! 把当前文件/文字发到手机、查看手机发来的内容。全部白瓷底，只有在线/关键动作用朱砂。

use fmnr_gesture::GestureEvent as HandEvent;
use fmnr_hub::server::{HubEvent, HubServer};
use std::sync::mpsc::{Receiver, Sender};
use std::time::{Duration, Instant};

use eframe::egui;
use egui::RichText;

use crate::theme;

pub struct Prompt {
    pub name: String,
    pub sas: String,
    reply: Sender<bool>,
    created: Instant,
}

#[derive(Clone, Copy, PartialEq)]
enum FeedKind {
    Info,
    Incoming,
    Outgoing,
    Error,
}

pub struct FeedEntry {
    time: String,
    who: String,
    what: String,
    detail: String,
    kind: FeedKind,
}

pub struct HubUi {
    server: Option<HubServer>,
    rx: Receiver<HubEvent>,
    pub running: bool,
    pub last_error: Option<String>,
    pub port: u16,
    pub disc_port: u16,
    pub online: Vec<(String, String)>,
    pub prompt: Option<Prompt>,
    pub feed: Vec<FeedEntry>,
    pub text_draft: String,
    recv_draft: String,
    share_draft: String,
    auto_draft: bool,
    settings_loaded: bool,
    pending_gesture: Vec<HandEvent>,
}

enum Action {
    None,
    Revoke(String),
    ToggleRemote(String, bool),
    SaveSettings,
    SendFile(PathBuf),
    SendText(String),
}

use std::path::PathBuf;

impl HubUi {
    pub fn start() -> Self {
        let (tx, rx) = std::sync::mpsc::channel();
        let server = match HubServer::start(fmnr_hub::server::ServerOpts::default(), tx.clone()) {
            Ok(s) => Some(s),
            Err(e) => {
                return Self {
                    server: None,
                    rx,
                    running: false,
                    last_error: Some(format!("中转站端口被占用或无法监听：{e}")),
                    port: 0,
                    disc_port: 0,
                    online: Vec::new(),
                    prompt: None,
                    feed: Vec::new(),
                    text_draft: String::new(),
                    recv_draft: String::new(),
                    share_draft: String::new(),
                    auto_draft: false,
                    settings_loaded: false,
                    pending_gesture: Vec::new(),
                };
            }
        };
        let mut h = Self {
            server,
            rx,
            running: true,
            last_error: None,
            port: 0,
            disc_port: 0,
            online: Vec::new(),
            prompt: None,
            feed: Vec::new(),
            text_draft: String::new(),
            recv_draft: String::new(),
            share_draft: String::new(),
            auto_draft: false,
            settings_loaded: false,
            pending_gesture: Vec::new(),
        };
        h.reload_settings();
        // 把启动事件收进来（端口 / 错误提示）
        h.poll();
        h
    }

    fn reload_settings(&mut self) {
        let Some(s) = &self.server else { return };
        let store = s.store();
        let Ok(st) = store.lock() else { return };
        self.recv_draft = st.file.recv_dir.clone().unwrap_or_default();
        self.share_draft = st.file.share_root.clone().unwrap_or_default();
        self.auto_draft = st.file.auto_accept_pair;
        self.settings_loaded = true;
    }

    fn now_str() -> String {
        crate::model::format_time(Some(std::time::SystemTime::now()))
    }

    fn push(
        &mut self,
        who: impl Into<String>,
        what: impl Into<String>,
        detail: impl Into<String>,
        kind: FeedKind,
    ) {
        self.feed.insert(
            0,
            FeedEntry {
                time: Self::now_str(),
                who: who.into(),
                what: what.into(),
                detail: detail.into(),
                kind,
            },
        );
        self.feed.truncate(12);
    }

    pub fn poll(&mut self) {
        if let Some(p) = &self.prompt {
            if p.created.elapsed() > Duration::from_secs(115) {
                if let Some(old) = self.prompt.take() {
                    let _ = old.reply.send(false);
                    self.push(
                        "系统",
                        "配对请求已超时，手机可重新连接",
                        "",
                        FeedKind::Error,
                    );
                }
            }
        }
        while let Ok(ev) = self.rx.try_recv() {
            match ev {
                HubEvent::Listening {
                    name: _,
                    tcp_port,
                    discovery_port,
                } => {
                    self.port = tcp_port;
                    self.disc_port = discovery_port;
                }
                HubEvent::Paired { device } => {
                    self.push(
                        "本机",
                        format!("已记住 {}", device.name),
                        "以后这台手机自动连接，不用再确认。",
                        FeedKind::Info,
                    );
                }
                HubEvent::Online { id, name } => {
                    if let Some(x) = self.online.iter_mut().find(|(i, _)| *i == id) {
                        x.1 = name.clone();
                    } else {
                        self.online.push((id.clone(), name.clone()));
                    }
                    self.push(name, "手机上线", "", FeedKind::Info);
                }
                HubEvent::Offline { id } => {
                    if let Some(pos) = self.online.iter().position(|(i, _)| *i == id) {
                        let (_, n) = self.online.remove(pos);
                        self.push(n, "手机离线", "", FeedKind::Info);
                    }
                    // 手机断开时收起可能还停着的手势指针/拖拽状态。
                    self.pending_gesture.push(HandEvent::Hide);
                }
                HubEvent::PairPrompt {
                    id: _,
                    name,
                    sas,
                    reply,
                } => {
                    if let Some(old) = self.prompt.take() {
                        let _ = old.reply.send(false);
                    }
                    self.prompt = Some(Prompt {
                        name,
                        sas,
                        reply,
                        created: Instant::now(),
                    });
                }
                HubEvent::IncomingText { from, text } => {
                    let short: String = text.chars().take(120).collect();
                    self.push(from, "发来文字", short, FeedKind::Incoming);
                }
                HubEvent::IncomingFile {
                    from,
                    name,
                    path,
                    size,
                } => {
                    self.push(
                        from,
                        format!("发来文件 {name}"),
                        format!(
                            "{} · 已存到 {}",
                            crate::model::format_size(size),
                            path.display()
                        ),
                        FeedKind::Incoming,
                    );
                }
                HubEvent::IncomingFailed { from, err } => {
                    self.push(from, "接收失败", err, FeedKind::Error);
                }
                HubEvent::Sent { to, name, ok, err } => {
                    if ok {
                        self.push(
                            "本机",
                            format!("已发给 {to}：{name}"),
                            "",
                            FeedKind::Outgoing,
                        );
                    } else {
                        self.push(
                            "本机",
                            format!("发给 {to} 失败：{name}"),
                            err.unwrap_or_default(),
                            FeedKind::Error,
                        );
                    }
                }
                HubEvent::RemoteGesture { ev, x, y, .. } => {
                    let mapped = match ev.as_str() {
                        "hover" => Some(HandEvent::Hover { x, y }),
                        "grab" => Some(HandEvent::Grab { x, y }),
                        "move" => Some(HandEvent::Move { x, y }),
                        "drop" => Some(HandEvent::Drop { x, y }),
                        "hide" => Some(HandEvent::Hide),
                        _ => None,
                    };
                    if let Some(e) = mapped {
                        if self.pending_gesture.len() >= 32 {
                            self.pending_gesture.remove(0);
                        }
                        self.pending_gesture.push(e);
                    }
                }
                HubEvent::Error(e) => {
                    self.last_error = Some(e.clone());
                    self.push("系统", e, "", FeedKind::Error);
                }
            }
        }
    }

    /// 取走手机经中转站发来的手势事件（按到达顺序）。
    pub fn take_gesture_events(&mut self) -> Vec<HandEvent> {
        std::mem::take(&mut self.pending_gesture)
    }

    fn online_first(&self) -> Option<(String, String)> {
        self.online.first().cloned()
    }

    fn apply(&mut self, action: Action) -> Option<String> {
        match action {
            Action::None => None,
            Action::Revoke(id) => {
                let Some(s) = &self.server else { return None };
                let name = {
                    let st = s.store();
                    let Ok(mut st) = st.lock() else { return None };
                    let name = st
                        .find_paired(&id)
                        .map(|p| p.name.clone())
                        .unwrap_or_default();
                    st.revoke(&id);
                    name
                };
                s.kick(&id);
                self.online.retain(|(i, _)| *i != id);
                self.push(
                    "本机",
                    format!("已取消配对 {name}"),
                    "这台手机下次连接需要重新确认确认码。",
                    FeedKind::Info,
                );
                Some(format!("已取消配对：{name}"))
            }
            Action::ToggleRemote(id, allow) => {
                let Some(s) = &self.server else { return None };
                {
                    let st = s.store();
                    let Ok(mut st) = st.lock() else { return None };
                    if let Some(p) = st.file.paired.iter_mut().find(|p| p.id == id) {
                        p.remote_files = allow;
                    }
                    let _ = st.save();
                }
                s.kick(&id);
                Some(if allow {
                    "已允许这台手机查看电脑文件（会自动重连）".into()
                } else {
                    "已关闭这台手机的电脑文件访问（会自动重连）".into()
                })
            }
            Action::SaveSettings => {
                let Some(s) = &self.server else { return None };
                let recv = self.recv_draft.trim().to_string();
                let share = self.share_draft.trim().to_string();
                let auto = self.auto_draft;
                {
                    let st = s.store();
                    let Ok(mut st) = st.lock() else { return None };
                    st.file.recv_dir = if recv.is_empty() { None } else { Some(recv) };
                    st.file.share_root = if share.is_empty() { None } else { Some(share) };
                    st.file.auto_accept_pair = auto;
                    let _ = st.save();
                }
                let ids: Vec<String> = self.online.iter().map(|(i, _)| i.clone()).collect();
                for id in ids {
                    s.kick(&id);
                }
                self.reload_settings();
                Some("中转站设置已保存，在线手机会自动重连".into())
            }
            Action::SendFile(path) => {
                let Some((id, name)) = self.online_first() else {
                    return Some("没有在线手机".into());
                };
                let Some(s) = &self.server else { return None };
                match s.send_files(&id, std::slice::from_ref(&path)) {
                    Ok(()) => Some(format!(
                        "开始发送「{}」到 {name}",
                        path.file_name()
                            .map(|x| x.to_string_lossy().into_owned())
                            .unwrap_or_default()
                    )),
                    Err(e) => Some(format!("发送失败：{e}")),
                }
            }
            Action::SendText(text) => {
                let text = text.trim().to_string();
                if text.is_empty() {
                    return None;
                }
                let Some((id, name)) = self.online_first() else {
                    return Some("没有在线手机".into());
                };
                let Some(s) = &self.server else { return None };
                match s.send_text(&id, &text) {
                    Ok(()) => {
                        self.text_draft.clear();
                        Some(format!("已发给 {name}"))
                    }
                    Err(e) => Some(format!("发送失败：{e}")),
                }
            }
        }
    }

    /// 画「手机中转站」窗口和配对确认框；返回需要 toast 的提示。
    pub fn draw(
        &mut self,
        ctx: &egui::Context,
        show: &mut bool,
        selected_file: Option<PathBuf>,
    ) -> Option<String> {
        self.poll();
        let mut toast = None;

        // 配对确认框：不请自来也要最上层显示
        if let Some(p) = &self.prompt {
            let mut decision: Option<bool> = None;
            let pretty = if p.sas.len() == 6 {
                format!("{} {}", &p.sas[..3], &p.sas[3..])
            } else {
                p.sas.clone()
            };
            egui::Window::new("手机请求配对")
                .collapsible(false)
                .resizable(false)
                .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
                .default_width(330.0)
                .show(ctx, |ui| {
                    ui.set_width(320.0);
                    ui.label(RichText::new(format!("手机：{}", p.name)).size(13.5).strong().color(theme::INK));
                    ui.add_space(10.0);
                    ui.label(RichText::new("确认码").size(11.0).color(theme::MUTED));
                    ui.label(RichText::new(pretty).size(34.0).strong().color(theme::INK));
                    ui.add_space(6.0);
                    ui.label(
                        RichText::new("请确认手机屏幕显示完全相同的 6 位数字。\n同意后记住这台手机，以后自动连接；可在「手机中转站」里取消配对。")
                            .size(11.0)
                            .color(theme::MUTED),
                    );
                    ui.add_space(10.0);
                    ui.horizontal(|ui| {
                        let yes = egui::Button::new(RichText::new("一致，同意配对").color(egui::Color32::WHITE))
                            .fill(theme::ACCENT);
                        if ui.add(yes).clicked() {
                            decision = Some(true);
                        }
                        if ui.button("拒绝").clicked() {
                            decision = Some(false);
                        }
                    });
                });
            if let Some(ok) = decision {
                if let Some(old) = self.prompt.take() {
                    let _ = old.reply.send(ok);
                    if ok {
                        self.push(
                            "本机",
                            format!("已同意 {} 的配对请求", old.name),
                            "正在完成加密握手…",
                            FeedKind::Info,
                        );
                    } else {
                        self.push(
                            "本机",
                            format!("拒绝了 {} 的配对请求", old.name),
                            "",
                            FeedKind::Info,
                        );
                    }
                }
            }
        }

        if !*show {
            return toast;
        }
        let mut open = true;
        let mut action = Action::None;
        let mut close_clicked = false;

        // 每次打开时把设置草稿对齐到最新存储（避免陈旧）
        if !self.settings_loaded {
            self.reload_settings();
        }
        let devices = match &self.server {
            Some(s) => s
                .store()
                .lock()
                .map(|st| st.file.paired.clone())
                .unwrap_or_default(),
            None => Vec::new(),
        };
        let online = self.online.clone();
        let selected_name = selected_file
            .as_ref()
            .and_then(|p| p.file_name())
            .map(|n| n.to_string_lossy().into_owned());
        let has_online = !online.is_empty();
        let phone_name = online.first().map(|(_, n)| n.clone()).unwrap_or_default();

        egui::Window::new("手机中转站")
            .open(&mut open)
            .collapsible(false)
            .resizable(false)
            .default_width(470.0)
            .anchor(egui::Align2::CENTER_CENTER, egui::Vec2::ZERO)
            .show(ctx, |ui| {
                ui.set_width(460.0);
                // 状态行
                ui.horizontal(|ui| {
                    let dot = if self.running { theme::ACCENT } else { theme::FAINT };
                    ui.label(RichText::new("●").size(11.0).color(dot));
                    let text = if !self.running {
                        "中转站未启动".to_string()
                    } else if online.is_empty() {
                        format!("等待手机连接 · 端口 {}（发现 {}）", self.port, self.disc_port)
                    } else {
                        format!("{} 台手机在线 · 端口 {}（发现 {}）", online.len(), self.port, self.disc_port)
                    };
                    ui.label(RichText::new(text).size(12.5).strong().color(theme::INK));
                });
                ui.label(
                    RichText::new("手机装「终 · 中转站」APK，同一 Wi-Fi 下自动发现；首次连接核对 6 位确认码，之后不用再确认。")
                        .size(10.5)
                        .color(theme::MUTED),
                );
                if let Some(e) = &self.last_error {
                    ui.label(RichText::new(e).size(10.5).color(theme::ACCENT));
                }

                ui.add_space(8.0);
                ui.separator();
                ui.add_space(4.0);

                // 已配对手机
                ui.label(RichText::new("已配对手机").size(11.5).strong().color(theme::MUTED));
                if devices.is_empty() {
                    ui.label(
                        RichText::new("还没有手机。在手机上点「连接电脑」，这里会弹出确认码。")
                            .size(11.0)
                            .color(theme::FAINT),
                    );
                } else {
                    let mut toggle: Option<(String, bool)> = None;
                    let mut revoke: Option<String> = None;
                    for d in &devices {
                        let is_on = online.iter().any(|(i, _)| *i == d.id);
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(&d.name).size(12.5).strong().color(theme::INK));
                            if is_on {
                                ui.label(RichText::new("在线").size(10.5).color(theme::ACCENT));
                            } else {
                                ui.label(RichText::new("离线").size(10.5).color(theme::FAINT));
                            }
                            ui.label(
                                RichText::new(format!("{}…", d.id.chars().take(6).collect::<String>()))
                                    .size(10.0)
                                    .color(theme::FAINT),
                            );
                        });
                        if let Some(info) = &d.phone {
                            ui.label(
                                RichText::new(info.summary()).size(10.0).color(theme::MUTED),
                            );
                        }
                        ui.horizontal(|ui| {
                            let mut allow = d.remote_files;
                            if ui.checkbox(&mut allow, RichText::new("可看电脑文件").size(11.0)).changed() {
                                toggle = Some((d.id.clone(), allow));
                            }
                            if ui
                                .add(
                                    egui::Button::new(
                                        RichText::new("取消配对").size(11.0).color(theme::MUTED),
                                    )
                                    .frame(false),
                                )
                                .clicked()
                            {
                                revoke = Some(d.id.clone());
                            }
                        });
                        ui.add_space(2.0);
                    }
                    if let Some(id) = revoke {
                        action = Action::Revoke(id);
                    } else if let Some((id, allow)) = toggle {
                        action = Action::ToggleRemote(id, allow);
                    }
                }

                ui.add_space(8.0);
                ui.separator();
                ui.add_space(4.0);

                // 电脑 → 手机
                ui.label(RichText::new("发到手机").size(11.5).strong().color(theme::MUTED));
                let can_send_file = has_online && selected_file.is_some();
                ui.horizontal(|ui| {
                    let label = match (&selected_name, has_online) {
                        (Some(n), true) => format!("发送选中的「{n}」到 {phone_name}"),
                        (Some(n), false) => format!("发送选中的「{n}」（手机未连接）"),
                        (None, _) => "先在文件列表里选中一个本地文件".to_string(),
                    };
                    if ui
                        .add_enabled(can_send_file, egui::Button::new(RichText::new(label).size(12.0)))
                        .clicked()
                    {
                        if let Some(p) = &selected_file {
                            action = Action::SendFile(p.clone());
                        }
                    }
                });
                ui.horizontal(|ui| {
                    ui.add(
                        egui::TextEdit::singleline(&mut self.text_draft)
                            .desired_width(310.0)
                            .hint_text("输入一句话，直接发到手机"),
                    );
                    let can_send_text = has_online && !self.text_draft.trim().is_empty();
                    if ui
                        .add_enabled(can_send_text, egui::Button::new(RichText::new("发文字").size(12.0)))
                        .clicked()
                    {
                        action = Action::SendText(self.text_draft.clone());
                    }
                });

                ui.add_space(8.0);
                ui.separator();
                ui.add_space(4.0);

                // 最近记录
                ui.label(RichText::new("最近").size(11.5).strong().color(theme::MUTED));
                if self.feed.is_empty() {
                    ui.label(
                        RichText::new("还没有记录。手机发来的文字和文件会出现在这里，收到的文件存到「下载/fmnr」。")
                            .size(11.0)
                            .color(theme::FAINT),
                    );
                } else {
                    egui::ScrollArea::vertical()
                        .max_height(150.0)
                        .auto_shrink([false, false])
                        .show(ui, |ui| {
                            for f in &self.feed {
                                ui.horizontal_wrapped(|ui| {
                                    ui.label(RichText::new(&f.time).size(10.5).color(theme::FAINT));
                                    let color = match f.kind {
                                        FeedKind::Error => theme::ACCENT,
                                        FeedKind::Incoming | FeedKind::Outgoing => theme::INK,
                                        FeedKind::Info => theme::MUTED,
                                    };
                                    ui.label(
                                        RichText::new(format!("{} · {}", f.who, f.what))
                                            .size(11.5)
                                            .color(color),
                                    );
                                });
                                if !f.detail.is_empty() {
                                    ui.label(RichText::new(&f.detail).size(10.5).color(theme::MUTED));
                                }
                            }
                        });
                }

                ui.add_space(8.0);
                ui.separator();
                ui.add_space(4.0);

                // 设置（收起）
                egui::CollapsingHeader::new(RichText::new("设置").size(11.5).strong().color(theme::MUTED))
                    .default_open(false)
                    .show(ui, |ui| {
                        ui.label(RichText::new("手机发来的文件放这里（留空 = 下载/fmnr）").size(10.5).color(theme::MUTED));
                        ui.add(egui::TextEdit::singleline(&mut self.recv_draft).desired_width(430.0).hint_text("例如 D:\\收件 或 /home/me/收件"));
                        ui.add_space(4.0);
                        ui.label(RichText::new("手机能看到的电脑目录（留空 = 主目录，只读）").size(10.5).color(theme::MUTED));
                        ui.add(egui::TextEdit::singleline(&mut self.share_draft).desired_width(430.0).hint_text("例如 D:\\KF 或 /home/me"));
                        ui.add_space(4.0);
                        ui.checkbox(&mut self.auto_draft, RichText::new("新手机自动同意配对（不弹确认码，仅完全信任的局域网）").size(11.0));
                        ui.label(
                            RichText::new("保存后在线手机会自动重连使设置生效。")
                                .size(10.0)
                                .color(theme::FAINT),
                        );
                        if ui.button("保存设置").clicked() {
                            action = Action::SaveSettings;
                        }
                    });

                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    if ui.button("关闭").clicked() {
                        close_clicked = true;
                    }
                    if let Some(s) = &self.server {
                        if let Ok(st) = s.store().lock() {
                            ui.label(
                                RichText::new(format!(
                                    "本机：{} · 身份 {}…",
                                    st.file.device_name,
                                    st.device_id().chars().take(6).collect::<String>()
                                ))
                                .size(10.0)
                                .color(theme::FAINT),
                            );
                        }
                    }
                });
            });

        if let Some(msg) = self.apply(action) {
            toast = Some(msg);
        }
        if close_clicked {
            open = false;
        }
        *show = open;
        toast
    }
}

impl Drop for HubUi {
    fn drop(&mut self) {
        if let Some(s) = &self.server {
            s.stop();
        }
    }
}
